package com.offline.reminder

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Paint
import android.graphics.Typeface
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.offline.reminder.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.*

@Suppress("DEPRECATION")
private fun Intent.pickedRingtoneUri(): Uri? = if (Build.VERSION.SDK_INT >= 33) {
    getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
} else {
    getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
}

object AppPreferencesState {
    val darkMode = mutableStateOf(false)
    val use24Hour = mutableStateOf(false)
    val openDetailsId = mutableLongStateOf(-1L)
    val openHomeFromNotification = mutableStateOf(false)
    val fontScale = mutableFloatStateOf(1f)
    val datePattern = mutableStateOf("MMM d, yyyy")
    val startOfWeek = mutableIntStateOf(DayOfWeek.SUNDAY.value)
}

class MainActivity : ComponentActivity() {
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("reminder_settings", Context.MODE_PRIVATE)
        AppPreferencesState.darkMode.value = prefs.getBoolean("dark", false)
        AppPreferencesState.use24Hour.value = prefs.getBoolean("24h", false)
        AppPreferencesState.fontScale.floatValue = prefs.getFloat("font_scale", 1f)
        AppPreferencesState.datePattern.value = prefs.getString("date_pattern", "MMM d, yyyy") ?: "MMM d, yyyy"
        AppPreferencesState.startOfWeek.intValue = prefs.getInt("start_of_week", DayOfWeek.SUNDAY.value)
        AppPreferencesState.openDetailsId.longValue = intent.getLongExtra("open_details_id", -1L)
        AppPreferencesState.openHomeFromNotification.value = intent.getBooleanExtra("open_home_from_notification", false)
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent { OfflineReminderTheme { AppContent() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        AppPreferencesState.openDetailsId.longValue = intent.getLongExtra("open_details_id", -1L)
        AppPreferencesState.openHomeFromNotification.value = intent.getBooleanExtra("open_home_from_notification", false)
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch(Dispatchers.IO) {
            ReminderDatabase.get(this@MainActivity).reminderDao().getActive().forEach { reminder ->
                ReminderScheduler.schedule(this@MainActivity, reminder)
            }
        }
    }
}

class ReminderViewModel(context: Context) : ViewModel() {
    private val repository = ReminderRepository(ReminderDatabase.get(context).reminderDao())
    val reminders = repository.observeAll()
    val searchQuery = MutableStateFlow("")

    fun save(reminder: ReminderEntity, context: Context) = viewModelScope.launch {
        val exactAllowed = ReminderScheduler.ensureExactAlarmPermission(context)
        repository.save(reminder)
        if (exactAllowed) ReminderScheduler.schedule(context, reminder)
    }
    fun update(reminder: ReminderEntity, context: Context) = viewModelScope.launch {
        val exactAllowed = ReminderScheduler.ensureExactAlarmPermission(context)
        ReminderScheduler.cancel(context, reminder.id)
        repository.update(reminder)
        if (exactAllowed) ReminderScheduler.schedule(context, reminder)
    }
    fun delete(reminder: ReminderEntity, context: Context) = viewModelScope.launch {
        ReminderScheduler.cancel(context, reminder.id)
        val notifications = context.getSystemService(NotificationManager::class.java)
        notifications.cancel(reminder.id.toInt())
        notifications.cancel(reminder.id.toInt() + 600000)
        AlarmPlaybackService.stop(context, reminder.id)
        repository.delete(reminder)
    }
    fun skipOccurrence(reminder: ReminderEntity, occurrenceMillis: Long, context: Context) = viewModelScope.launch {
        val isCurrentOccurrence = occurrenceMillis == reminder.scheduledAt
        if (isCurrentOccurrence) {
            ReminderScheduler.cancel(context, reminder.id)
            val notifications = context.getSystemService(NotificationManager::class.java)
            notifications.cancel(reminder.id.toInt())
            notifications.cancel(reminder.id.toInt() + 600000)
            AlarmPlaybackService.stop(context, reminder.id)
        }
        val updated = repository.skipOccurrence(reminder, occurrenceMillis)
        if (isCurrentOccurrence && updated?.active == true) ReminderScheduler.schedule(context, updated)
    }
    fun complete(reminder: ReminderEntity, context: Context) = viewModelScope.launch {
        if (reminder.completed) {
            repository.complete(reminder.id, false)
            val reactivated = reminder.copy(completed = false, completedAt = null, active = true, snoozedUntil = null, snoozeCount = 0)
            if (ReminderScheduler.ensureExactAlarmPermission(context)) ReminderScheduler.schedule(context, reactivated)
        } else if (reminder.recurrenceType != "NONE") {
            val updated = repository.completeOccurrence(reminder)
            ReminderScheduler.cancel(context, reminder.id)
            if (!updated.completed) ReminderScheduler.schedule(context, updated)
            AlarmPlaybackService.stop(context)
            context.getSystemService(NotificationManager::class.java).cancel(reminder.id.toInt())
        } else {
            val completing = !reminder.completed
            repository.complete(reminder.id, completing)
            if (completing) {
                ReminderScheduler.cancel(context, reminder.id)
                AlarmPlaybackService.stop(context)
                context.getSystemService(NotificationManager::class.java).cancel(reminder.id.toInt())
            } else {
                val reactivated = reminder.copy(completed = false, completedAt = null, active = true, snoozedUntil = null, snoozeCount = 0)
                if (ReminderScheduler.ensureExactAlarmPermission(context)) ReminderScheduler.schedule(context, reactivated)
            }
        }
    }
    fun pause(reminder: ReminderEntity, context: Context) = viewModelScope.launch {
        if (reminder.active) {
            ReminderScheduler.cancel(context, reminder.id)
            repository.pause(reminder.id, false)
            val notifications = context.getSystemService(NotificationManager::class.java)
            notifications.cancel(reminder.id.toInt())
            notifications.cancel(reminder.id.toInt() + 600000)
            AlarmPlaybackService.stop(context)
        } else {
            if (!ReminderScheduler.ensureExactAlarmPermission(context)) return@launch
            repository.pause(reminder.id, true)
            ReminderScheduler.schedule(context, reminder.copy(active = true))
        }
    }
}

private data class ReminderDeleteRequest(val reminder: ReminderEntity, val occurrenceMillis: Long)
private data class ReminderOpenRequest(val reminder: ReminderEntity, val occurrenceMillis: Long)

@Composable
fun OfflineReminderTheme(content: @Composable () -> Unit) {
    val darkPreference = AppPreferencesState.darkMode.value
    val density = androidx.compose.ui.platform.LocalDensity.current
    val colorScheme = if (darkPreference) darkColorScheme(
        primary = androidx.compose.ui.graphics.Color(0xFF8ED8B0),
        onPrimary = androidx.compose.ui.graphics.Color(0xFF00391D),
        primaryContainer = androidx.compose.ui.graphics.Color(0xFF0B5131),
        secondary = androidx.compose.ui.graphics.Color(0xFFF4B860),
        tertiary = androidx.compose.ui.graphics.Color(0xFF83B9F4),
        surface = androidx.compose.ui.graphics.Color(0xFF121712),
        surfaceVariant = androidx.compose.ui.graphics.Color(0xFF313B33)
    ) else lightColorScheme(
        primary = androidx.compose.ui.graphics.Color(0xFF2C6E49),
        onPrimary = androidx.compose.ui.graphics.Color(0xFFFFFFFF),
        primaryContainer = androidx.compose.ui.graphics.Color(0xFFD7F2DF),
        secondary = androidx.compose.ui.graphics.Color(0xFFB26A00),
        secondaryContainer = androidx.compose.ui.graphics.Color(0xFFFFE2B5),
        tertiary = androidx.compose.ui.graphics.Color(0xFF2F67A5),
        tertiaryContainer = androidx.compose.ui.graphics.Color(0xFFD7E8FF),
        surface = androidx.compose.ui.graphics.Color(0xFFF8FBF8),
        surfaceVariant = androidx.compose.ui.graphics.Color(0xFFE2E8E2)
    )
    CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, AppPreferencesState.fontScale.floatValue)) {
        MaterialTheme(colorScheme = colorScheme, typography = Typography(), shapes = Shapes(extraSmall = androidx.compose.foundation.shape.RoundedCornerShape(6.dp), small = androidx.compose.foundation.shape.RoundedCornerShape(8.dp), medium = androidx.compose.foundation.shape.RoundedCornerShape(12.dp), large = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)), content = content)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppContent(vm: ReminderViewModel? = null) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val viewModel = vm ?: viewModel(factory = object : androidx.lifecycle.ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T = modelClass.cast(ReminderViewModel(context.applicationContext as android.app.Application)) as T
    })
    val reminders by viewModel.reminders.collectAsState<List<ReminderEntity>, List<ReminderEntity>?>(initial = null)
    val reminderList = reminders.orEmpty()
    var destination by remember { mutableStateOf("Home") }
    var editReminder by remember { mutableStateOf<ReminderEntity?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<ReminderDeleteRequest?>(null) }
    var reactivateTarget by remember { mutableStateOf<ReminderEntity?>(null) }
    var actionTarget by remember { mutableStateOf<ReminderEntity?>(null) }
    var categoryFilter by remember { mutableStateOf("All") }
    var editorDate by remember { mutableStateOf<LocalDate?>(null) }
    var detailsTarget by remember { mutableStateOf<ReminderOpenRequest?>(null) }
    var settingsCategory by remember { mutableStateOf<String?>(null) }
    val destinationHistory = remember { mutableStateListOf<String>() }
    val pendingDetailsId = AppPreferencesState.openDetailsId.longValue
    val openHomeFromNotification = AppPreferencesState.openHomeFromNotification.value
    LaunchedEffect(reminders, pendingDetailsId, openHomeFromNotification) {
        if (openHomeFromNotification) {
            destination = "Home"
            detailsTarget = null
            settingsCategory = null
            destinationHistory.clear()
            AppPreferencesState.openHomeFromNotification.value = false
        }
        val loadedReminders = reminders ?: return@LaunchedEffect
        if (pendingDetailsId >= 0) {
            detailsTarget = loadedReminders.firstOrNull { it.id == pendingDetailsId }
                ?.let { ReminderOpenRequest(it, it.scheduledAt) }
            if (detailsTarget != null) {
                destination = "Home"
                settingsCategory = null
                destinationHistory.clear()
            }
            AppPreferencesState.openDetailsId.longValue = -1L
        }
    }

    fun navigateTo(next: String) {
        if (next != destination) {
            destinationHistory.add(destination)
            destination = next
            if (next != "Settings") settingsCategory = null
        }
    }

    fun closeEditor() {
        showEditor = false
        destination = if (destinationHistory.isNotEmpty()) destinationHistory.removeAt(destinationHistory.lastIndex) else "Home"
    }

    BackHandler(enabled = destination != "Home" || showEditor || detailsTarget != null || settingsCategory != null) {
        if (detailsTarget != null) detailsTarget = null
        else if (destination == "AddReminder") closeEditor()
        else if (destination == "Settings" && settingsCategory != null) settingsCategory = null
        else if (destinationHistory.isNotEmpty()) destination = destinationHistory.removeAt(destinationHistory.lastIndex)
        else destination = "Home"
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = { if (destination == "AddReminder") {} else TopAppBar(title = { Text(if (destination == "Home") stringResource(R.string.app_name) else if (destination == "Settings") settingsCategory ?: "Settings" else destination) }, colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface), navigationIcon = {
            if (destination != "Home") IconButton(onClick = {
                if (destination == "Settings" && settingsCategory != null) settingsCategory = null
                else if (destinationHistory.isNotEmpty()) destination = destinationHistory.removeAt(destinationHistory.lastIndex) else destination = "Home"
            }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        }, actions = {
            IconButton(onClick = { navigateTo("Search") }) { Icon(Icons.Default.Search, "Search") }
        }) },
        bottomBar = { NavigationBar(containerColor = MaterialTheme.colorScheme.surface) { listOf("Home", "Calendar", "All", "Settings").forEach { item -> NavigationBarItem(selected = destination == item, onClick = { navigateTo(item) }, colors = NavigationBarItemDefaults.colors(selectedIconColor = MaterialTheme.colorScheme.primary, selectedTextColor = MaterialTheme.colorScheme.primary, indicatorColor = MaterialTheme.colorScheme.primaryContainer), icon = { Icon(when (item) { "Home" -> Icons.Default.Home; "Calendar" -> Icons.Default.CalendarMonth; "All" -> Icons.Default.Menu; else -> Icons.Default.Settings }, item) }, label = { Text(item) }) } } },
        floatingActionButton = { if (destination != "Settings" && destination != "AddReminder") FloatingActionButton(onClick = { editReminder = null; editorDate = null; showEditor = true; navigateTo("AddReminder") }) { Icon(Icons.Default.Add, "Add reminder") } }
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (destination) {
                "Home" -> HomeScreen(reminderList, onEdit = { detailsTarget = ReminderOpenRequest(it, it.scheduledAt) }, onDelete = { deleteTarget = ReminderDeleteRequest(it, it.scheduledAt) }, onOpenCategory = { categoryFilter = it; navigateTo("All") }, onLongPress = { actionTarget = it })
                "Calendar" -> CalendarScreen(reminderList, onEdit = { reminder, occurrence -> detailsTarget = ReminderOpenRequest(reminder, occurrence) }, onDelete = { reminder, occurrence -> deleteTarget = ReminderDeleteRequest(reminder, occurrence) }, onAdd = { date -> editReminder = null; editorDate = date; showEditor = true; navigateTo("AddReminder") })
                "All" -> ReminderList(reminderList, "All", viewModel, context, initialFilter = categoryFilter, onDetails = { detailsTarget = ReminderOpenRequest(it, it.scheduledAt) })
                "Search" -> SearchScreen(reminderList, onEdit = { detailsTarget = ReminderOpenRequest(it, it.scheduledAt) }, onDelete = { deleteTarget = ReminderDeleteRequest(it, it.scheduledAt) })
                "Settings" -> SettingsScreen(context, settingsCategory, onSelectCategory = { settingsCategory = it })
                "AddReminder" -> AddEditReminderDialog(reminder = editReminder, initialDate = editorDate, existingReminders = reminderList, onDismiss = { closeEditor() }, onSave = { saved ->
                    if (editReminder == null) viewModel.save(saved, context) else viewModel.update(saved, context)
                    closeEditor()
                })
            }
        }
    }

    detailsTarget?.let { request ->
        val target = request.reminder
        ReminderDetailsDialog(reminder = target, occurrenceMillis = request.occurrenceMillis, onDismiss = { detailsTarget = null }, onEdit = { editReminder = target; detailsTarget = null; showEditor = true; navigateTo("AddReminder") }, onDelete = { deleteTarget = ReminderDeleteRequest(target, request.occurrenceMillis); detailsTarget = null }, onPause = { viewModel.pause(target, context); detailsTarget = null }, onComplete = {
        if (target.completed && target.scheduledAt <= System.currentTimeMillis()) {
            reactivateTarget = target
            detailsTarget = null
        } else {
            viewModel.complete(target, context)
            detailsTarget = null
        }
    }) }

    reactivateTarget?.let { target -> AddEditReminderDialog(reminder = target, existingReminders = reminderList, onDismiss = { reactivateTarget = null }, onSave = { updated ->
        viewModel.update(updated.copy(completed = false, completedAt = null, active = true, snoozedUntil = null, snoozeCount = 0), context)
        reactivateTarget = null
    }) }

    deleteTarget?.let { request ->
        ReminderDeleteDialog(
            reminder = request.reminder,
            occurrenceMillis = request.occurrenceMillis,
            onDismiss = { deleteTarget = null },
            onDeleteOccurrence = { viewModel.skipOccurrence(request.reminder, request.occurrenceMillis, context); deleteTarget = null },
            onDeleteSeries = { viewModel.delete(request.reminder, context); deleteTarget = null }
        )
    }

    actionTarget?.let { target -> AlertDialog(onDismissRequest = { actionTarget = null }, title = { Text(target.title) }, text = { Text("Choose an action for this reminder.") }, confirmButton = { TextButton(onClick = { viewModel.complete(target, context); actionTarget = null }) { Text("Mark complete") } }, dismissButton = { TextButton(onClick = { deleteTarget = ReminderDeleteRequest(target, target.scheduledAt); actionTarget = null }) { Text("Delete") } }) }
}

