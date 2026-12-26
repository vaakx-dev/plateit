package plateit

import android.Manifest
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.google.gson.JsonParseException
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.TextStyle
import java.util.Locale

private val everyDay = (1..7).toList()
private val measurements = tracking.keys - "routine"

data class ReminderRule(
    val id: String, val title: String, val targetKind: String, val targetKey: String,
    val hour: Int, val minute: Int, val weekdays: List<Int>,
    val enabled: Boolean = true, val skipIfLogged: Boolean = true
) {
    val time: LocalTime get() = LocalTime.of(hour, minute)
    fun available(diary: Diary) = when (targetKind) {
        "meal" -> targetKey in diary.meals
        "measurement" -> targetKey in measurements
        else -> false
    }
}

fun encodeReminders(rules: List<ReminderRule>): String = json.toJson(rules)

fun parseReminders(diary: Diary): List<ReminderRule> {
    val stored = diary.prefs["reminders"] ?: return emptyList()
    return try {
        json.fromJson(stored, Array<ReminderRule?>::class.java).orEmpty().filterNotNull().filter {
            !it.id.isNullOrBlank() && !it.title.isNullOrBlank() && !it.targetKey.isNullOrBlank() &&
                it.targetKind in listOf("meal", "measurement") && it.hour in 0..23 && it.minute in 0..59 &&
                !it.weekdays.isNullOrEmpty() && everyDay.containsAll(it.weekdays)
        }.distinctBy { it.id }
    } catch (_: JsonParseException) { emptyList() }
}

fun inQuietHours(time: LocalTime, quietStart: LocalTime, quietEnd: LocalTime): Boolean = when {
    quietStart < quietEnd -> time >= quietStart && time < quietEnd
    quietStart > quietEnd -> time >= quietStart || time < quietEnd
    else -> false
}

fun nextTriggerAt(rule: ReminderRule, now: Long, zone: ZoneId, quietStart: LocalTime, quietEnd: LocalTime): Long? {
    if (!rule.enabled || rule.weekdays.isEmpty()) return null
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    for (offset in -1L..7L) {
        val date = today.plusDays(offset)
        if (date.dayOfWeek.value !in rule.weekdays) continue
        val scheduled = date.atTime(rule.time).atZone(zone)
        val local = scheduled.toLocalTime()
        val trigger = if (inQuietHours(local, quietStart, quietEnd)) {
            val endDate = if (local >= quietEnd) date.plusDays(1) else date
            ZonedDateTime.ofLocal(endDate.atTime(quietEnd), zone, scheduled.offset)
        } else scheduled
        val millis = trigger.toInstant().toEpochMilli()
        if (millis > now) return millis
    }
    return null
}

fun isTargetLoggedToday(rule: ReminderRule, diary: Diary, today: String): Boolean = when (rule.targetKind) {
    "meal" -> diary.entries.any { !it.planned && it.date == today && it.meal == rule.targetKey }
    "measurement" -> diary.readings.any { it.date == today && it.kind == rule.targetKey }
    else -> false
}

private fun Diary.clock(key: String, default: Int): LocalTime = try {
    prefs[key]?.let { LocalTime.parse(it) } ?: LocalTime.of(default, 0)
} catch (_: DateTimeParseException) { LocalTime.of(default, 0) }

internal class QuietHours(diary: Diary) {
    val enabled = diary.pref("quietEnabled") != "false"
    val start = diary.clock("quietStart", 22)
    val end = diary.clock("quietEnd", 7)
    fun contains(time: LocalTime) = enabled && inQuietHours(time, start, end)
    fun next(rule: ReminderRule, now: Long, zone: ZoneId) = nextTriggerAt(rule, now, zone, start, if (enabled) end else start)

    fun canDeliver(rule: ReminderRule, diary: Diary, now: Long, due: Long, zone: ZoneId, snoozed: Boolean): Boolean {
        if (!rule.enabled || !rule.available(diary) || now - due !in 0 until Duration.ofHours(1).toMillis()) return false
        if (!snoozed && due != next(rule, due - 1, zone)) return false
        val local = Instant.ofEpochMilli(now).atZone(zone)
        if (contains(local.toLocalTime())) return false
        if (local.toLocalDate() != Instant.ofEpochMilli(due).atZone(zone).toLocalDate()) return false
        return !rule.skipIfLogged || !isTargetLoggedToday(rule, diary, local.toLocalDate().toString())
    }
}

@Composable private fun TimeRow(label: String, time: LocalTime, format: DateTimeFormatter, change: (LocalTime) -> Unit) {
    val context = LocalContext.current
    Item(label, value = time.format(format)) {
        TimePickerDialog(context, { _, hour, minute -> change(LocalTime.of(hour, minute)) },
            time.hour, time.minute, DateFormat.is24HourFormat(context)).show()
    }
}

private fun dayLabel(day: Int) = DayOfWeek.of(day).getDisplayName(TextStyle.SHORT, Locale.getDefault())

private fun targetLabel(kind: String, key: String) = when {
    kind == "meal" -> key
    key == "other" -> "Other measurement"
    else -> key.replaceFirstChar { it.uppercase() }
}

