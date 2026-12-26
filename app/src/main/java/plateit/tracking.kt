package plateit

import android.app.TimePickerDialog
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.time.*
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlinx.coroutines.delay

private fun label(kind: String) = when (kind) {
    "other" -> "Other measurement"
    "exercise" -> "Workout"
    "routine" -> "Workout routine"
    "fast" -> "Fast"
    else -> kind.replaceFirstChar { it.uppercase() }
}

private fun Diary.displayUnit(kind: String) = when (kind) {
    "weight" -> pref("weight", "kg")
    "waist", "hips", "neck", "other" -> pref("length", "cm")
    "exercise", "routine" -> pref("energy", "kcal")
    "water" -> pref("water", "mL")
    "glucose" -> pref("glucose", "mmol/L")
    else -> tracking.getValue(kind)
}

private fun Diary.displayScale(unit: String) = when (unit) {
    "lb" -> 1.0 / kg(1.0)
    "kJ" -> factor()
    "in" -> 1.0 / 2.54
    "L" -> 0.001
    else -> 1.0
}

internal fun Diary.amountText(row: Reading): String {
    if (row.kind == "glucose") return "${row.value.fmt(2)} ${row.unit.ifBlank { "mmol/L" }}"
    val unit = displayUnit(row.kind)
    val amount = row.value * displayScale(unit)
    val formatted = amount.fmt(if (unit == "L") 3 else 2)
    if (amount > 0 && formatted == "0") return "<0.01 $unit"
    return "$formatted $unit"
}

private fun Reading.summary(showDate: Boolean = true) = listOfNotNull(
    date.takeIf { showDate && kind != "routine" }, time.takeIf { it.isNotBlank() },
    "$minutes min".takeIf { minutes > 0 }, source.takeUnless { kind == "routine" }
).joinToString(" · ")

@Composable private fun TimeButton(time: String, select: (String) -> Unit) {
    val context = LocalContext.current
    TextButton({
        val current = LocalTime.parse(time)
        TimePickerDialog(context, { _, hour, minute -> select(LocalTime.of(hour, minute).toString()) },
            current.hour, current.minute, true).show()
    }) { Text("Time · $time") }
}