@Composable
fun SummaryCard(title: String, count: Int, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val container = when (title) { "Today" -> MaterialTheme.colorScheme.primaryContainer; "Upcoming" -> MaterialTheme.colorScheme.tertiaryContainer; else -> MaterialTheme.colorScheme.secondaryContainer }
    ElevatedCard(onClick = onClick, modifier = modifier.padding(4.dp).height(92.dp), colors = CardDefaults.elevatedCardColors(containerColor = container), elevation = CardDefaults.elevatedCardElevation(defaultElevation = 1.dp)) {
        Column(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 12.dp), verticalArrangement = Arrangement.Center) { Text(title, style = MaterialTheme.typography.labelLarge, maxLines = 1); Text(count.toString(), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold) }
    }
}

@Composable
fun HomeScreen(reminders: List<ReminderEntity>, onEdit: (ReminderEntity) -> Unit, onDelete: (ReminderEntity) -> Unit, onOpenCategory: (String) -> Unit, onLongPress: (ReminderEntity) -> Unit) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(60_000); now = System.currentTimeMillis() } }
    val sections = remember(reminders, now) { classifyReminders(reminders, now) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
        item {
            Text(LocalDate.now().format(DateTimeFormatter.ofPattern("EEEE, ${AppPreferencesState.datePattern.value}", Locale.getDefault())), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                SummaryCard("Today", sections.today.size, Modifier.weight(1f)) { onOpenCategory("Today") }
                SummaryCard("Snoozed", sections.snoozed.size, Modifier.weight(1f)) { onOpenCategory("Snoozed") }
                SummaryCard("Upcoming", sections.upcoming.size, Modifier.weight(1f)) { onOpenCategory("Upcoming") }
            }
            Spacer(Modifier.height(16.dp))
        }
        if (sections.snoozed.isNotEmpty()) {
            item { Text("Snoozed", style = MaterialTheme.typography.titleLarge); Spacer(Modifier.height(8.dp)) }
            items(sections.snoozed) { ReminderRow(it, onEdit, onDelete, showDeleteIcon = false, onLongPress = onLongPress) }
        }
        item { Text("Today", style = MaterialTheme.typography.titleLarge); Spacer(Modifier.height(8.dp)) }
        if (sections.today.isEmpty()) item { EmptyState("No upcoming reminders today") } else items(sections.today) { ReminderRow(it, onEdit, onDelete, showDeleteIcon = false, onLongPress = onLongPress) }
        item { Spacer(Modifier.height(16.dp)); Text("Tomorrow", style = MaterialTheme.typography.titleLarge); Spacer(Modifier.height(8.dp)) }
        if (sections.tomorrow.isEmpty()) item { EmptyState("No reminders tomorrow") } else items(sections.tomorrow) { ReminderRow(it, onEdit, onDelete, showDeleteIcon = false, onLongPress = onLongPress) }
        if (sections.overdue.isNotEmpty()) {
            item { Spacer(Modifier.height(16.dp)); Text("Overdue", style = MaterialTheme.typography.titleLarge); Spacer(Modifier.height(8.dp)) }
            items(sections.overdue) { ReminderRow(it, onEdit, onDelete, showDeleteIcon = false, onLongPress = onLongPress) }
        }
    }
}

@Composable
fun EmptyState(text: String) { Box(Modifier.fillMaxWidth().height(96.dp), contentAlignment = Alignment.Center) { Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant) } }

internal fun formatReminderDateTime(millis: Long): String {
    val pattern = AppPreferencesState.datePattern.value
    val timePattern = if (AppPreferencesState.use24Hour.value) "HH:mm" else "h:mm a"
    return Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("$pattern · $timePattern", Locale.getDefault()))
}

@Composable
internal fun priorityColor(priority: String): Color = when (priority.uppercase()) {
    "HIGH" -> MaterialTheme.colorScheme.error
    "LOW" -> MaterialTheme.colorScheme.onSurfaceVariant
    else -> MaterialTheme.colorScheme.secondary
}

private fun priorityLabel(priority: String): String = when (priority.uppercase()) {
    "HIGH" -> "High"
    "LOW" -> "Low"
    else -> "Medium"
}