@Composable private fun ReminderEditor(
    data: Diary, original: ReminderRule?, days: List<Int>, format: DateTimeFormatter,
    dismiss: () -> Unit, save: (ReminderRule) -> Unit
) {
    var kind by rememberSaveable { mutableStateOf(original?.targetKind ?: "meal") }
    var target by rememberSaveable { mutableStateOf(original?.targetKey ?: data.meals.first()) }
    var time by rememberSaveable { mutableStateOf(original?.time ?: LocalTime.of(8, 0)) }
    var weekdays by rememberSaveable { mutableStateOf(original?.weekdays ?: everyDay) }
    var skip by rememberSaveable { mutableStateOf(original?.skipIfLogged ?: true) }
    val targets = if (kind == "meal") data.meals else measurements.toList()
    val labels = targets.associateBy { targetLabel(kind, it) }
    Dialog(dismiss) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Group {
                Heading(if (original == null) "Add reminder" else "Edit reminder")
                Choices(listOf("Meal", "Measurement"), kind.replaceFirstChar { it.uppercase() }) {
                    kind = it.lowercase()
                    target = if (kind == "meal") data.meals.first() else "weight"
                }
                Choices(labels.keys.toList(), targetLabel(kind, target)) { target = labels.getValue(it) }
                if (target !in targets) Hint("Choose an active target.")
                TimeRow("Time", time, format) { time = it }
                val quiet = QuietHours(data)
                if (quiet.contains(time)) Hint("During quiet hours. Delivery moves to ${quiet.end.format(format)}.")
                Text("Repeat on")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    days.forEach { day ->
                        val selected = day in weekdays
                        FilterChip(selected, { weekdays = if (selected) weekdays - day else weekdays + day },
                            { Text(dayLabel(day)) }, shape = shape)
                    }
                }
                if (weekdays.isEmpty()) Hint("Choose at least one day.")
                Toggle("Skip if already logged today", skip) { skip = it }
                Action("Save reminder", target in targets && weekdays.isNotEmpty()) {
                    save(ReminderRule(original?.id ?: id(), targetLabel(kind, target), kind, target,
                        time.hour, time.minute, weekdays.sorted(), original?.enabled ?: true, skip))
                }
                TextButton(dismiss) { Text("Cancel") }
            }
        }
    }
}

@Composable fun RemindersScreen(app: App) {
    val context = LocalContext.current
    val data = app.data
    val rules = remember(data.prefs["reminders"]) { parseReminders(data) }
    val quiet = QuietHours(data)
    LaunchedEffect(rules, data.meals, quiet.enabled, quiet.start, quiet.end) {
        syncReminders(context, data)
    }
    val format = DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a")
    val days = if (data.pref("week") == "Sunday") listOf(7) + (1..6) else everyDay
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var previewId by rememberSaveable { mutableStateOf<String?>(null) }
    var blocked by remember { mutableStateOf(rules.any { it.enabled } && !remindersAllowed(context)) }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        blocked = !remindersAllowed(context)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        blocked = !granted || !remindersAllowed(context)
        if (!blocked) rules.find { it.id == previewId }?.let { postReminder(context, it) }
        previewId = null
    }
    fun enableNotifications(preview: ReminderRule? = null) {
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            previewId = preview?.id
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        blocked = !remindersAllowed(context)
        if (!blocked && preview != null) postReminder(context, preview)
    }
    fun save(changes: Map<String, String>, message: String = "", done: () -> Unit = {}) {
        app.save(data.copy(prefs = data.prefs + changes), message, done = done)
    }
    fun update(rule: ReminderRule) {
        val old = rules.find { it.id == rule.id }
        val next = if (old == null) rules + rule else rules.map { if (it.id == rule.id) rule else it }
        save(mapOf("reminders" to encodeReminders(next))) {
            editing = null
            if (rule.enabled && old?.enabled != true) enableNotifications()
        }
    }
    Page {
        if (blocked) Group {
            Text("Notifications are off. Allow reminders in Android settings.")
            TextButton({
                settings.launch(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
            }) { Text("Notification settings") }
        }
        Action("Add reminder", !app.busy) { editing = "" }
        rules.forEach { rule ->
            val available = rule.available(data)
            val repeat = if (rule.weekdays.containsAll(everyDay)) "Every day" else days.filter { it in rule.weekdays }.joinToString(", ", transform = ::dayLabel)
            Group {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Heading("${rule.title} · ${rule.time.format(format)}")
                        Hint(repeat)
                        if (!available) Hint("Unavailable. Edit to choose another target.")
                        else if (quiet.contains(rule.time)) Hint("After quiet hours at ${quiet.end.format(format)}")
                    }
                    Switch(rule.enabled && available, { update(rule.copy(enabled = it)) },
                        Modifier.semantics { contentDescription = "${rule.title} reminder" }, enabled = available && !app.busy)
                }
                FlowRow {
                    TextButton({ enableNotifications(rule) }, enabled = available) { Text("Preview") }
                    TextButton({ editing = rule.id }) { Text("Edit") }
                    TextButton({
                        save(mapOf("reminders" to encodeReminders(rules - rule)), "Reminder deleted")
                    }, enabled = !app.busy) { Text("Delete") }
                }
            }
        }
        Group {
            Toggle("Quiet hours", quiet.enabled) { save(mapOf("quietEnabled" to it.toString())) }
            if (quiet.enabled) {
                TimeRow("Start", quiet.start, format) { save(mapOf("quietStart" to it.toString())) }
                TimeRow("End", quiet.end, format) { save(mapOf("quietEnd" to it.toString())) }
                if (quiet.start == quiet.end) Hint("Choose different times to silence reminders.")
            }
        }
    }
    editing?.let { key ->
        ReminderEditor(data, rules.find { it.id == key }, days, format, { editing = null }, ::update)
    }
}