@Composable private fun ReadingEditor(app: App, kind: String, original: Reading?, close: () -> Unit) {
    val data = app.data
    val routine = kind == "routine"
    val workout = kind == "exercise" || routine
    val template = original?.kind == "routine" && !routine
    val previous = original.takeUnless { template }
    val timed = kind in listOf("glucose", "sleep", "fast")
    val today = LocalDate.now()
    var date by rememberSaveable { mutableStateOf(previous?.date ?: minOf(app.date, today).toString()) }
    var time by rememberSaveable { mutableStateOf(previous?.time?.takeIf { it.isNotBlank() } ?: LocalTime.now().toString().take(5)) }
    var name by rememberSaveable { mutableStateOf(original?.name.orEmpty()) }
    var minutes by rememberSaveable { mutableStateOf(original?.minutes?.takeIf { it > 0 }?.toString().orEmpty()) }
    var unit by rememberSaveable { mutableStateOf(if (kind == "glucose" && original != null) original.unit.ifBlank { "mmol/L" } else data.displayUnit(kind)) }
    val scale = data.displayScale(unit)
    val initial = original?.let { (it.value * scale).fmt(6) }.orEmpty()
    var amount by rememberSaveable { mutableStateOf(initial) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var pending by remember { mutableStateOf<Reading?>(null) }
    val title = label(kind).lowercase()
    fun save(row: Reading, duplicates: List<Reading>) {
        val updated = data.saveReading(row, duplicates)
        val prefs = if (kind == "glucose" && previous == null) data.prefs + ("glucose" to unit) else data.prefs
        app.save(updated.copy(prefs = prefs), "${label(kind)} saved", done = close)
    }
    fun submit() {
        val value = if (original != null && amount == initial) original.value else amount.trim().replace(',', '.').toDoubleOrNull()?.div(scale)
        val duration = minutes.toIntOrNull()
        error = if (!routine && LocalDate.parse(date) > LocalDate.now()) "Choose today or an earlier date."
            else readingError(kind, value, name, duration)
        if (error != null || value == null) return
        val row = Reading(
            id = previous?.id ?: id(), date = if (routine) today.toString() else date,
            kind = kind, name = name.trim(), value = value, minutes = duration ?: 0,
            time = if (timed) time else previous?.time.orEmpty(),
            unit = if (kind == "glucose") unit else tracking.getValue(kind),
            source = if (template) "Routine" else previous?.source ?: "Manual", batch = previous?.batch.orEmpty()
        )
        if (data.conflictsWith(row).isEmpty()) save(row, emptyList()) else pending = row
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = colors.background) {
            Column(Modifier.safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Heading(if (previous != null) "Edit $title" else "Add $title")
                if (!routine) DateButton(LocalDate.parse(date)) { date = it.toString() }
                if (timed) TimeButton(time) { time = it }
                if (workout || kind == "other") Field(if (workout) "Activity" else "Measurement name", name) { name = it }
                if (workout) Field("Duration (minutes)", minutes, true) { minutes = it }
                if (kind == "glucose") Choices(listOf("mmol/L", "mg/dL"), unit) {
                    if (it != unit) { unit = it; amount = "" }
                }
                val field = when {
                    workout -> "Energy ($unit)"
                    kind == "steps" -> "Steps"
                    kind == "other" -> "Length ($unit)"
                    kind == "fast" -> "Duration ($unit)"
                    else -> "${label(kind)} ($unit)"
                }
                Field(field, amount, true) { amount = it }
                error?.let { ErrorHint(it) }
                Action(if (previous != null) "Save changes" else "Save $title", !app.busy, ::submit)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    if (previous != null) TextButton({ deleting = true }) { Text("Delete") }
                    TextButton(close) { Text("Cancel") }
                }
            }
        }
    }
    if (deleting && previous != null) Confirm("Delete $title?", "${previous.summary()} · ${data.amountText(previous)}", { deleting = false }) {
        deleting = false
        app.save(data.copy(readings = data.readings - previous), "${label(kind)} deleted", done = close)
    }
    pending?.let { row ->
        val duplicates = data.conflictsWith(row)
        val existing = duplicates.joinToString("\n") { "${it.summary()} · ${data.amountText(it)}" }
        Confirm("Replace existing $title?", "$existing\nNew value: ${data.amountText(row)}", { pending = null }) {
            pending = null
            save(row, duplicates)
        }
    }
}

@Composable private fun FastTimer(app: App) {
    val start = app.data.pref("fastStart").toLongOrNull()
    if (start == null) {
        Action("Start fast", !app.busy) { app.pref("fastStart", System.currentTimeMillis().toString()) }
        return
    }
    var now by remember(start) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(start) {
        while (true) { now = System.currentTimeMillis(); delay(1000) }
    }
    val seconds = (now - start).coerceAtLeast(0) / 1000
    val elapsed = String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    Action("End fast · $elapsed", !app.busy) {
        val ended = app.data.endFast(Instant.now(), ZoneId.systemDefault())
        if (ended != null) app.save(ended, "Fast recorded") else app.message("Check the device time before ending this fast.")
    }
    TextButton({ app.save(app.data.copy(prefs = app.data.prefs - "fastStart"), "Timer cancelled") }) { Text("Cancel timer") }
}