@Composable
private fun PriorityBadge(priority: String) {
    val color = priorityColor(priority)
    Surface(
        color = color.copy(alpha = 0.14f),
        contentColor = color,
        shape = androidx.compose.foundation.shape.CircleShape
    ) {
        Row(
            Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Flag, contentDescription = "${priorityLabel(priority)} priority", modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(4.dp))
            Text(priorityLabel(priority), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
fun ReminderRow(reminder: ReminderEntity, onEdit: (ReminderEntity) -> Unit, onDelete: (ReminderEntity) -> Unit, showDeleteIcon: Boolean = true, onLongPress: ((ReminderEntity) -> Unit)? = null) {
    ElevatedCard(Modifier.fillMaxWidth().padding(vertical = 4.dp).combinedClickable(onClick = { onEdit(reminder) }, onLongClick = { onLongPress?.invoke(reminder) })) {
        Column(Modifier.padding(14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { ReminderCardContent(reminder, descriptionMaxLines = 2, showRepeat = true) }
                if (reminder.completed) Icon(Icons.Default.CheckCircle, "Completed", tint = MaterialTheme.colorScheme.primary)
                if (showDeleteIcon) IconButton(onClick = { onDelete(reminder) }) { Icon(Icons.Default.Delete, "Delete") }
            }
        }
    }
}

@Composable
fun ReminderList(reminders: List<ReminderEntity>, title: String, vm: ReminderViewModel, context: Context, initialFilter: String = "All", onDetails: (ReminderEntity) -> Unit = {}) {
    var deleteTarget by remember { mutableStateOf<ReminderDeleteRequest?>(null) }
    var reactivateTarget by remember { mutableStateOf<ReminderEntity?>(null) }
    var filter by remember(initialFilter) { mutableStateOf(initialFilter) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(60_000); now = System.currentTimeMillis() } }
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val filtered = remember(reminders, filter, now) {
        reminders.filter { reminder ->
            when (filter) {
                "Upcoming" -> reminder.active && !reminder.completed && reminder.snoozedUntil == null &&
                    Instant.ofEpochMilli(reminder.scheduledAt).atZone(zone).toLocalDate().isAfter(today.plusDays(1))
                "Today" -> reminder.active && !reminder.completed && reminder.snoozedUntil == null &&
                    reminder.scheduledAt >= now &&
                    Instant.ofEpochMilli(reminder.scheduledAt).atZone(zone).toLocalDate() == today
                "Snoozed" -> reminder.active && !reminder.completed && reminder.snoozedUntil != null
                "Overdue" -> !reminder.completed && (
                    reminder.dueAt?.let { it < now } == true ||
                        (reminder.active && (reminder.snoozedUntil ?: reminder.scheduledAt) < now)
                    )
                "Paused" -> !reminder.active && !reminder.completed
                "Completed" -> reminder.completed
                "Recurring" -> reminder.recurrenceType != "NONE"
                "High priority" -> reminder.priority == "HIGH"
                "Medium priority" -> reminder.priority == "DEFAULT"
                "Low priority" -> reminder.priority == "LOW"
                else -> true
            }
        }.sortedWith(compareBy<ReminderEntity> {
            when {
                it.completed -> 3
                it.snoozedUntil?.let { until -> until > now } == true -> 2
                it.scheduledAt <= now -> 0
                else -> 1
            }
        }.thenBy { it.snoozedUntil ?: it.scheduledAt })
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
        item { LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("All", "Upcoming", "Today", "Snoozed", "Overdue", "Paused", "Completed", "Recurring", "High priority", "Medium priority", "Low priority").forEach { option -> item { FilterChip(selected = filter == option, onClick = { filter = option }, label = { Text(option) }) } } }; Spacer(Modifier.height(10.dp)) }
        if (filtered.isEmpty()) item { EmptyState("No reminders in this category") }
        items(filtered, key = { it.id }) { reminder ->
            ElevatedCard(onClick = { onDetails(reminder) }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { ReminderRowContent(reminder) }
                    IconButton(onClick = {
                        if (reminder.completed && reminder.scheduledAt <= now) reactivateTarget = reminder
                        else vm.complete(reminder, context)
                    }) { Icon(if (reminder.completed) Icons.Default.Refresh else Icons.Default.Check, if (reminder.completed) "Reactivate reminder" else "Mark complete") }
                    IconButton(onClick = { deleteTarget = ReminderDeleteRequest(reminder, reminder.scheduledAt) }) { Icon(Icons.Default.Delete, "Delete") }
                }
            }
        }
    }
    deleteTarget?.let { request ->
        ReminderDeleteDialog(
            reminder = request.reminder,
            occurrenceMillis = request.occurrenceMillis,
            onDismiss = { deleteTarget = null },
            onDeleteOccurrence = { vm.skipOccurrence(request.reminder, request.occurrenceMillis, context); deleteTarget = null },
            onDeleteSeries = { vm.delete(request.reminder, context); deleteTarget = null }
        )
    }
    reactivateTarget?.let { target ->
        AddEditReminderDialog(reminder = target, existingReminders = reminders, onDismiss = { reactivateTarget = null }, onSave = { updated ->
            vm.update(updated.copy(completed = false, completedAt = null, active = true, snoozedUntil = null, snoozeCount = 0), context)
            reactivateTarget = null
        })
    }
}

@Composable
fun ReminderRowContent(reminder: ReminderEntity) {
    ReminderCardContent(reminder, modifier = Modifier.padding(4.dp))
}

