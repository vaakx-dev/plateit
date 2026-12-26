package plateit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.input.key.*
import kotlinx.coroutines.launch
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

private data class HistoryPoint(
    val date: LocalDate,
    val amounts: List<Double?>,
    val goals: List<Double?>,
    val mean: Double? = null,
    val reading: Reading? = null
) {
    val key get() = reading?.id ?: date.toString()
}

private fun Diary.foodHistory(start: LocalDate, end: LocalDate, metric: String): List<HistoryPoint> {
    val keys = if (metric == "Macros") macros else listOf("kcal")
    val factor = if (metric == "Calories") factor() else 1.0
    return consumed(start, end).groupBy { it.date }.toSortedMap().map { (date, rows) ->
        val intake = Consumption(rows)
        val targets = targets(date)
        HistoryPoint(LocalDate.parse(date), keys.map { intake.complete(it)?.times(factor) }, keys.map { targets[it]?.times(factor) })
    }
}

private fun Diary.weightPoints(weights: List<WeightSample>, start: LocalDate, end: LocalDate): List<HistoryPoint> {
    val range = start.toString()..end.toString()
    val factor = 1.0 / kg(1.0)
    val goals = listOf(pref("goalWeight").positive()?.times(factor))
    return weights.filter { it.reading.date in range }.map { (reading, mean) ->
        HistoryPoint(LocalDate.parse(reading.date), listOf(reading.value * factor), goals, mean?.times(factor), reading)
    }
}

private fun List<Double?>.summary(unit: String): String {
    if (size == 1) return first()?.let { "${it.fmt(if (unit == "kg" || unit == "lb") 2 else 0)} $unit" } ?: "Unknown"
    return mapIndexed { index, value -> "${nutrientName(macros[index])} ${value?.let { "${it.fmt()} g" } ?: "unknown"}" }.joinToString(" · ")
}

private fun HistoryPoint.detail(unit: String) = listOfNotNull(
    reading?.source,
    mean?.let { "7-day mean ${it.fmt(2)} $unit" },
    goals.takeIf { values -> values.any { it != null } }?.let {
        val label = if (reading == null) "Goal" else "Current goal"
        "$label ${it.summary(unit)}"
    }
).joinToString(" · ")

@Composable private fun Plot(points: List<HistoryPoint>, start: LocalDate, end: LocalDate, metric: String, unit: String, index: Int, select: (Int) -> Unit) {
    val palette = if (metric == "Macros") macroColors else listOf(colors.onSurface)
    val trend = macroColors.first()
    val grid = colors.outlineVariant
    val guide = muted
    val selected = points[index]
    val currentGoal = if (metric == "Weight") selected.goals.single() else null
    val (low, high) = remember(points) {
        val values = points.flatMap { (it.amounts + it.goals + it.mean).filterNotNull() }
        val minimum = if (metric == "Weight") floor(values.min() - 0.2) else 0.0
        minimum to ceil(values.max() + 0.2)
    }
    val days = end.toEpochDay() - start.toEpochDay()
    fun fraction(date: LocalDate) = if (days == 0L) 0.5f else (date.toEpochDay() - start.toEpochDay()).toFloat() / days
    fun inspect(x: Float) = select(points.indices.minBy { abs(fraction(points[it].date) - x) })
    val hasTrend = points.any { it.mean != null }
    val hasGoals = points.any { point -> point.goals.any { it != null } }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        palette.forEachIndexed { i, tint -> ChartKey(if (metric == "Macros") nutrientName(macros[i]) else "Reading ($unit)", tint) }
        if (hasTrend) ChartKey("7-day mean", trend)
    }
    if (hasGoals) Hint(if (currentGoal != null) "Dashed line: current goal" else "Dashed marks show goals")
    Row(Modifier.fillMaxWidth().height(190.dp)) {
        Column(Modifier.fillMaxHeight(), verticalArrangement = Arrangement.SpaceBetween, horizontalAlignment = Alignment.End) {
            repeat(4) { Hint((high - (high - low) * it / 3).fmt()) }
        }
        Canvas(Modifier.weight(1f).fillMaxHeight().padding(10.dp)
            .semantics {
                contentDescription = "$metric, ${selected.date}: ${selected.amounts.summary(unit)}. ${selected.detail(unit)}"
                if (points.size > 1) {
                    progressBarRangeInfo = ProgressBarRangeInfo(index.toFloat(), 0f..points.lastIndex.toFloat())
                    setProgress { select(it.roundToInt().coerceIn(points.indices)); true }
                }
            }
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                val next = when (event.key) {
                    Key.DirectionLeft -> index - 1
                    Key.DirectionRight -> index + 1
                    else -> return@onKeyEvent false
                }
                if (next !in points.indices) return@onKeyEvent false
                select(next)
                true
            }
            .focusable()
            .pointerInput(points, start, end) { detectTapGestures { inspect(it.x / size.width) } }
            .pointerInput(points, start, end) { detectHorizontalDragGestures { change, _ -> inspect(change.position.x / size.width) } }) {
            fun location(point: HistoryPoint, value: Double) = Offset(size.width * fraction(point.date), size.height * ((high - value) / (high - low)).toFloat())
            repeat(4) {
                val y = size.height * it / 3
                drawLine(grid, Offset(0f, y), Offset(size.width, y))
            }
            val dash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))
            drawLine(guide, location(selected, low), location(selected, high), pathEffect = dash)
            if (currentGoal != null) {
                val y = location(selected, currentGoal).y
                drawLine(guide, Offset(0f, y), Offset(size.width, y), 1.5.dp.toPx(), pathEffect = dash)
            }
            points.forEachIndexed { i, point ->
                val previous = points.getOrNull(i - 1)
                val prior = previous?.takeIf { it.date.plusDays(1) == point.date }
                val radius = when { i == index -> 5.dp; points.size > 60 -> 1.5.dp; else -> 3.dp }.toPx()
                palette.forEachIndexed { series, tint ->
                    if (metric != "Weight") point.goals[series]?.let { goal ->
                        val target = location(point, goal)
                        val from = if (prior?.goals?.get(series) == goal) location(prior, goal) else target.copy(x = (target.x - 8.dp.toPx()).coerceAtLeast(0f))
                        drawLine(tint, from, target.copy(x = (target.x + 5.dp.toPx()).coerceAtMost(size.width)), 1.5.dp.toPx(), pathEffect = dash, alpha = 0.65f)
                    }
                    point.amounts[series]?.let { amount ->
                        val spot = location(point, amount)
                        if (metric != "Weight") prior?.amounts?.get(series)?.let { drawLine(tint, location(prior, it), spot, 1.5.dp.toPx()) }
                        drawCircle(tint, radius, spot)
                    }
                }
                point.mean?.let { mean ->
                    val spot = location(point, mean)
                    if (previous?.mean != null && point.date <= previous.date.plusDays(7)) {
                        drawLine(trend, location(previous, previous.mean), spot, 2.dp.toPx())
                    }
                    drawCircle(trend, radius * 0.75f, spot)
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Hint(start.toString())
        if (start != end) Hint(end.toString())
    }
}

