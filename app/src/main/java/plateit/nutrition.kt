package plateit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.abs

@Composable fun MacroText(values: Nutrients, percent: Boolean) {
    val split = values.split()
    if (percent && split.isEmpty()) {
        Hint("No complete macro split")
        return
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        macros.forEachIndexed { index, key ->
            val amount = if (percent) "${split[index]}%" else values[key]?.let { "${it.fmt()} g" } ?: "Unknown"
            Text("${nutrientName(key)}\n$amount", Modifier.weight(1f), color = macroColors[index])
        }
    }
}

@Composable internal fun ChartKey(label: String, tint: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(10.dp).background(tint, CircleShape))
        Text(label, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable private fun Distribution(label: String, labels: List<String>, shares: List<Int>, amounts: List<String>, palette: List<Color>) {
    if (shares.isNotEmpty()) {
        Box(Modifier.fillMaxWidth().padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(144.dp).padding(10.dp)) {
                var angle = -90f
                shares.forEachIndexed { index, share ->
                    drawArc(palette[index], angle, share * 3.6f, false, style = Stroke(20.dp.toPx()))
                    angle += share * 3.6f
                }
            }
            Heading(label)
        }
    } else Hint("A breakdown needs complete, non-zero totals.")
    labels.forEachIndexed { index, name ->
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.weight(1f)) {
                if (shares.isEmpty()) Text(name) else ChartKey(name, palette[index])
            }
            Text(amounts[index])
            if (shares.isNotEmpty()) Text("${shares[index]}%")
        }
    }
}

@Composable private fun Contributors(app: App, intake: Consumption, key: String, dismiss: () -> Unit) {
    val rows = remember(intake, key) { intake.contributors(key) }
    AlertDialog(onDismissRequest = dismiss, shape = shape,
        title = { Heading("Highest in ${nutrientName(key).lowercase()}") },
        text = {
            LazyColumn {
                item { Hint("Known for ${intake.entries.size - intake.unknown(key)} of ${intake.entries.size} entries") }
                if (rows.isEmpty()) item { Text("No known contributions") }
                items(rows) { (entry, amount) ->
                    Item(entry.food.name, "${entry.meal} · ${entry.date}", app.data.value(key, amount)) {
                        dismiss()
                        app.open("Portion", entry.id)
                    }
                }
            }
        }, confirmButton = { TextButton(dismiss) { Text("Close") } })
}

@Composable private fun NutrientRow(data: Diary, intake: Consumption, key: String, goals: List<Nutrients>, select: () -> Unit) {
    val unknown = intake.unknown(key)
    val amount = intake.totals[key]
    val targets = goals.mapNotNull { it[key] }
    val goal = targets.sum().takeIf { targets.size == goals.size }
    val detail = buildList {
        if (unknown > 0) add("$unknown unknown")
        if (goal == null && targets.isNotEmpty()) add("Goals on ${targets.size} of ${goals.size} days")
        if (goal != null) add("Goal ${data.value(key, goal)}")
        if (goal != null && amount != null && unknown == 0) {
            val difference = data.value(key, abs(goal - amount))
            add(if (amount > goal) "$difference over" else "$difference left")
        }
    }
    Item(nutrientName(key), detail.joinToString(" · "), data.value(key, amount), select)
}

@Composable private fun Report(app: App, entries: List<Entry>) {
    val data = app.data
    var view by rememberSaveable { mutableStateOf("Calories") }
    var ranking by rememberSaveable { mutableStateOf<String?>(null) }
    Choices(listOf("Calories", "Nutrients", "Macros"), view) { view = it }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton({ app.open("History", if (view == "Macros") view else "Calories") }) { Text("History") }
        TextButton({ app.open("Weekly report") }) { Text("Weekly report") }
        TextButton({ app.open("Goals") }) { Text("Goals") }
    }
    if (entries.isEmpty()) {
        Hint("No eaten food in this range.")
        Action("Log food") { app.log() }
        return
    }
    val intake = remember(entries) { Consumption(entries) }
    val goals = remember(data, entries) { entries.map { it.date }.distinct().map { data.targets(it) } }
    if (goals.size > 1) Hint("Totals and goals for ${goals.size} logged days")
    if (view == "Calories") {
        val meals = remember(entries, data.meals) { data.mealEnergy(entries) }
        val amounts = meals.map { it.kcal }
        val shares = if (null in amounts) emptyList() else percentages(amounts.filterNotNull())
        val lightness = if (colors.surface.luminance() < 0.5f) 0.67f else 0.38f
        val palette = meals.map { Color.hsl((215f + it.slot * 137.508f) % 360f, 0.65f, lightness) }
        Group {
            Distribution("Calories", meals.map { it.name }, shares, amounts.map { data.value("kcal", it) }, palette)
            NutrientRow(data, intake, "kcal", goals) { ranking = "kcal" }
        }
    } else {
        if (view == "Macros") Group {
            val split = if (macros.all { intake.unknown(it) == 0 }) intake.totals.split() else emptyList()
            Distribution("Macros", macros.map(::nutrientName), split, macros.map { data.value(it, intake.complete(it)) }, macroColors)
        }
        Heading("Consumed and goals")
        Group {
            val keys = if (view == "Macros") macros else listOf("kcal") + units.keys
            keys.forEach { key -> NutrientRow(data, intake, key, goals) { ranking = key } }
        }
    }
    ranking?.let { Contributors(app, intake, it) { ranking = null } }
}