@Composable
private fun ReminderCardContent(
    reminder: ReminderEntity,
    modifier: Modifier = Modifier,
    descriptionMaxLines: Int = Int.MAX_VALUE,
    showRepeat: Boolean = false
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                reminder.title,
                Modifier.weight(1f),
                fontWeight = FontWeight.SemiBold
            )
            PriorityBadge(reminder.priority)
        }
        if (reminder.description.isNotBlank()) {
            Text(reminder.description, maxLines = descriptionMaxLines)
        }
        Text(formatReminderDateTime(reminder.scheduledAt), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        reminder.snoozedUntil?.let {
            Text(formatReminderDateTime(it), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
        reminder.dueAt?.let {
            Text("Due: " + formatReminderDateTime(it), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
        }
        if (showRepeat && reminder.recurrenceType != "NONE") {
            Text("Repeats: ${reminder.recurrenceType.lowercase()}", style = MaterialTheme.typography.labelMedium)
        }
    }
}

internal fun reminderRepeatDetails(reminder: ReminderEntity): String? {
    val interval = reminder.interval.coerceAtLeast(1)
    val zone = runCatching { ZoneId.of(reminder.timezone) }.getOrDefault(ZoneId.systemDefault())
    val scheduledDate = Instant.ofEpochMilli(reminder.scheduledAt).atZone(zone).toLocalDate()
    val selectedDays = reminder.weekdays.split(",").mapNotNull { value ->
        runCatching { DayOfWeek.valueOf(value.trim().uppercase()) }.getOrNull()
    }.toSet()
    val days = DayOfWeek.values().filter { it in selectedDays }
        .joinToString(", ") { it.name.lowercase().replaceFirstChar { first -> first.uppercase() } }
    val dayOfMonth = if (reminder.monthlyDaySet) reminder.monthlyDay else scheduledDate.dayOfMonth
    val month = if (reminder.yearlyDateSet) reminder.yearlyMonth else scheduledDate.monthValue
    val yearDay = if (reminder.yearlyDateSet) reminder.yearlyDay else scheduledDate.dayOfMonth
    val monthName = Month.of(month.coerceIn(1, 12)).name.lowercase()
        .replaceFirstChar { first -> first.uppercase() }
    fun intervalLabel(unit: String) = if (interval == 1) "Every $unit" else "Every $interval ${unit}s"

    return when (reminder.recurrenceType) {
        "NONE" -> null
        "DAILY" -> intervalLabel("day")
        "WEEKLY" -> intervalLabel("week") + if (days.isNotBlank()) " on $days" else ""
        "MONTHLY" -> intervalLabel("month") + " on the ${dayOfMonth.ordinalDay()}"
        "YEARLY" -> intervalLabel("year") + " on $monthName ${yearDay.ordinalDay()}"
        "CUSTOM_DAYS" -> intervalLabel("day")
        "CUSTOM_WEEKS" -> intervalLabel("week") + if (days.isNotBlank()) " on $days" else ""
        "CUSTOM_MONTHS" -> intervalLabel("month") + " on the ${dayOfMonth.ordinalDay()}"
        "CUSTOM_YEARS" -> intervalLabel("year") + " on $monthName ${yearDay.ordinalDay()}"
        else -> reminder.recurrenceType.lowercase().replace('_', ' ')
    }
}

private fun Int.ordinalDay(): String {
    val suffix = when {
        this % 100 in 11..13 -> "th"
        this % 10 == 1 -> "st"
        this % 10 == 2 -> "nd"
        this % 10 == 3 -> "rd"
        else -> "th"
    }
    return "$this$suffix"
}

@Composable
fun ReminderDetailsDialog(reminder: ReminderEntity, occurrenceMillis: Long, onDismiss: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit, onPause: () -> Unit, onComplete: () -> Unit) {
    val typeLabel = when (reminder.alarmType) {
        "LOUD_ALARM" -> "Alarm"
        "SILENT_REMINDER" -> "Silent reminder"
        else -> "Notification"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        reminder.title,
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    PriorityBadge(reminder.priority)
                }
                if (reminder.description.isNotBlank()) {
                    Text(
                        reminder.description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        },
        text = {
            Column(
                Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ReminderDetailRow(Icons.Default.CalendarMonth, "Reminder", formatReminderDateTime(occurrenceMillis))
                reminder.dueAt?.let {
                    val occurrenceDueAt = if (reminder.recurrenceType == "NONE") it
                    else it + (occurrenceMillis - reminder.scheduledAt)
                    ReminderDetailRow(Icons.Default.Alarm, "Due", formatReminderDateTime(occurrenceDueAt), isError = true)
                }
                ReminderDetailRow(Icons.Default.Notifications, "Type", typeLabel)
                reminderRepeatDetails(reminder)?.let { ReminderDetailRow(Icons.Default.Repeat, "Repeats", it) }
                reminder.snoozedUntil?.let { ReminderDetailRow(Icons.Default.Snooze, "Next alarm", formatReminderDateTime(it)) }
                if (reminder.recurrenceType != "NONE") {
                    reminder.repeatUntil?.let {
                        ReminderDetailRow(
                            Icons.Default.Event,
                            "Repeat ends",
                            Instant.ofEpochMilli(it).atZone(ZoneId.of(reminder.timezone))
                                .format(DateTimeFormatter.ofPattern(AppPreferencesState.datePattern.value))
                        )
                    }
                    reminder.maxOccurrences?.let { ReminderDetailRow(Icons.Default.Repeat, "Maximum repeats", it.toString()) }
                }
            }
        },
        confirmButton = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!reminder.completed) {
                    Button(
                        onClick = onPause,
                        Modifier.fillMaxWidth().height(52.dp),
                        shape = RoundedCornerShape(28.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    ) {
                        Icon(if (reminder.active) Icons.Default.Pause else Icons.Default.PlayArrow, null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (reminder.active) "Pause reminder" else "Resume reminder", fontWeight = FontWeight.SemiBold)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ReminderActionButton(
                        Icons.Default.Edit,
                        "Edit",
                        Modifier.weight(1f),
                        onEdit
                    )
                    ReminderActionButton(
                        if (reminder.completed) Icons.Default.Refresh else Icons.Default.Check,
                        when {
                            reminder.completed -> "Reactivate"
                            reminder.recurrenceType != "NONE" -> "Complete occurrence"
                            else -> "Complete"
                        },
                        Modifier.weight(1f),
                        onComplete
                    )
                    ReminderActionButton(
                        Icons.Default.Delete,
                        "Delete",
                        Modifier.weight(1f),
                        onDelete,
                        isDestructive = true
                    )
                }
            }
        },
        shape = RoundedCornerShape(24.dp),
        containerColor = MaterialTheme.colorScheme.surface
    )
}

@Composable
private fun ReminderDetailRow(icon: ImageVector, label: String, value: String, isError: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(
            Modifier.size(38.dp),
            shape = RoundedCornerShape(13.dp),
            color = if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                value,
                style = MaterialTheme.typography.bodyMedium,
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun ReminderActionButton(
    icon: ImageVector,
    label: String,
    modifier: Modifier,
    onClick: () -> Unit,
    isDestructive: Boolean = false
) {
    val container = if (isDestructive) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer
    val content = if (isDestructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onPrimaryContainer
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 76.dp),
        shape = RoundedCornerShape(18.dp),
        colors = ButtonDefaults.filledTonalButtonColors(containerColor = container, contentColor = content),
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(icon, contentDescription = null)
            Text(label, style = MaterialTheme.typography.labelMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}

@Composable
private fun ReminderDeleteDialog(
    reminder: ReminderEntity,
    occurrenceMillis: Long,
    onDismiss: () -> Unit,
    onDeleteOccurrence: () -> Unit,
    onDeleteSeries: () -> Unit
) {
    val recurring = reminder.recurrenceType != "NONE"
    val canDeleteOccurrence = recurring && !reminder.completed &&
        occurrenceMillis >= reminder.scheduledAt
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (recurring) "Delete recurring reminder?" else "Delete reminder?") },
        text = {
            Text(
                if (recurring) "Choose whether to delete this occurrence or the entire series."
                else "This permanently removes ${reminder.title}."
            )
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (canDeleteOccurrence) {
                    TextButton(onClick = onDeleteOccurrence) { Text("Only this occurrence") }
                }
                TextButton(onClick = onDeleteSeries) {
                    Text(if (recurring) "Entire series" else "Delete")
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun SearchScreen(reminders: List<ReminderEntity>, onEdit: (ReminderEntity) -> Unit, onDelete: (ReminderEntity) -> Unit) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(query, reminders) { reminders.filter { it.title.contains(query, true) || it.description.contains(query, true) } }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Search title or description") }, leadingIcon = { Icon(Icons.Default.Search, null) })
        Spacer(Modifier.height(12.dp))
        LazyColumn { if (filtered.isEmpty()) item { EmptyState("No matching reminders") } else items(filtered) { ReminderRow(it, onEdit, onDelete) } }
    }
}

@Composable
fun CalendarScreen(reminders: List<ReminderEntity>, onEdit: (ReminderEntity, Long) -> Unit, onDelete: (ReminderEntity, Long) -> Unit, onAdd: (LocalDate) -> Unit) {
    var month by remember { mutableStateOf(YearMonth.now()) }
    var selectedDate by remember { mutableStateOf(LocalDate.now()) }
    val zone = ZoneId.systemDefault()
    val monthStart = month.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val monthEnd = month.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val occurrenceCounts = remember(reminders, month) {
        reminders.flatMap { reminder -> RecurrenceEngine.occurrencesInRange(reminder, monthStart, monthEnd) }
            .groupingBy { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }.eachCount()
    }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            IconButton(onClick = { month = month.minusMonths(1) }) { Icon(Icons.Default.ChevronLeft, "Previous month") }
            Text(month.format(DateTimeFormatter.ofPattern("MMMM yyyy")), style = MaterialTheme.typography.titleMedium)
            IconButton(onClick = { month = month.plusMonths(1) }) { Icon(Icons.Default.ChevronRight, "Next month") }
        }
        val first = month.atDay(1)
        val weekStart = AppPreferencesState.startOfWeek.intValue
        val startOffset = (first.dayOfWeek.value - weekStart + 7) % 7
        val days = month.lengthOfMonth()
        Column {
            val weekLabels = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                repeat(7) { index -> Text(weekLabels[(weekStart - 1 + index) % 7], Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
            }
            for (row in 0 until 6) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    for (col in 0 until 7) {
                        val index = row * 7 + col - startOffset + 1
                        if (index in 1..days) {
                            val date = month.atDay(index)
                            val count = occurrenceCounts[date] ?: 0
                            TextButton(
                                onClick = { selectedDate = date },
                                Modifier.weight(1f).aspectRatio(1f).semantics {
                                    val reminderLabel = if (count == 1) "reminder" else "reminders"
                                    contentDescription = "${date.format(DateTimeFormatter.ofPattern(AppPreferencesState.datePattern.value))}, $count $reminderLabel"
                                },
                                colors = ButtonDefaults.textButtonColors(containerColor = if (selectedDate == date) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) { Text(index.toString()); if (count > 0) Text(count.toString(), style = MaterialTheme.typography.labelSmall) }
                            }
                        } else Spacer(Modifier.weight(1f).aspectRatio(1f))
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp)); Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Text(selectedDate.format(DateTimeFormatter.ofPattern(AppPreferencesState.datePattern.value)), style = MaterialTheme.typography.titleMedium); Spacer(Modifier.weight(1f)); TextButton(onClick = { onAdd(selectedDate) }) { Text("Add") } }
        val dayStart = selectedDate.atStartOfDay(zone).toInstant().toEpochMilli()
        val dayEnd = selectedDate.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val selected = reminders.filter { RecurrenceEngine.occurrencesInRange(it, dayStart, dayEnd).isNotEmpty() }
        if (selected.isEmpty()) EmptyState("No reminders for this date") else LazyColumn {
            items(selected) { reminder ->
                val occurrence = RecurrenceEngine.occurrencesInRange(reminder, dayStart, dayEnd).firstOrNull()
                    ?: reminder.scheduledAt
                ReminderRow(reminder, { onEdit(reminder, occurrence) }, { onDelete(reminder, occurrence) })
            }
        }
    }
}

@Composable
fun SettingsScreen(context: Context, selectedCategory: String?, onSelectCategory: (String?) -> Unit) {
    val prefs = remember { context.getSharedPreferences("reminder_settings", Context.MODE_PRIVATE) }
    var dark by remember { mutableStateOf(prefs.getBoolean("dark", false)) }
    var twentyFour by remember { mutableStateOf(prefs.getBoolean("24h", false)) }
    var vibration by remember { mutableStateOf(prefs.getBoolean("vibration", true)) }
    var defaultSound by remember { mutableStateOf(prefs.getBoolean("default_sound", true)) }
    var fontScale by remember { mutableFloatStateOf(prefs.getFloat("font_scale", 1f)) }
    var datePattern by remember { mutableStateOf(prefs.getString("date_pattern", "MMM d, yyyy") ?: "MMM d, yyyy") }
    var weekStart by remember { mutableIntStateOf(prefs.getInt("start_of_week", DayOfWeek.SUNDAY.value)) }
    var defaultAlarmType by remember { mutableStateOf(prefs.getString("default_alarm_type", "LOUD_ALARM") ?: "LOUD_ALARM") }
    var alarmVolume by remember { mutableIntStateOf(prefs.getInt("alarm_volume", 100).coerceIn(0, 100)) }
    var notificationsEnabled by remember { mutableStateOf(prefs.getBoolean("notifications_enabled", true)) }
    var notificationSound by remember { mutableStateOf(prefs.getBoolean("notification_sound", true)) }
    var notificationVibration by remember { mutableStateOf(prefs.getBoolean("notification_vibration", true)) }
    var openAlarmFromNotification by remember { mutableStateOf(prefs.getString("notification_behavior", "ALARM_SCREEN") != "APP") }
    var snoozeUnit by remember { mutableStateOf(prefs.getString("snooze_unit", "MINUTES") ?: "MINUTES") }
    var snoozeValue by remember { mutableStateOf(prefs.getInt("snooze", 10).let { minutes -> when (prefs.getString("snooze_unit", "MINUTES")) { "HOURS" -> minutes / 60; "DAYS" -> minutes / 1440; else -> minutes } }.toString()) }
    var snoozeLimit by remember { mutableIntStateOf(prefs.getInt("snooze_limit", 5).let { if (it < 1) 5 else it }) }
    var cleanupValue by remember { mutableStateOf(prefs.getInt("cleanup_value", 30).toString()) }
    var cleanupUnit by remember { mutableStateOf(prefs.getString("cleanup_unit", "DAYS") ?: "DAYS") }
    var defaultRingtoneUri by remember { mutableStateOf(prefs.getString("default_ringtone_uri", null)) }
    var snoozeUnitMenu by remember { mutableStateOf(false) }
    var testRingtone by remember { mutableStateOf<android.media.Ringtone?>(null) }
    var showPrivacy by remember { mutableStateOf(false) }
    var showTerms by remember { mutableStateOf(false) }
    var showSupport by remember { mutableStateOf(false) }
    var alarmRingMinutes by remember { mutableIntStateOf(prefs.getInt("alarm_ring_minutes", 5).coerceIn(1, 30)) }
    val scope = rememberCoroutineScope()

    DisposableEffect(Unit) { onDispose { testRingtone?.stop() } }

    val ringtonePicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            defaultRingtoneUri = result.data?.pickedRingtoneUri()?.toString()
            prefs.edit().putString("default_ringtone_uri", defaultRingtoneUri).apply()
        }
    }
    val ringtoneName = remember(defaultRingtoneUri) {
        defaultRingtoneUri?.let { uri -> try { RingtoneManager.getRingtone(context, Uri.parse(uri))?.getTitle(context) } catch (_: Exception) { null } } ?: "System default alarm"
    }

    fun saveDefaultSnooze(valueText: String = snoozeValue, unit: String = snoozeUnit) {
        val value = valueText.toIntOrNull()?.coerceIn(1, 365) ?: 10
        val minutes = when (unit) { "HOURS" -> value * 60; "DAYS" -> value * 1440; else -> value }
        prefs.edit().putInt("snooze", minutes).putString("snooze_unit", unit).apply()
    }

    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (selectedCategory == null) {
            val categories = listOf(
                "General settings" to Icons.Default.Tune,
                "Snooze settings" to Icons.Default.Alarm,
                "Alarm & sound" to Icons.Default.VolumeUp,
                "Notification settings" to Icons.Default.Notifications,
                "Data & storage" to Icons.Default.CloudOff,
                "About" to Icons.Default.Info
            )
            items(categories.size) { index ->
                val (title, icon) = categories[index]
                ElevatedCard(onClick = { onSelectCategory(title) }, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(12.dp))
                        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        Icon(Icons.Default.ChevronRight, null)
                    }
                }
            }
            return@LazyColumn
        }

        if (selectedCategory == "General settings") item { SettingsCard(null) {
            SettingsToggle("Dark theme", dark) { dark = it; prefs.edit().putBoolean("dark", it).apply(); AppPreferencesState.darkMode.value = it }
            SettingsToggle("24-hour time", twentyFour) { twentyFour = it; prefs.edit().putBoolean("24h", it).apply(); AppPreferencesState.use24Hour.value = it }
            Text("Font size", style = MaterialTheme.typography.labelLarge)
            val sizes = listOf("Small" to 0.85f, "Medium" to 1f, "Large" to 1.15f, "Extra large" to 1.3f)
            sizes.chunked(2).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { (label, scale) ->
                        FilterChip(selected = fontScale == scale, onClick = { fontScale = scale; AppPreferencesState.fontScale.floatValue = scale; prefs.edit().putFloat("font_scale", scale).apply() }, label = { Text(label) }, modifier = Modifier.weight(1f))
                    }
                }
            }
            Slider(value = fontScale, onValueChange = { value -> fontScale = value; AppPreferencesState.fontScale.floatValue = value }, onValueChangeFinished = { prefs.edit().putFloat("font_scale", fontScale).apply() }, valueRange = 0.85f..1.3f)
            TextButton(onClick = { fontScale = 1f; AppPreferencesState.fontScale.floatValue = 1f; prefs.edit().putFloat("font_scale", 1f).apply() }) { Text("Reset to medium") }
            Text("Date format", style = MaterialTheme.typography.labelLarge)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("MMM d, yyyy", "dd/MM/yyyy", "yyyy-MM-dd").forEach { pattern ->
                    FilterChip(selected = datePattern == pattern, onClick = { datePattern = pattern; AppPreferencesState.datePattern.value = pattern; prefs.edit().putString("date_pattern", pattern).apply() }, label = { Text(when (pattern) { "dd/MM/yyyy" -> "D/M/Y"; "yyyy-MM-dd" -> "Y-M-D"; else -> "M D, Y" }) }, modifier = Modifier.weight(1f))
                }
            }
            Text("Start of week", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(DayOfWeek.MONDAY, DayOfWeek.SUNDAY).forEach { day ->
                    FilterChip(selected = weekStart == day.value, onClick = { weekStart = day.value; AppPreferencesState.startOfWeek.intValue = day.value; prefs.edit().putInt("start_of_week", day.value).apply() }, label = { Text(day.name.lowercase().replaceFirstChar { it.uppercase() }) })
                }
            }
            Text("Default reminder type", style = MaterialTheme.typography.labelLarge)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("NOTIFICATION" to "Notification", "LOUD_ALARM" to "Alarm").forEach { (type, label) ->
                    FilterChip(selected = defaultAlarmType == type, onClick = { defaultAlarmType = type; prefs.edit().putString("default_alarm_type", type).apply() }, label = { Text(label) }, modifier = Modifier.weight(1f))
                }
            }
        } }
        if (selectedCategory == "Snooze settings") item { SettingsCard(null) {
            Text("Use this when a reminder is snoozed without a custom duration.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(10.dp)); Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(snoozeValue, { val value = it.filter(Char::isDigit).take(3); snoozeValue = value; saveDefaultSnooze(value, snoozeUnit) }, Modifier.weight(1f), label = { Text("Value") }, singleLine = true)
                Box {
                    OutlinedButton(onClick = { snoozeUnitMenu = true }) { Text(snoozeUnit.lowercase().replaceFirstChar { it.uppercase() }); Icon(Icons.Default.ArrowDropDown, null) }
                    DropdownMenu(expanded = snoozeUnitMenu, onDismissRequest = { snoozeUnitMenu = false }) {
                        listOf("MINUTES", "HOURS", "DAYS").forEach { unit -> DropdownMenuItem(text = { Text(unit.lowercase().replaceFirstChar { it.uppercase() }) }, onClick = { snoozeUnit = unit; snoozeUnitMenu = false; saveDefaultSnooze(snoozeValue, unit) }) }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text("Maximum snoozes per reminder occurrence", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) { listOf(1 to "1", 2 to "2", 3 to "3", 5 to "5", 10 to "10").forEach { (limit, label) -> FilterChip(selected = snoozeLimit == limit, onClick = { snoozeLimit = limit; prefs.edit().putInt("snooze_limit", limit).apply() }, label = { Text(label) }) } }
        } }
        if (selectedCategory == "Alarm & sound") item { SettingsCard(null) {
            Text("Ringing duration", style = MaterialTheme.typography.labelLarge)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(1, 2, 5, 10, 30).forEach { minutes -> FilterChip(selected = alarmRingMinutes == minutes, onClick = { alarmRingMinutes = minutes; prefs.edit().putInt("alarm_ring_minutes", minutes).apply() }, label = { Text("${minutes}m") }, modifier = Modifier.weight(1f)) }
            }
            SettingsToggle("Default sound", defaultSound) { defaultSound = it; prefs.edit().putBoolean("default_sound", it).apply() }
            SettingsToggle("Default vibration", vibration) { vibration = it; prefs.edit().putBoolean("vibration", it).apply() }
            Text("Used by all reminders unless a specific reminder overrides it.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(10.dp)); OutlinedButton(onClick = {
                val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply { putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM); putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true); putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true); defaultRingtoneUri?.let { putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, Uri.parse(it)) } }
                ringtonePicker.launch(intent)
            }, Modifier.fillMaxWidth()) { Text("$ringtoneName") }
            if (defaultRingtoneUri != null) TextButton(onClick = { defaultRingtoneUri = null; prefs.edit().remove("default_ringtone_uri").apply() }) { Text("Use system default") }
            Text("Alarm volume: $alarmVolume%", style = MaterialTheme.typography.labelLarge)
            Slider(value = alarmVolume.toFloat(), onValueChange = { alarmVolume = it.roundToInt().coerceIn(0, 100) }, onValueChangeFinished = { prefs.edit().putInt("alarm_volume", alarmVolume).apply() }, valueRange = 0f..100f, enabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) Text("Per-ringtone volume requires Android 9 or later; this device uses its system alarm volume.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = {
                testRingtone?.stop()
                val uri = defaultRingtoneUri?.let(Uri::parse) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                val test = RingtoneManager.getRingtone(context, uri)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) test?.volume = alarmVolume / 100f
                testRingtone = test
                test?.play()
                scope.launch { kotlinx.coroutines.delay(4000); if (testRingtone === test) { test?.stop(); testRingtone = null } }
            }, enabled = alarmVolume > 0) { Icon(Icons.Default.PlayArrow, "Test ringtone"); Text("Test ringtone") }
            Spacer(Modifier.height(12.dp))
            Text("Alarm access", style = MaterialTheme.typography.labelLarge)
            val alarmManager = context.getSystemService(AlarmManager::class.java)
            val exact = Build.VERSION.SDK_INT < 31 || alarmManager.canScheduleExactAlarms()
            Text(if (exact) "Exact alarms are available" else "Exact alarm access is disabled. Open system settings to enable it.", style = MaterialTheme.typography.bodyMedium)
            if (!exact) TextButton(onClick = { context.startActivity(Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK }) }) { Text("Open exact alarm settings") }
            if (Build.VERSION.SDK_INT >= 34) {
                val manager = context.getSystemService(NotificationManager::class.java)
                val fullScreenAllowed = manager.canUseFullScreenIntent()
                Spacer(Modifier.height(8.dp)); Text(if (fullScreenAllowed) "Full-screen alarm access is available. Loud alarms can open the alarm controls over the lock screen." else "Android will show a notification instead of opening the alarm controls. Tap the notification to snooze or stop.", style = MaterialTheme.typography.bodyMedium)
                if (!fullScreenAllowed) TextButton(onClick = { context.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT).setData(Uri.parse("package:${context.packageName}")).apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK }) }) { Text("Open full-screen alarm settings") }
            }
        } }
        if (selectedCategory == "Notification settings") item { SettingsCard(null) {
            SettingsToggle("Notifications", notificationsEnabled) { notificationsEnabled = it; prefs.edit().putBoolean("notifications_enabled", it).apply() }
            SettingsToggle("Sound", notificationSound) { notificationSound = it; prefs.edit().putBoolean("notification_sound", it).apply() }
            SettingsToggle("Vibration", notificationVibration) { notificationVibration = it; prefs.edit().putBoolean("notification_vibration", it).apply() }
            Text("When notification is tapped", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = openAlarmFromNotification, onClick = { openAlarmFromNotification = true; prefs.edit().putString("notification_behavior", "ALARM_SCREEN").apply() }, label = { Text("Alarm screen") })
                FilterChip(selected = !openAlarmFromNotification, onClick = { openAlarmFromNotification = false; prefs.edit().putString("notification_behavior", "APP").apply() }, label = { Text("Home screen") })
            }
            Text("Notification delivery also follows Android notification permission and channel settings.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } }
        if (selectedCategory == "Data & storage") item { SettingsCard(null) {
            Text("Backup & Restore", style = MaterialTheme.typography.labelLarge)
            Text("Coming Soon", color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.SemiBold)
        } }
        if (selectedCategory == "Data & storage") item { SettingsCard(null) {
            Text("Auto-delete completed reminders", style = MaterialTheme.typography.labelLarge)
            Text("Completed reminders older than this period will be removed from device storage.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(10.dp)); Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(cleanupValue, { value -> cleanupValue = value.filter(Char::isDigit).take(3); prefs.edit().putInt("cleanup_value", cleanupValue.toIntOrNull()?.coerceIn(1, 365) ?: 30).apply(); CleanupWorker.schedule(context); CleanupWorker.runNow(context) }, Modifier.weight(1f), label = { Text("") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { listOf("DAYS", "MONTHS", "YEARS").forEach { unit -> FilterChip(selected = cleanupUnit == unit, onClick = { cleanupUnit = unit; prefs.edit().putString("cleanup_unit", unit).apply(); CleanupWorker.schedule(context); CleanupWorker.runNow(context) }, label = { Text(unit.lowercase().replaceFirstChar { it.uppercase() }) }) } }
            }
        } }
        if (selectedCategory == "About") item { SettingsCard(null) {
            Text("Kram", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("Version ${context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "Unknown"}", style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { showPrivacy = true }) { Text("Privacy Policy") }
            TextButton(onClick = { showTerms = true }) { Text("Terms & Conditions") }
            TextButton(onClick = { showSupport = true }) { Text("Contact / Support") }
        } }
    }

    if (showPrivacy) {
        AlertDialog(onDismissRequest = { showPrivacy = false }, title = { Text("Privacy Policy") }, text = { Text("Kram stores reminders and preferences locally on this device. It does not collect analytics, send reminder data to a server, or use advertising services. Android permission settings control notifications, alarms, and system audio.") }, confirmButton = { TextButton(onClick = { showPrivacy = false }) { Text("Close") } })
    }
    if (showTerms) {
        AlertDialog(onDismissRequest = { showTerms = false }, title = { Text("Terms & Conditions") }, text = { Text("Kram is provided for personal reminder management. The user is responsible for keeping important deadlines backed up and checking Android battery, notification, exact alarm, and full-screen permission settings. Device or operating-system restrictions can affect alarm delivery.") }, confirmButton = { TextButton(onClick = { showTerms = false }) { Text("Close") } })
    }
    if (showSupport) {
        AlertDialog(onDismissRequest = { showSupport = false }, title = { Text("Contact / Support") }, text = { Text("For support, use the app-store listing or the release channel that provided this build. Include your app version, Android version, and a short description of the issue. Kram does not collect personal or diagnostic data automatically.") }, confirmButton = { TextButton(onClick = { showSupport = false }) { Text("Close") } })
    }

}

@Composable
fun SettingsCard(title: String?, content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f)) {
        Column(Modifier.padding(16.dp)) {
            if (title != null) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
            }
            content()
        }
    }
}