@Composable private fun WeightOverview(data: Diary) {
    val today = LocalDate.now().toString()
    val progress = remember(data, today) { data.weightProgress(today) }
    val goal = data.pref("goalWeight").positive()
    val starting = progress.startDate?.let { "Starting · $it" } ?: "Starting"
    fun display(kg: Double?) = kg?.let(data::weight) ?: "Not set"
    val change = if (progress.starting != null && progress.change == null) "Baseline" else display(progress.change)
    val rows = listOf(starting to display(progress.starting), "Current" to display(progress.current?.value), "Goal" to display(goal), "Change" to change)
    Group {
        rows.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                pair.forEach { (label, amount) ->
                    Column(Modifier.weight(1f)) {
                        Hint(label)
                        Heading(amount)
                    }
                }
            }
        }
    }
}

@Composable internal fun History(app: App, metric: String, start: LocalDate, end: LocalDate, controls: @Composable () -> Unit) {
    val data = app.data
    val weight = metric == "Weight"
    val weights = remember(data.readings, weight) { if (weight) data.weightHistory() else emptyList() }
    val points = remember(data, start, end, metric) {
        if (weight) data.weightPoints(weights, start, end) else data.foodHistory(start, end, metric)
    }
    val unit = when (metric) {
        "Weight" -> data.pref("weight", "kg")
        "Calories" -> data.pref("energy", "kcal")
        else -> "g"
    }
    var selected by rememberSaveable(metric, start, end) { mutableStateOf("") }
    val index = points.indexOfFirst { it.key == selected }.takeIf { it >= 0 } ?: points.lastIndex
    val point = points.getOrNull(index)
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    fun open(row: HistoryPoint) {
        selected = row.key
        if (row.reading != null) app.open("Track", row.reading.id) else {
            app.date = row.date
            app.open("Diary")
        }
    }
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Column {
                controls()
                if (weight && start <= end) WeightOverview(data)
            }
        }
        if (start > end) return@LazyColumn
        item {
            if (point == null) Hint("No readings in this range. Try All or add one.") else Group {
                if (points.any { row -> row.amounts.any { it != null } }) {
                    Plot(points, start, end, metric, unit, index) { selected = points[it].key }
                } else Hint("No complete readings for this metric.")
                Item(point.date.toString(), point.detail(unit), point.amounts.summary(unit)) { open(point) }
                if (weight && points.size == 1 && point.mean == null) Hint("One reading is a baseline. A trend needs more data.")
                if (weight) TextButton({ app.date = point.date; app.open("Diary") }) { Text("View diary for ${point.date}") }
            }
        }
        if (weight) item {
            Action("Add or edit weight") { app.open("Track", "weight") }
            Item("Waist, hips and neck") { app.open("Track", "waist") }
            Item("Weight goal") { app.open("Goals") }
            Toggle("Pin weight to Today", data.pref("pin:weight") == "true") { app.pref("pin:weight", it.toString()) }
        }
        if (points.isNotEmpty()) item { Heading("Readings · ${points.size}") }
        items(points.asReversed(), key = { it.key }) { row ->
            Item(row.date.toString(), row.detail(unit), row.amounts.summary(unit)) {
                selected = row.key
                scope.launch { list.scrollToItem(1) }
            }
        }
    }
}