private val dateLabel = DateTimeFormatter.ofPattern("d MMM yyyy")

@Composable private fun Weekly(app: App) {
    val data = app.data
    val start = data.weekStart(app.date)
    val end = start.plusDays(6)
    val range = start.toString()..end.toString()
    val week = remember(data.entries, start) { WeeklyIntake(data.consumed(start, end)) }
    val previous = remember(data.entries, start) { WeeklyIntake(data.consumed(start.minusWeeks(1), start.minusDays(1))) }
    val movement = data.readings.filter { it.date in range }
    fun average(summary: WeeklyIntake) = summary.average?.let { data.energy(it) } ?: if (summary.days.isEmpty()) "No food logged" else "Missing energy"
    fun detail(summary: WeeklyIntake): String {
        if (summary.missing.isEmpty()) return if (summary.days.size == 1) "1 logged day" else "${summary.days.size} logged days"
        val day = DateTimeFormatter.ofPattern("EEE d MMM")
        return "Check " + summary.missing.joinToString { LocalDate.parse(it).format(day) }
    }
    Heading("${start.format(dateLabel)} to ${end.format(dateLabel)}")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton({ app.date = app.date.minusWeeks(1) }) { Text("Previous week") }
        TextButton({ app.date = app.date.plusWeeks(1) }) { Text("Next week") }
    }
    Group {
        Item("Logged days", value = "${week.days.size} / 7")
        Item("Completed", value = "${data.complete.count { it in range }} / 7")
        Item("Daily average", if (week.missing.isEmpty()) "Logged days only" else detail(week), average(week))
        Item("Previous week", detail(previous), average(previous))
        week.changeFrom(previous)?.let { delta ->
            val amount = data.energy(abs(delta))
            val change = when {
                amount == data.energy(0.0) -> "No change"
                delta > 0 -> "$amount more"
                else -> "$amount less"
            }
            Item("Daily average change", "Compared with last week", change)
        }
        if (week.insufficient || previous.insufficient) Hint("Too few days for a reliable comparison. Log food on at least two days in each week.")
        val exercises = movement.filter { it.kind == "exercise" }
        if (exercises.isNotEmpty()) Item("Exercise", "${exercises.sumOf { it.minutes }} min", data.energy(exercises.sumOf { it.value }))
        val steps = movement.filter { it.kind == "steps" }
        if (steps.isNotEmpty()) Item("Steps", value = steps.sumOf { it.value }.fmt(0))
        movement.filter { it.kind == "weight" }.maxWithOrNull(readingOrder)?.let { Item("Last weight", it.date, data.weight(it.value)) { app.open("Weight") } }
    }
    Group {
        repeat(7) {
            val date = start.plusDays(it.toLong())
            val key = date.toString()
            val goal = data.targets(key)["kcal"]?.let { "Goal ${data.energy(it)}" }
            val detail = listOfNotNull(goal, "Complete".takeIf { key in data.complete }).joinToString(" · ")
            val amount = if (key !in week.days) "Not logged" else week.days[key]?.let(data::energy) ?: "Missing energy"
            Item(date.format(DateTimeFormatter.ofPattern("EEE, d MMM")), detail, amount) { app.date = date; app.open("Diary") }
        }
    }
    Item("Export diary") { app.open("Backup & transfer") }
}

@Composable fun NutritionScreen(app: App) {
    if (app.route.title == "Weekly report") {
        Page { Weekly(app) }
        return
    }
    val graph = app.route.title == "Weight" || app.route.title == "History"
    var metric by rememberSaveable { mutableStateOf(when {
        app.route.title == "Weight" -> "Weight"
        app.route.arg == "Macros" -> "Macros"
        else -> "Calories"
    }) }
    var period by rememberSaveable { mutableStateOf(if (graph) "Month" else "Day") }
    var chartEnd by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }
    val end = if (graph) LocalDate.parse(chartEnd) else app.date
    var custom by rememberSaveable { mutableStateOf(end.minusDays(29).toString()) }
    val data = app.data
    val start = remember(period, end, custom, data, metric) {
        when (period) {
            "Week" -> end.minusDays(6)
            "Month" -> end.minusDays(29)
            "Year" -> end.minusDays(364)
            "Custom" -> LocalDate.parse(custom)
            "All" -> {
                val earliest = if (graph && metric == "Weight") data.readings.filter { it.kind == "weight" }.minOfOrNull { it.date }
                    else data.entries.filterNot { it.planned }.minOfOrNull { it.date }
                earliest?.let { minOf(LocalDate.parse(it), end) } ?: end
            }
            else -> end
        }
    }
    val controls: @Composable () -> Unit = {
        if (graph) Choices(listOf("Weight", "Calories", "Macros"), metric) { metric = it }
        val periods = listOf("Week", "Month", "Year", "All", "Custom")
        Choices(if (graph) periods else listOf("Day") + periods, period) { period = it }
        if (period == "Day") DayPicker(app) else {
            if (period == "Custom") Row(verticalAlignment = Alignment.CenterVertically) {
                Text("From")
                DateButton(start) { custom = it.toString() }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (period == "Custom") "To" else "${start.format(dateLabel)} to")
                DateButton(end) { if (graph) chartEnd = it.toString() else app.date = it }
            }
        }
        if (start > end) Hint("Choose an end date on or after the start.")
    }
    if (graph) History(app, metric, start, end, controls) else Page {
        controls()
        if (start <= end) Report(app, remember(data, start, end) { data.consumed(start, end) })
    }
}
