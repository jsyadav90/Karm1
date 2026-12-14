package com.offline.reminder

import android.os.Bundle
import android.os.Build
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.offline.reminder.data.ReminderDatabase
import com.offline.reminder.data.ReminderEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import kotlin.math.roundToInt
import java.time.format.DateTimeFormatter

class AlarmActivity : ComponentActivity() {
    private var reminderId = -1L
    private var alarmTitle = "Reminder"
    private var alarmDescription = ""
    private var alarmSoundEnabled = true
    private var alarmVibrationEnabled = true
    private var alarmRingtoneUri: String? = null
    private var alarmSoundSilenced = false

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
            keyCode == KeyEvent.KEYCODE_VOLUME_MUTE
        ) {
            if (reminderId >= 0L) {
                alarmSoundSilenced = true
                AlarmPlaybackService.silence(this, reminderId)
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        reminderId = intent.getLongExtra("reminder_id", -1)
        val id = reminderId
        alarmTitle = intent.getStringExtra("title") ?: "Reminder"
        alarmDescription = intent.getStringExtra("description") ?: ""
        alarmSoundEnabled = intent.getBooleanExtra("sound_enabled", true)
        alarmVibrationEnabled = intent.getBooleanExtra("vibration_enabled", true)
        alarmRingtoneUri = intent.getStringExtra("ringtone_uri")
        val dueAt = intent.getLongExtra("due_at", -1L).takeIf { it > 0L }
        val priority = intent.getStringExtra("priority") ?: "DEFAULT"
        val defaultSnoozeMinutes = intent.getIntExtra("snooze_minutes", 10).coerceIn(1, 525600)
        val snoozeCount = intent.getIntExtra("snooze_count", 0)
        val snoozeLimit = getSharedPreferences("reminder_settings", MODE_PRIVATE)
            .getInt("snooze_limit", intent.getIntExtra("snooze_limit", 5))
            .let { if (it < 1) 5 else it }
        val showSnoozeInitially = intent.getBooleanExtra("show_snooze", false)
        val alarmType = intent.getStringExtra("alarm_type") ?: "NOTIFICATION"
        val preferences = getSharedPreferences("reminder_settings", MODE_PRIVATE)
        AppPreferencesState.darkMode.value = preferences.getBoolean("dark", false)
        AppPreferencesState.use24Hour.value = preferences.getBoolean("24h", false)
        AppPreferencesState.fontScale.floatValue = preferences.getFloat("font_scale", 1f)
        AppPreferencesState.datePattern.value = preferences.getString("date_pattern", "MMM d, yyyy") ?: "MMM d, yyyy"
        AppPreferencesState.startOfWeek.intValue = preferences.getInt("start_of_week", java.time.DayOfWeek.SUNDAY.value)
        val use24Hour = AppPreferencesState.use24Hour.value
        if (showSnoozeInitially) AlarmPlaybackService.stop(this)
        setContent {
            OfflineReminderTheme {
                var reminder by remember { mutableStateOf<ReminderEntity?>(null) }
                LaunchedEffect(id) {
                    reminder = withContext(Dispatchers.IO) {
                        ReminderDatabase.get(this@AlarmActivity).reminderDao().getById(id)
                    }
                }
                Surface(Modifier.fillMaxSize()) {
                    AlarmScreen(
                        alarmTitle,
                        alarmDescription,
                        priority,
                        alarmType,
                        dueAt,
                        reminder,
                        snoozeCount,
                        snoozeLimit,
                        defaultSnoozeMinutes,
                        use24Hour,
                        showSnoozeInitially,
                        onSnoozeOptions = { AlarmPlaybackService.stop(this) },
                        onResumeAlarm = {
                            if ((reminder?.alarmType ?: alarmType) == "LOUD_ALARM") resumeAlarm()
                        },
                        onStop = {
                            CoroutineScope(SupervisorJob()).launch(Dispatchers.IO) {
                                val dao = ReminderDatabase.get(this@AlarmActivity).reminderDao()
                                val currentReminder = dao.getById(id)
                                val now = System.currentTimeMillis()
                                if (currentReminder?.recurrenceType == "NONE") {
                                    dao.setCompleted(id, true, now, now)
                                    ReminderScheduler.cancel(this@AlarmActivity, id)
                                } else if (currentReminder != null) {
                                    val updated = ReminderRepository(dao).completeOccurrence(currentReminder)
                                    ReminderScheduler.cancel(this@AlarmActivity, id)
                                    if (!updated.completed) ReminderScheduler.schedule(this@AlarmActivity, updated)
                                }
                            }
                            AlarmPlaybackService.stop(this)
                            finish()
                        },
                        onSnoozeUntil = { until ->
                            sendBroadcast(android.content.Intent(this, SnoozeReceiver::class.java).apply {
                                putExtra("reminder_id", id)
                                putExtra("snooze_until", until)
                            })
                            AlarmPlaybackService.stop(this)
                            finish()
                        }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        recreate()
    }

    private fun resumeAlarm() {
        if (reminderId < 0) return
        val intent = android.content.Intent(this, AlarmPlaybackService::class.java).apply {
            putExtra("reminder_id", reminderId)
            putExtra("title", alarmTitle)
            putExtra("description", alarmDescription)
            putExtra("sound_enabled", alarmSoundEnabled && !alarmSoundSilenced)
            putExtra("vibration_enabled", alarmVibrationEnabled)
            putExtra("ringtone_uri", alarmRingtoneUri)
            putExtra("due_at", intent.getLongExtra("due_at", -1L))
            putExtra("priority", intent.getStringExtra("priority") ?: "DEFAULT")
            putExtra("alarm_type", intent.getStringExtra("alarm_type") ?: "LOUD_ALARM")
            putExtra("scheduled_at", intent.getLongExtra("scheduled_at", -1L))
            putExtra("recurrence_type", intent.getStringExtra("recurrence_type") ?: "NONE")
            putExtra("weekdays", intent.getStringExtra("weekdays") ?: "")
            putExtra("repeat_until", intent.getLongExtra("repeat_until", -1L))
            putExtra("snooze_count", intent.getIntExtra("snooze_count", 0))
            putExtra("snooze_limit", getSharedPreferences("reminder_settings", MODE_PRIVATE).getInt("snooze_limit", 5))
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AlarmScreen(title: String, description: String, priority: String, alarmType: String, dueAt: Long?, reminder: ReminderEntity?, snoozeCount: Int, snoozeLimit: Int, defaultSnoozeMinutes: Int, use24Hour: Boolean, showSnoozeInitially: Boolean, onSnoozeOptions: () -> Unit, onResumeAlarm: () -> Unit, onStop: () -> Unit, onSnoozeUntil: (Long) -> Unit) {
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    var showSnooze by remember(showSnoozeInitially) { mutableStateOf(showSnoozeInitially) }
    val dragOffset = remember { Animatable(0f) }
    val arrowOffset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val shownDueAt = if (reminder != null) reminder.dueAt else dueAt
    val effectiveSnoozeCount = reminder?.snoozeCount ?: snoozeCount
    val canSnooze = effectiveSnoozeCount < snoozeLimit
    val shownTitle = reminder?.title ?: title
    val shownDescription = reminder?.description ?: description
    val shownPriority = reminder?.priority ?: priority
    val priorityName = when (shownPriority.uppercase()) {
        "HIGH" -> "High"
        "LOW" -> "Low"
        else -> "Medium"
    }

    LaunchedEffect(Unit) { while (true) { now = LocalDateTime.now(); delay(1000) } }
    LaunchedEffect(Unit) {
        while (true) {
            arrowOffset.animateTo(-8f, tween(450))
            arrowOffset.animateTo(0f, tween(450))
            delay(180)
        }
    }

    Box(Modifier.fillMaxSize()) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {}
        Column(
            Modifier.fillMaxSize().navigationBarsPadding().padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(Modifier.height(28.dp))
                Surface(
                    Modifier.size(112.dp),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Default.Notifications,
                            contentDescription = "Reminder alarm",
                            modifier = Modifier.size(58.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Spacer(Modifier.height(24.dp))
                Text(
                    shownTitle,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
                val occurrenceAt = reminder?.snoozedUntil ?: reminder?.scheduledAt
                Text(
                    occurrenceAt?.let(::formatReminderDateTime)
                        ?: now.format(DateTimeFormatter.ofPattern("EEE, MMM d · ${if (use24Hour) "HH:mm" else "h:mm a"}")),
                    Modifier.padding(top = 8.dp),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
                if (shownDescription.isNotBlank()) {
                    Text(
                        shownDescription,
                        Modifier.fillMaxWidth().padding(top = 18.dp),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                }
                Surface(
                    Modifier.padding(top = 18.dp),
                    color = priorityColor(shownPriority).copy(alpha = 0.13f),
                    shape = RoundedCornerShape(50)
                ) {
                    Row(
                        Modifier.padding(horizontal = 18.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Default.Flag, contentDescription = null, modifier = Modifier.size(16.dp), tint = priorityColor(shownPriority))
                        Text(priorityName, color = priorityColor(shownPriority), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    }
                }
                if (effectiveSnoozeCount > 0) {
                    Text(
                        "Snoozed $effectiveSnoozeCount of $snoozeLimit times",
                        Modifier.padding(top = 10.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                shownDueAt?.let { due ->
                    Text(
                        "Due: ${formatReminderDateTime(due)}",
                        Modifier.padding(top = 10.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Spacer(Modifier.height(28.dp))
                Button(
                    onClick = { if (canSnooze) { onSnoozeOptions(); showSnooze = true } },
                    Modifier.fillMaxWidth().height(68.dp),
                    enabled = canSnooze,
                    shape = RoundedCornerShape(40.dp)
                ) {
                    Icon(Icons.Default.Notifications, contentDescription = null)
                    Spacer(Modifier.width(12.dp))
                    Text("Snooze", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                }
                if (!canSnooze) {
                    Text(
                        "Snooze limit reached",
                        Modifier.padding(top = 8.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(20.dp))
            }
            Surface(
                Modifier.fillMaxWidth().height(116.dp)
                    .offset { IntOffset(0, dragOffset.value.roundToInt()) }
                    .pointerInput(Unit) {
                        detectVerticalDragGestures(
                            onDragEnd = {
                                scope.launch {
                                    if (dragOffset.value < -95f) {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onStop()
                                    }
                                    dragOffset.animateTo(0f, spring())
                                }
                            },
                            onVerticalDrag = { _, delta ->
                                scope.launch { dragOffset.snapTo((dragOffset.value + delta).coerceIn(-180f, 80f)) }
                            }
                        )
                    },
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface
            ) {
                Column(
                    Modifier.fillMaxSize().padding(bottom = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        Icons.Default.KeyboardArrowUp,
                        contentDescription = null,
                        modifier = Modifier.size(34.dp).offset(y = arrowOffset.value.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Icon(
                        Icons.Default.KeyboardArrowUp,
                        contentDescription = null,
                        modifier = Modifier.size(34.dp).offset(y = (arrowOffset.value - 8f).dp),
                        tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
                    )
                    Text(
                        if (dragOffset.value < -95f) "Release to stop" else "Swipe up to stop",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    if (showSnooze) {
        ModalBottomSheet(onDismissRequest = { showSnooze = false; onResumeAlarm() }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            SnoozeSheet(dueAt = shownDueAt, defaultSnoozeMinutes = defaultSnoozeMinutes, use24Hour = use24Hour, onSnoozeUntil = { until -> showSnooze = false; onSnoozeUntil(until) }, onCancel = { showSnooze = false; onResumeAlarm() })
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SnoozeSheet(dueAt: Long?, defaultSnoozeMinutes: Int, use24Hour: Boolean, onSnoozeUntil: (Long) -> Unit, onCancel: () -> Unit) {
    var currentTime by remember { mutableStateOf(System.currentTimeMillis()) }
    var relativeBase by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var selectedMinutes by remember { mutableIntStateOf(defaultSnoozeMinutes.coerceIn(1, 525600)) }
    var customValue by remember { mutableStateOf("15") }
    var customUnit by remember { mutableStateOf("Minutes") }
    var selectionError by remember { mutableStateOf(false) }
    var showDueWarning by remember { mutableStateOf(false) }
    var showCustomUnits by remember { mutableStateOf(false) }
    val selectedNextAlarm = relativeBase + selectedMinutes * 60_000L
    val snoozeAt = remember(selectedNextAlarm) { LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(selectedNextAlarm), java.time.ZoneId.systemDefault()) }
    LaunchedEffect(Unit) { while (true) { currentTime = System.currentTimeMillis(); delay(1000) } }

    fun confirmSnooze() {
        if (selectedNextAlarm <= System.currentTimeMillis()) {
            selectionError = true
        } else if (dueAt != null && selectedNextAlarm > dueAt) {
            showDueWarning = true
        } else {
            onSnoozeUntil(selectedNextAlarm)
        }
    }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Snooze reminder", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        Text("Choose when it should ring again.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        val options = listOf(5 to "5 minutes", 10 to "10 minutes", 15 to "15 minutes", 30 to "30 minutes", 60 to "1 hour")
        Surface(color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.62f), shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Quick snooze", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                options.chunked(2).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { (minutes, label) ->
                            val selected = selectedMinutes == minutes
                            OutlinedButton(onClick = { selectedMinutes = minutes; relativeBase = System.currentTimeMillis(); selectionError = false }, Modifier.weight(1f).heightIn(min = 48.dp), colors = ButtonDefaults.outlinedButtonColors(containerColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface, contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface), border = BorderStroke(1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)) { Text(label) }
                        }
                    }
                }
            }
        }
        Surface(color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.62f), shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                Text("Custom snooze", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(customValue, { value ->
                        customValue = value.filter(Char::isDigit).take(4)
                        val factor = when (customUnit) { "Hours" -> 60; "Days" -> 1440; "Weeks" -> 10080; else -> 1 }
                        val custom = customValue.toIntOrNull()?.takeIf { it in 1..525600 / factor }?.times(factor)
                        if (custom != null) { selectedMinutes = custom; relativeBase = System.currentTimeMillis() }
                        selectionError = false
                    }, Modifier.weight(1f), placeholder = { Text("Value") }, singleLine = true, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number))
                    Box {
                        OutlinedButton(onClick = { showCustomUnits = true }) { Text(customUnit); Icon(Icons.Default.ArrowDropDown, null) }
                        DropdownMenu(expanded = showCustomUnits, onDismissRequest = { showCustomUnits = false }) {
                            listOf("Minutes", "Hours", "Days", "Weeks").forEach { unit -> DropdownMenuItem(text = { Text(unit) }, onClick = {
                                customUnit = unit
                                val factor = when (unit) { "Hours" -> 60; "Days" -> 1440; "Weeks" -> 10080; else -> 1 }
                                customValue.toIntOrNull()?.takeIf { it in 1..525600 / factor }?.times(factor)?.let { selectedMinutes = it; relativeBase = System.currentTimeMillis() }
                                showCustomUnits = false
                            }) }
                        }
                    }
                }
                val value = customValue.toIntOrNull()
                val factor = when (customUnit) { "Hours" -> 60; "Days" -> 1440; "Weeks" -> 10080; else -> 1 }
                val customMinutes = value?.takeIf { it in 1..525600 / factor }?.times(factor)
                TextButton(onClick = { customMinutes?.let { selectedMinutes = it; relativeBase = System.currentTimeMillis(); selectionError = false } }, enabled = customMinutes != null) { Text("Use custom time") }
            }
        }
        if (selectionError) Text("Choose a valid snooze duration.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
        Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(16.dp)) {
            Text("Next alarm: ${snoozeAt.format(DateTimeFormatter.ofPattern(if (use24Hour) "EEE, MMM d · HH:mm" else "EEE, MMM d · h:mm a"))}", Modifier.fillMaxWidth().padding(12.dp), color = MaterialTheme.colorScheme.onPrimaryContainer, style = MaterialTheme.typography.bodyMedium)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TextButton(onClick = onCancel, Modifier.weight(1f)) { Text("Cancel") }
            Button(onClick = ::confirmSnooze, Modifier.weight(1f)) { Text("Snooze") }
        }
        Spacer(Modifier.height(12.dp))
    }

    if (showDueWarning) {
        AlertDialog(onDismissRequest = { showDueWarning = false }, title = { Text("Snooze past due date?") }, text = { Text("The selected alarm time is later than this reminder's due date.") }, confirmButton = { TextButton(onClick = { showDueWarning = false; onSnoozeUntil(selectedNextAlarm) }) { Text("Snooze anyway") } }, dismissButton = { TextButton(onClick = { showDueWarning = false }) { Text("Change time") } })
    }
}