@Composable
fun SettingsToggle(label: String, checked: Boolean, onChecked: (Boolean) -> Unit) { Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) { Text(label); Switch(checked = checked, onCheckedChange = onChecked, modifier = Modifier.semantics { contentDescription = label }) } }

private fun formatManualTime(hour: Int, minute: Int, use24Hour: Boolean): String = if (use24Hour) {
    String.format(Locale.US, "%02d:%02d", hour, minute)
} else {
    LocalTime.of(hour, minute).format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))
}

internal fun isFutureSchedule(scheduledAt: Long, now: Long = System.currentTimeMillis()) = scheduledAt > now

internal fun clockDialLabelAngle(mode: String, index: Int, use24Hour: Boolean): Float =
    if (mode == "MINUTE") index * 30f else index * if (use24Hour) 15f else 30f

internal fun parseManualTime(text: String, use24Hour: Boolean): Pair<Int, Int>? {
    val clean = text.trim().uppercase(Locale.US)
    return if (use24Hour) {
        Regex("^(\\d{1,2}):(\\d{2})$").matchEntire(clean)?.let {
            val hour = it.groupValues[1].toIntOrNull() ?: return null
            val minute = it.groupValues[2].toIntOrNull() ?: return null
            if (hour in 0..23 && minute in 0..59) hour to minute else null
        }
    } else {
        Regex("^(\\d{1,2}):(\\d{2})\\s*(AM|PM)$").matchEntire(clean)?.let {
            val value = it.groupValues[1].toIntOrNull() ?: return null
            val minute = it.groupValues[2].toIntOrNull() ?: return null
            val isPm = it.groupValues[3] == "PM"
            if (value in 1..12 && minute in 0..59) {
                val hour = (value % 12) + if (isPm) 12 else 0
                hour to minute
            } else null
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClockDial(
    timeState: TimePickerState,
    use24Hour: Boolean,
    mode: String,
    period: String,
    onTimeSelected: (Int, Int) -> Unit,
    onHourSelected: () -> Unit
) {
    val primary = MaterialTheme.colorScheme.primary
    val onSurface = MaterialTheme.colorScheme.onSurface
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    val surface = MaterialTheme.colorScheme.surface
    Canvas(Modifier.fillMaxWidth().height(280.dp).pointerInput(mode, use24Hour, timeState.hour, timeState.minute) {
        detectTapGestures { offset ->
            val centerX = size.width / 2f
            val centerY = size.height / 2f
            val angle = ((atan2(offset.y - centerY, offset.x - centerX) * 180f / PI.toFloat()) + 90f + 360f) % 360f
            if (mode == "HOUR") {
                val selected = (round(angle / if (use24Hour) 15f else 30f).toInt()) % (if (use24Hour) 24 else 12)
                timeState.hour = if (use24Hour) selected else (selected % 12) + if (period == "PM") 12 else 0
                onTimeSelected(timeState.hour, timeState.minute)
                onHourSelected()
            } else {
                timeState.minute = (round(angle / 6f).toInt()) % 60
                onTimeSelected(timeState.hour, timeState.minute)
            }
        }
    }) {
        val centerX = size.width / 2f
        val centerY = size.height / 2f
        val radius = size.minDimension / 2f - 26.dp.toPx()
        drawCircle(color = surface)
        drawCircle(color = primary.copy(alpha = 0.10f), radius = radius)

        val selected = if (mode == "HOUR") {
            if (use24Hour) timeState.hour else timeState.hour % 12
        } else timeState.minute
        val step = if (mode == "HOUR") (if (use24Hour) 15f else 30f) else 6f
        val selectedAngle = (selected * step - 90f) * PI.toFloat() / 180f
        val labelRadius = radius * 0.82f
        val handEndX = centerX + cos(selectedAngle) * labelRadius
        val handEndY = centerY + sin(selectedAngle) * labelRadius
        drawLine(color = primary, start = androidx.compose.ui.geometry.Offset(centerX, centerY), end = androidx.compose.ui.geometry.Offset(handEndX, handEndY), strokeWidth = 4.dp.toPx())
        drawCircle(color = primary, radius = 16.dp.toPx(), center = androidx.compose.ui.geometry.Offset(handEndX, handEndY))

        val paint = Paint().apply {
            textAlign = Paint.Align.CENTER
            textSize = 15.dp.toPx()
            typeface = Typeface.DEFAULT_BOLD
        }
        val values = if (mode == "HOUR") {
            if (use24Hour) (0..23).toList() else listOf(12, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11)
        } else (0..55 step 5).toList()
        val selectedLabel = if (mode == "MINUTE") ((timeState.minute + 2) / 5 * 5) % 60
        else if (use24Hour) timeState.hour
        else (timeState.hour % 12).let { if (it == 0) 12 else it }
        values.forEachIndexed { index, value ->
            val angle = (clockDialLabelAngle(mode, index, use24Hour) - 90f) * PI.toFloat() / 180f
            val x = centerX + cos(angle) * labelRadius
            val y = centerY + sin(angle) * labelRadius + paint.textSize / 3f
            paint.color = (if (value == selectedLabel) onPrimary else onSurface).toArgb()
            drawContext.canvas.nativeCanvas.drawText(value.toString(), x, y, paint)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManualTimeDialog(initial: ZonedDateTime, use24Hour: Boolean, onDismiss: () -> Unit, onConfirm: (Int, Int) -> Unit) {
    val timeState = rememberTimePickerState(initialHour = initial.hour, initialMinute = initial.minute, is24Hour = use24Hour)
    var hourValue by remember { mutableStateOf(TextFieldValue(if (use24Hour) "%02d".format(timeState.hour) else (timeState.hour % 12).let { if (it == 0) 12 else it }.toString())) }
    var minuteValue by remember { mutableStateOf(TextFieldValue("%02d".format(timeState.minute))) }
    var period by remember { mutableStateOf(if (timeState.hour >= 12) "PM" else "AM") }
    var clockMode by remember { mutableStateOf("HOUR") }
    var manualError by remember { mutableStateOf(false) }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current

    fun updateClockFromFields(): Boolean {
        val hourNumber = hourValue.text.toIntOrNull()
        val minuteNumber = minuteValue.text.toIntOrNull()
        val validHour = if (use24Hour) hourNumber in 0..23 else hourNumber in 1..12
        val validMinute = minuteNumber in 0..59
        if (validHour && validMinute) {
            val hour24 = if (use24Hour) hourNumber!! else (hourNumber!! % 12) + if (period == "PM") 12 else 0
            timeState.hour = hour24
            timeState.minute = minuteNumber!!
            return true
        }
        return false
    }

    fun updateFieldsFromClock(hour: Int, minute: Int) {
        focusManager.clearFocus()
        hourValue = TextFieldValue(if (use24Hour) "%02d".format(hour) else (hour % 12).let { if (it == 0) 12 else it }.toString())
        minuteValue = TextFieldValue("%02d".format(minute))
        period = if (hour >= 12) "PM" else "AM"
        manualError = false
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Set time") },
        text = {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                    border = BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                ) {
                    Row(Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(value = hourValue, onValueChange = { value ->
                            val text = value.text.filter(Char::isDigit).take(2)
                            hourValue = value.copy(text = text, selection = TextRange(value.selection.end.coerceIn(0, text.length)))
                            manualError = false
                            updateClockFromFields()
                        }, Modifier.weight(1f).onFocusChanged { focus -> if (focus.isFocused) { clockMode = "HOUR"; hourValue = hourValue.copy(selection = TextRange(0, hourValue.text.length)) } }, textStyle = MaterialTheme.typography.headlineMedium.copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center), keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number), singleLine = true, isError = manualError)
                        Text(" : ", style = MaterialTheme.typography.headlineMedium)
                        OutlinedTextField(value = minuteValue, onValueChange = { value ->
                            val text = value.text.filter(Char::isDigit).take(2)
                            minuteValue = value.copy(text = text, selection = TextRange(value.selection.end.coerceIn(0, text.length)))
                            manualError = false
                            updateClockFromFields()
                        }, Modifier.weight(1f).onFocusChanged { focus -> if (focus.isFocused) { clockMode = "MINUTE"; minuteValue = minuteValue.copy(selection = TextRange(0, minuteValue.text.length)) } }, textStyle = MaterialTheme.typography.headlineMedium.copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center), keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number), singleLine = true, isError = manualError)
                        if (!use24Hour) {
                            Spacer(Modifier.width(10.dp))
                            Surface(shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline), color = MaterialTheme.colorScheme.surface) {
                                Column {
                                    listOf("AM", "PM").forEach { value ->
                                        TextButton(onClick = { period = value; manualError = false; updateClockFromFields() }, Modifier.height(34.dp), colors = ButtonDefaults.textButtonColors(containerColor = if (period == value) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface)) { Text(value) }
                                    }
                                }
                            }
                        }
                    }
                }
                if (manualError) Text("Enter a valid time", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = clockMode == "HOUR", onClick = { focusManager.clearFocus(); clockMode = "HOUR" }, label = { Text("Hour") })
                    FilterChip(selected = clockMode == "MINUTE", onClick = { focusManager.clearFocus(); clockMode = "MINUTE" }, label = { Text("Minute") })
                }
                Spacer(Modifier.height(8.dp))
                ClockDial(
                    timeState = timeState,
                    use24Hour = use24Hour,
                    mode = clockMode,
                    period = period,
                    onTimeSelected = ::updateFieldsFromClock,
                    onHourSelected = { clockMode = "MINUTE" }
                )
            }
        },
        confirmButton = { TextButton(onClick = { if (updateClockFromFields()) onConfirm(timeState.hour, timeState.minute) else manualError = true }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

internal fun setManualTimeAtMinutePrecision(time: ZonedDateTime, hour: Int, minute: Int): ZonedDateTime =
    time.withHour(hour).withMinute(minute).withSecond(0).withNano(0)

@Composable
fun EditorSection(
    title: String,
    fullWidth: Boolean = false,
    highlighted: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    val fontScale = AppPreferencesState.fontScale.floatValue
    val icon = when (title) {
        "Reminder Date & Time" -> Icons.Default.CalendarMonth
        "Due Date (Optional)" -> Icons.Default.Event
        "Reminder Type" -> Icons.Default.Notifications
        "Priority" -> Icons.Default.Flag
        "Repeat" -> Icons.Default.Repeat
        "Sound & Vibration" -> Icons.Default.VolumeUp
        "Custom interval", "Repeat every", "Monthly day", "Yearly date", "Repeat on", "Repeat end date (optional)" -> Icons.Default.Repeat
        else -> null
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 345.dp || fontScale > 1.1f
        val sectionContent: @Composable ColumnScope.() -> Unit = {
            when {
                title.isBlank() || fullWidth -> content()
                compact -> {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        icon?.let { EditorIconTile(it, highlighted) }
                        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(8.dp))
                    content()
                }
                else -> Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    icon?.let { EditorIconTile(it, highlighted) }
                    Text(
                        title,
                        Modifier.weight(0.85f),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Column(Modifier.weight(1.55f), content = content)
                }
            }
        }

        if (highlighted) {
            Surface(
                Modifier.fillMaxWidth().padding(vertical = 3.dp),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.24f)
            ) {
                Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), content = sectionContent)
            }
        } else {
            Column(
                Modifier.fillMaxWidth().padding(vertical = 5.dp),
                content = sectionContent
            )
        }
        if (title.isNotBlank()) {
            Spacer(Modifier.height(7.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
        }
    }
}