@Composable private fun MovementWeek(data: Diary, kind: String, records: List<Reading>, day: LocalDate) {
    val first = if (data.pref("week") == "Sunday") DayOfWeek.SUNDAY else DayOfWeek.MONDAY
    val start = day.with(TemporalAdjusters.previousOrSame(first))
    val dates = start.toString()..start.plusDays(6).toString()
    val week = records.filter { it.date in dates }
    val count = week.size
    val target = data.pref("workouts").toIntOrNull()?.takeIf { it > 0 }
    val minutes = data.pref("minutes").toIntOrNull()?.takeIf { it > 0 }
    val progress = when {
        kind == "steps" -> if (week.isEmpty()) "Not logged" else "${week.sumOf { it.value }.fmt(0)} steps"
        target != null -> "$count of $target workouts"
        else -> "$count workouts"
    }
    Item("Week of $start", value = progress)
    if (kind == "exercise") {
        if (week.isNotEmpty()) Item("${week.sumOf { it.minutes.toLong() }} min", value = data.energy(week.sumOf { it.value }))
        if (minutes != null) Hint("Target: $minutes min per workout")
    }
}

@Composable fun TrackScreen(app: App) {
    if (app.route.title == "Weight") { NutritionScreen(app); return }
    val data = app.data
    val arg = app.route.arg
    val selected = remember(arg) { data.readings.find { it.id == arg } }
    val kind = selected?.kind ?: arg.takeIf { it in tracking } ?: if (app.route.title == "Measurements") "waist" else "weight"
    val records = remember(data.readings, kind) {
        data.readings.filter { it.kind == kind }.sortedByDescending { it.date + it.time }
    }
    val routine = kind == "routine"
    val length = tracking[kind] == "cm"
    val day = minOf(app.date, LocalDate.now())
    var editing by rememberSaveable { mutableStateOf(selected?.id) }
    var logging by rememberSaveable { mutableStateOf(false) }
    val title = label(kind)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Heading(if (routine) "Workout routines" else title)
            if (!routine) Group {
                if (length) {
                    Choices(listOf("cm", "in"), data.displayUnit(kind)) { app.pref("length", it) }
                    val latest = records.firstOrNull()
                    if (latest != null) {
                        val first = records.last { kind != "other" || it.name.trim().equals(latest.name.trim(), ignoreCase = true) }
                        if (first.date != latest.date) {
                            val change = latest.value - first.value
                            val subject = if (kind == "other") latest.name else "Change"
                            Item("$subject since ${first.date}", value = data.amountText(first.copy(value = change)))
                        }
                    }
                }
                if (kind == "water") Choices(listOf("mL", "L"), data.displayUnit(kind)) { app.pref("water", it) }
                if (kind == "weight") Item("Weight graph") { app.open("Weight") }
                if (kind == "exercise") Item("Workout routines") { app.open("Track", "routine") }
                if (kind == "steps" || kind == "exercise") MovementWeek(data, kind, records, day)
                if (!length && kind != "weight") {
                    val date = day.toString()
                    val rows = records.filter { it.date == date }
                    val last = rows.firstOrNull()
                    val summary = when {
                        last == null -> "Not logged"
                        kind == "water" || kind == "exercise" -> data.amountText(last.copy(value = rows.sumOf { it.value }))
                        else -> data.amountText(last)
                    }
                    Item(if (day == LocalDate.now()) "Today" else day.toString(), value = summary)
                    Toggle("Pin to Today", data.pref("pin:$kind") == "true") { app.pref("pin:$kind", it.toString()) }
                }
            }
        }
        if (kind == "fast") item { FastTimer(app) }
        item { Action("Add ${title.lowercase()}") { editing = "" } }
        if (length || kind == "weight") item {
            Group {
                listOf("weight", "waist", "hips", "neck", "other").filterNot { it == kind }.forEach { other ->
                    Item(label(other)) { app.open("Track", other) }
                }
            }
        }
        if (!routine) item { Heading("History") }
        if (records.isEmpty()) item { Hint(if (routine) "No saved routines." else "No readings yet.") }
        items(records, key = { it.id }) { row ->
            Group {
                Item(row.name.ifBlank { row.date }, row.summary(row.name.isNotBlank()), data.amountText(row)) { editing = row.id }
                if (routine) TextButton({ logging = true; editing = row.id }) { Text("Log workout") }
            }
        }
    }
    editing?.let { id ->
        ReadingEditor(app, if (logging) "exercise" else kind, records.find { it.id == id }) {
            editing = null
            logging = false
        }
    }
}