@Composable
private fun EditorIconTile(icon: ImageVector, highlighted: Boolean = false) {
    Surface(
        modifier = Modifier.size(34.dp),
        shape = RoundedCornerShape(12.dp),
        color = if (highlighted) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(19.dp), tint = MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun EditorFieldRow(
    label: String,
    icon: ImageVector,
    content: @Composable ColumnScope.() -> Unit
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        EditorIconTile(icon)
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            content()
        }
    }
}

@Composable
private fun ReminderDateTimeButton(
    text: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    enabled: Boolean = true
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 44.dp),
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(2.dp))
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
private fun ReminderDateTimePickerRow(
    dateText: String,
    timeText: String,
    compact: Boolean,
    timeEnabled: Boolean = true,
    onDateClick: () -> Unit,
    onTimeClick: () -> Unit
) {
    if (compact) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ReminderDateTimeButton(dateText, Icons.Default.CalendarMonth, Modifier.fillMaxWidth(), onDateClick)
            ReminderDateTimeButton(timeText, Icons.Default.AccessTime, Modifier.fillMaxWidth(), onTimeClick, timeEnabled)
        }
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ReminderDateTimeButton(dateText, Icons.Default.CalendarMonth, Modifier.weight(1f), onDateClick)
            ReminderDateTimeButton(timeText, Icons.Default.AccessTime, Modifier.weight(1f), onTimeClick, timeEnabled)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AddEditReminderDialog(reminder: ReminderEntity?, initialDate: LocalDate? = null, existingReminders: List<ReminderEntity> = emptyList(), onDismiss: () -> Unit, onSave: (ReminderEntity) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { context.getSharedPreferences("reminder_settings", Context.MODE_PRIVATE) }
    val zone = ZoneId.systemDefault()
    val initial = reminder?.scheduledAt?.let { Instant.ofEpochMilli(it).atZone(zone) }
        ?: defaultReminderDateTime(Instant.ofEpochMilli(System.currentTimeMillis()).atZone(zone), initialDate)
    var title by remember { mutableStateOf(reminder?.title ?: "") }
    var description by remember { mutableStateOf(reminder?.description ?: "") }
    var dateTime by remember { mutableStateOf(initial) }
    var dueDateTime by remember { mutableStateOf(reminder?.dueAt?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()) }) }
    var alarmType by remember { mutableStateOf(reminder?.alarmType ?: (prefs.getString("default_alarm_type", "LOUD_ALARM") ?: "LOUD_ALARM")) }
    var priority by remember { mutableStateOf(reminder?.priority ?: "DEFAULT") }
    var recurrence by remember { mutableStateOf(if (reminder?.recurrenceType?.startsWith("CUSTOM_") == true) "CUSTOM" else reminder?.recurrenceType ?: "NONE") }
    var customRepeatUnit by remember { mutableStateOf(reminder?.recurrenceType?.substringAfter("CUSTOM_", "DAYS") ?: "DAYS") }
    var interval by remember { mutableIntStateOf(reminder?.interval ?: 1) }
    var monthlyDay by remember { mutableIntStateOf(reminder?.monthlyDay ?: dateTime.dayOfMonth.coerceIn(1, 31)) }
    var monthlyDaySet by remember { mutableStateOf(reminder?.monthlyDaySet ?: false) }
    var yearlyMonth by remember { mutableIntStateOf(reminder?.yearlyMonth ?: dateTime.monthValue) }
    var yearlyDay by remember { mutableIntStateOf(reminder?.yearlyDay ?: dateTime.dayOfMonth.coerceIn(1, 31)) }
    var yearlyDateSet by remember { mutableStateOf(reminder?.yearlyDateSet ?: false) }
    var selectedWeekdays by remember { mutableStateOf(reminder?.weekdays?.split(",")?.filter(String::isNotBlank)?.toSet() ?: emptySet()) }
    var repeatUntil by remember { mutableStateOf(reminder?.repeatUntil) }
    var vibration by remember { mutableStateOf(reminder?.vibrationEnabled ?: prefs.getBoolean("vibration", true)) }
    var sound by remember { mutableStateOf(reminder?.soundEnabled ?: prefs.getBoolean("default_sound", true)) }
    var ringtoneUri by remember { mutableStateOf(reminder?.ringtoneUri ?: prefs.getString("default_ringtone_uri", null)) }
    var titleError by remember { mutableStateOf(false) }
    var duplicateError by remember { mutableStateOf(false) }
    var timeError by remember { mutableStateOf(false) }
    var dueError by remember { mutableStateOf(false) }
    var showDate by remember { mutableStateOf(false) }
    var showTime by remember { mutableStateOf(false) }
    var showDueDate by remember { mutableStateOf(false) }
    var showDueTime by remember { mutableStateOf(false) }
    var showRepeatEndDate by remember { mutableStateOf(false) }
    var showCustomRepeatUnits by remember { mutableStateOf(false) }
    var showRepeatOptions by remember { mutableStateOf(false) }
    var repeatEndError by remember { mutableStateOf(false) }
    var weekdayError by remember { mutableStateOf(false) }
    val use24Hour = AppPreferencesState.use24Hour.value
    val timePattern = if (use24Hour) "HH:mm" else "h:mm a"
    val datePattern = AppPreferencesState.datePattern.value
    val enlargedFont = AppPreferencesState.fontScale.floatValue > 1.15f

    LaunchedEffect(recurrence, customRepeatUnit, selectedWeekdays, dateTime) {
        val isWeekly = recurrence == "WEEKLY" || (recurrence == "CUSTOM" && customRepeatUnit == "WEEKS")
        if (isWeekly && selectedWeekdays.isNotEmpty()) {
            val days = selectedWeekdays.mapNotNull { value ->
                runCatching { DayOfWeek.valueOf(value.uppercase()) }.getOrNull()
            }.toSet()
            val alignedDate = RecurrenceEngine.nextSelectedWeekday(dateTime.toLocalDate(), days)
            if (alignedDate != dateTime.toLocalDate()) {
                dateTime = alignedDate.atTime(dateTime.toLocalTime()).atZone(zone)
            }
        }
    }

    val ringtonePicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            ringtoneUri = result.data?.pickedRingtoneUri()?.toString()
        }
    }
    val ringtoneName = remember(ringtoneUri) {
        ringtoneUri?.let { RingtoneManager.getRingtone(context, Uri.parse(it))?.getTitle(context) } ?: "System default alarm"
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        if (reminder == null) "Add Reminder" else "Edit Reminder",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        if (reminder == null) "Create a new reminder" else "Update your reminder",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.CalendarMonth, contentDescription = null, modifier = Modifier.size(42.dp), tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f))
                    Surface(
                        Modifier.align(Alignment.BottomEnd).size(24.dp),
                        shape = androidx.compose.foundation.shape.CircleShape,
                        color = MaterialTheme.colorScheme.primary
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Notifications, contentDescription = null, modifier = Modifier.size(15.dp), tint = MaterialTheme.colorScheme.onPrimary)
                        }
                    }
                }
            }
            Surface(
                Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
            ) {
            LazyColumn(Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            item { EditorSection("", fullWidth = true) {
                EditorFieldRow("Reminder Title *", Icons.Default.Edit) {
                    OutlinedTextField(title, { title = it.take(120); titleError = false; duplicateError = false }, Modifier.fillMaxWidth(), placeholder = { Text("Enter reminder title") }, isError = titleError || duplicateError, supportingText = if (titleError) { { Text("A title is required") } } else null, singleLine = true)
                    if (duplicateError) Text("An active reminder with this title and schedule already exists.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                }
                EditorFieldRow("Description", Icons.Default.Description) {
                    OutlinedTextField(description, { description = it.take(4000) }, Modifier.fillMaxWidth(), placeholder = { Text("Add description (optional)") }, minLines = 3)
                }
            } }
            item { EditorSection("Reminder Date & Time", highlighted = true) {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    ReminderDateTimePickerRow(
                        dateText = dateTime.format(DateTimeFormatter.ofPattern(datePattern)),
                        timeText = dateTime.format(DateTimeFormatter.ofPattern(timePattern)),
                        compact = maxWidth < 175.dp || enlargedFont,
                        onDateClick = { showDate = true },
                        onTimeClick = { showTime = true }
                    )
                }
                if (timeError) Text("Reminder time must be in the future", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
            } }
            item { EditorSection("Due Date (Optional)") {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    ReminderDateTimePickerRow(
                        dateText = dueDateTime?.format(DateTimeFormatter.ofPattern(datePattern)) ?: "Select due date",
                        timeText = dueDateTime?.format(DateTimeFormatter.ofPattern(timePattern)) ?: "Select due time",
                        compact = maxWidth < 175.dp || enlargedFont,
                        timeEnabled = dueDateTime != null,
                        onDateClick = { showDueDate = true },
                        onTimeClick = { if (dueDateTime != null) showDueTime = true }
                    )
                }
                if (dueError) Text("Due date and time cannot be earlier than the reminder schedule.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                if (dueDateTime != null) TextButton(onClick = { dueDateTime = null; dueError = false }) { Text("Clear due date") }
            } }
            item { EditorSection("Reminder Type") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("NOTIFICATION" to "Notification", "LOUD_ALARM" to "Alarm").forEach { (value, label) ->
                        val selected = alarmType == value
                        OutlinedButton(
                            onClick = { alarmType = value },
                            modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                                contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                            )
                        ) {
                            if (selected) {
                                Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                            }
                            Text(label, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            } }
            item { EditorSection("Priority") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("HIGH" to "High", "DEFAULT" to "Medium", "LOW" to "Low").forEach { (value, label) ->
                        val color = priorityColor(value)
                        val selected = priority == value
                        OutlinedButton(
                            onClick = { priority = value },
                            modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                            contentPadding = PaddingValues(horizontal = 3.dp, vertical = 4.dp),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (selected) color.copy(alpha = 0.16f) else Color.Transparent,
                                contentColor = if (selected) color else MaterialTheme.colorScheme.onSurface
                            )
                        ) {
                            if (selected) {
                                Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(15.dp), tint = color)
                                Spacer(Modifier.width(2.dp))
                            }
                            Text(label, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            } }
            item { EditorSection("Repeat") {
                Box {
                    OutlinedButton(
                        onClick = { showRepeatOptions = true },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) {
                        Text(
                            when (recurrence) {
                                "NONE" -> "None"
                                "DAILY" -> "Daily"
                                "WEEKLY" -> "Weekly"
                                "MONTHLY" -> "Monthly"
                                "YEARLY" -> "Yearly"
                                else -> "Custom"
                            },
                            Modifier.weight(1f)
                        )
                        Icon(Icons.Default.ArrowDropDown, contentDescription = "Choose repeat")
                    }
                    DropdownMenu(expanded = showRepeatOptions, onDismissRequest = { showRepeatOptions = false }) {
                        listOf("NONE" to "None", "DAILY" to "Daily", "WEEKLY" to "Weekly", "MONTHLY" to "Monthly", "YEARLY" to "Yearly", "CUSTOM" to "Custom").forEach { (value, label) ->
                            DropdownMenuItem(text = { Text(label) }, onClick = {
                                recurrence = value
                                if (value == "WEEKLY" && selectedWeekdays.isEmpty()) selectedWeekdays = setOf(dateTime.dayOfWeek.name)
                                showRepeatOptions = false
                            })
                        }
                    }
                }
            } }
            if (recurrence == "CUSTOM") item { EditorSection("Custom interval") {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val chooseUnit: @Composable () -> Unit = {
                        OutlinedButton(onClick = { showCustomRepeatUnits = true }) {
                            Text(customRepeatUnit.lowercase().replaceFirstChar { it.uppercase() })
                            Icon(Icons.Default.ArrowDropDown, null)
                        }
                        DropdownMenu(expanded = showCustomRepeatUnits, onDismissRequest = { showCustomRepeatUnits = false }) {
                            listOf("DAYS", "WEEKS", "MONTHS", "YEARS").forEach { unit ->
                                DropdownMenuItem(text = { Text(unit.lowercase().replaceFirstChar { it.uppercase() }) }, onClick = { customRepeatUnit = unit; showCustomRepeatUnits = false })
                            }
                        }
                    }
                    if (maxWidth < 260.dp) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(interval.toString(), { interval = it.filter(Char::isDigit).take(3).toIntOrNull()?.coerceIn(1, 365) ?: 1 }, Modifier.fillMaxWidth(), label = { Text("Every") }, singleLine = true, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number))
                            chooseUnit()
                        }
                    } else {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(interval.toString(), { interval = it.filter(Char::isDigit).take(3).toIntOrNull()?.coerceIn(1, 365) ?: 1 }, Modifier.weight(1f), label = { Text("Every") }, singleLine = true, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number))
                            chooseUnit()
                        }
                    }
                }
            } }
            if (recurrence == "DAILY") item { EditorSection("Repeat every") {
                OutlinedTextField(interval.toString(), { interval = it.filter(Char::isDigit).take(3).toIntOrNull()?.coerceIn(1, 365) ?: 1 }, Modifier.fillMaxWidth(), label = { Text("Days") }, singleLine = true, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number))
            } }
            if (recurrence == "MONTHLY" || (recurrence == "CUSTOM" && customRepeatUnit == "MONTHS")) item { EditorSection("Monthly day") {
                OutlinedTextField(monthlyDay.toString(), { monthlyDay = it.filter(Char::isDigit).take(2).toIntOrNull()?.coerceIn(1, 31) ?: 1 }, Modifier.fillMaxWidth(), label = { Text("Repeat on day") }, singleLine = true, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number))
            } }
            if (recurrence == "YEARLY" || (recurrence == "CUSTOM" && customRepeatUnit == "YEARS")) item { EditorSection("Yearly date") {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val fields: @Composable RowScope.() -> Unit = {
                        OutlinedTextField(yearlyMonth.toString(), { yearlyMonth = it.filter(Char::isDigit).take(2).toIntOrNull()?.coerceIn(1, 12) ?: 1 }, Modifier.weight(1f), label = { Text("Month") }, singleLine = true, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number))
                        OutlinedTextField(yearlyDay.toString(), { yearlyDay = it.filter(Char::isDigit).take(2).toIntOrNull()?.coerceIn(1, 31) ?: 1 }, Modifier.weight(1f), label = { Text("Day") }, singleLine = true, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number))
                    }
                    if (maxWidth < 260.dp) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(yearlyMonth.toString(), { yearlyMonth = it.filter(Char::isDigit).take(2).toIntOrNull()?.coerceIn(1, 12) ?: 1 }, Modifier.fillMaxWidth(), label = { Text("Month") }, singleLine = true, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number))
                            OutlinedTextField(yearlyDay.toString(), { yearlyDay = it.filter(Char::isDigit).take(2).toIntOrNull()?.coerceIn(1, 31) ?: 1 }, Modifier.fillMaxWidth(), label = { Text("Day") }, singleLine = true, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number))
                        }
                    } else {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), content = fields)
                    }
                }
            } }
            if (recurrence == "WEEKLY" || (recurrence == "CUSTOM" && customRepeatUnit == "WEEKS")) item { EditorSection("Repeat on") {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    DayOfWeek.values().toList().forEach { day ->
                        val label = day.name.take(3).lowercase().replaceFirstChar { it.uppercase() }
                        FilterChip(selected = day.name in selectedWeekdays, onClick = { selectedWeekdays = if (day.name in selectedWeekdays) selectedWeekdays - day.name else selectedWeekdays + day.name; weekdayError = false }, label = { Text(label) }, modifier = Modifier.height(48.dp))
                    }
                }
                if (selectedWeekdays.isEmpty() || weekdayError) Text("Select at least one weekday.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
            } }
            if (recurrence != "NONE") item { EditorSection("Repeat end date (optional)") {
                OutlinedButton(onClick = { showRepeatEndDate = true }, Modifier.fillMaxWidth()) {
                    Text(repeatUntil?.let { Instant.ofEpochMilli(it).atZone(zone).format(DateTimeFormatter.ofPattern(datePattern)) } ?: "No end date")
                }
                if (repeatEndError) Text("Repeat end date must be on or after the first reminder.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                if (repeatUntil != null) TextButton(onClick = { repeatUntil = null }) { Text("Clear end date") }
            } }
            if (alarmType == "LOUD_ALARM") item { EditorSection("Sound & Vibration") {
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    FilterChip(selected = sound, onClick = { sound = !sound }, modifier = Modifier.heightIn(min = 48.dp), leadingIcon = { Icon(Icons.Default.MusicNote, null) }, label = { Text("Sound") })
                    FilterChip(selected = vibration, onClick = { vibration = !vibration }, modifier = Modifier.heightIn(min = 48.dp), leadingIcon = { Icon(Icons.Default.Vibration, null) }, label = { Text("Vibration") })
                }
                if (sound) {
                    Spacer(Modifier.height(10.dp))
                    Surface(onClick = {
                        val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
                            putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
                            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
                            ringtoneUri?.let { putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, Uri.parse(it)) }
                        }
                        ringtonePicker.launch(intent)
                    }, modifier = Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.MusicNote, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                                Text("Ringtone", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(ringtoneName, style = MaterialTheme.typography.bodyMedium)
                            }
                            Spacer(Modifier.width(6.dp))
                            Icon(Icons.Default.ArrowDropDown, null)
                        }
                    }
                }
            } }
            }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).navigationBarsPadding(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    colors = ButtonDefaults.outlinedButtonColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                ) { Text("Cancel") }
                Button(onClick = {
        if (title.isBlank()) { titleError = true } else {
            val millis = dateTime.toInstant().toEpochMilli()
            if (!isFutureSchedule(millis)) {
                timeError = true
                return@Button
            }
            val dueMillis = dueDateTime?.toInstant()?.toEpochMilli()
            if (dueMillis != null && dueMillis < millis) {
                dueError = true
                return@Button
            }
            if ((recurrence == "WEEKLY" || (recurrence == "CUSTOM" && customRepeatUnit == "WEEKS")) && selectedWeekdays.isEmpty()) {
                weekdayError = true
                return@Button
            }
            val repeatEndDate = repeatUntil?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
            if (repeatEndDate != null && repeatEndDate.isBefore(dateTime.toLocalDate())) {
                repeatEndError = true
                return@Button
            }
            val duplicateExists = existingReminders.any { existing ->
                existing.id != reminder?.id && existing.active && !existing.completed &&
                    existing.title.equals(title.trim(), ignoreCase = true) &&
                    Math.floorDiv(existing.scheduledAt, 60_000L) == Math.floorDiv(millis, 60_000L)
            }
            if (duplicateExists) {
                duplicateError = true
                return@Button
            }
            val id = reminder?.id ?: (System.currentTimeMillis() * 1000 + (0..999).random())
            val nowMillis = System.currentTimeMillis()
            val storedRecurrence = if (recurrence == "CUSTOM") "CUSTOM_$customRepeatUnit" else recurrence
            val storedWeekdays = DayOfWeek.values().filter { it.name in selectedWeekdays }.joinToString(",") { it.name }
            val storedMonthlyDaySet = recurrence == "MONTHLY" || (recurrence == "CUSTOM" && customRepeatUnit == "MONTHS")
            val storedYearlyDateSet = recurrence == "YEARLY" || (recurrence == "CUSTOM" && customRepeatUnit == "YEARS")
            val skippedDates = reminder?.takeIf {
                it.scheduledAt == millis &&
                    it.timezone == ZoneId.systemDefault().id &&
                    it.recurrenceType == storedRecurrence &&
                    it.interval == interval &&
                    it.weekdays == storedWeekdays &&
                    it.monthlyDay == monthlyDay.coerceIn(1, 31) &&
                    it.monthlyDaySet == storedMonthlyDaySet &&
                    it.yearlyMonth == yearlyMonth.coerceIn(1, 12) &&
                    it.yearlyDay == yearlyDay.coerceIn(1, 31) &&
                    it.yearlyDateSet == storedYearlyDateSet &&
                    it.repeatUntil == repeatUntil
            }?.skippedOccurrenceDates.orEmpty()
            onSave(ReminderEntity(id = id, title = title.trim(), description = description.trim(), scheduledAt = millis, timezone = ZoneId.systemDefault().id, dueAt = dueMillis, alarmType = alarmType, notificationEnabled = alarmType != "NONE" && prefs.getBoolean("notifications_enabled", true), soundEnabled = sound, vibrationEnabled = vibration, ringtoneUri = ringtoneUri, priority = priority, recurrenceType = storedRecurrence, interval = interval, weekdays = storedWeekdays, skippedOccurrenceDates = skippedDates, monthlyDay = monthlyDay.coerceIn(1, 31), monthlyDaySet = storedMonthlyDaySet, yearlyMonth = yearlyMonth.coerceIn(1, 12), yearlyDay = yearlyDay.coerceIn(1, 31), yearlyDateSet = storedYearlyDateSet, repeatUntil = repeatUntil, snoozeMinutes = reminder?.snoozeMinutes ?: prefs.getInt("snooze", 10), snoozedUntil = reminder?.snoozedUntil, snoozeCount = reminder?.snoozeCount ?: 0, createdAt = reminder?.createdAt ?: nowMillis, updatedAt = nowMillis, occurrenceCount = reminder?.occurrenceCount ?: 0, active = reminder?.active ?: true, completed = reminder?.completed ?: false, completedAt = reminder?.completedAt, completedOccurrenceCount = reminder?.completedOccurrenceCount ?: 0, dismissed = reminder?.dismissed ?: false))
        }
                }, Modifier.weight(1f).heightIn(min = 48.dp)) { Icon(Icons.Default.Check, null); Spacer(Modifier.width(8.dp)); Text("Save Reminder") }
            }
        }
    }

    if (showDate) {
        val dateState = rememberDatePickerState(initialSelectedDateMillis = dateTime.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(onDismissRequest = { showDate = false }, confirmButton = { TextButton(onClick = { dateState.selectedDateMillis?.let { millis -> val date = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate(); dateTime = date.atTime(dateTime.toLocalTime()).atZone(ZoneId.systemDefault()); timeError = false }; showDate = false }) { Text("OK") } }) { DatePicker(state = dateState) }
    }
    if (showTime) {
        ManualTimeDialog(initial = dateTime, use24Hour = use24Hour, onDismiss = { showTime = false }, onConfirm = { hour, minute -> dateTime = setManualTimeAtMinutePrecision(dateTime, hour, minute); timeError = false; showTime = false })
    }
    if (showDueDate) {
        val dateState = rememberDatePickerState(initialSelectedDateMillis = (dueDateTime ?: dateTime).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(onDismissRequest = { showDueDate = false }, confirmButton = { TextButton(onClick = { dateState.selectedDateMillis?.let { millis -> val date = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate(); val base = dueDateTime ?: dateTime; dueDateTime = date.atTime(base.toLocalTime()).atZone(ZoneId.systemDefault()) }; showDueDate = false }) { Text("OK") } }) { DatePicker(state = dateState) }
    }
    if (showDueTime) {
        val initialDueTime = dueDateTime ?: dateTime.withHour(18).withMinute(0)
        ManualTimeDialog(initial = initialDueTime, use24Hour = use24Hour, onDismiss = { showDueTime = false }, onConfirm = { hour, minute -> dueDateTime = setManualTimeAtMinutePrecision(initialDueTime, hour, minute); showDueTime = false })
    }
    if (showRepeatEndDate) {
        val initialEndDate = repeatUntil?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() } ?: dateTime.toLocalDate().plusMonths(1)
        val repeatEndState = rememberDatePickerState(initialSelectedDateMillis = initialEndDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(onDismissRequest = { showRepeatEndDate = false }, confirmButton = { TextButton(onClick = { repeatEndState.selectedDateMillis?.let { millis ->
            val selectedDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
            repeatUntil = selectedDate.plusDays(1).atStartOfDay(zone).minusNanos(1).toInstant().toEpochMilli()
        }; showRepeatEndDate = false }) { Text("OK") } }) { DatePicker(state = repeatEndState) }
    }
}
