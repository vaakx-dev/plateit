package plateit

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters.previousOrSame

fun weekDays(anchor: LocalDate, weekStart: String = "Monday"): List<LocalDate> {
    val first = if (weekStart.equals("Sunday", true)) DayOfWeek.SUNDAY else DayOfWeek.MONDAY
    val start = anchor.with(previousOrSame(first))
    return List(7) { start.plusDays(it.toLong()) }
}

data class DayProjection(
    val eaten: Nutrients, val planned: Nutrients, val projected: Nutrients,
    val eatenCount: Int, val plannedCount: Int
)

private fun List<Entry>.completeTotals(): Nutrients {
    val consumption = Consumption(this)
    return consumption.totals.filterKeys { consumption.unknown(it) == 0 }
}

fun dayProjection(diary: Diary, date: LocalDate): DayProjection {
    val day = date.toString()
    val rows = diary.entries.filter { it.date == day }
    val (planned, eaten) = rows.partition { it.planned }
    return DayProjection(eaten.completeTotals(), planned.completeTotals(), rows.completeTotals(), eaten.size, planned.size)
}

fun copyWeekAsPlans(diary: Diary, sourceWeekStart: LocalDate, targetWeekStart: LocalDate): Diary {
    val days = (0L..6L).associate { sourceWeekStart.plusDays(it).toString() to targetWeekStart.plusDays(it).toString() }
    val targets = days.values.toSet()
    val occupied = diary.entries.asSequence().filter { it.date in targets }
        .mapTo(hashSetOf()) { Triple(it.date, it.meal, it.food.id) }
    val plans = diary.entries.mapNotNull { row ->
        val date = days[row.date] ?: return@mapNotNull null
        if (row.food.kind == "aggregate" || !occupied.add(Triple(date, row.meal, row.food.id))) return@mapNotNull null
        Entry(date = date, meal = row.meal, food = row.food, amount = row.amount, planned = true)
    }
    return if (plans.isEmpty()) diary else diary.copy(entries = diary.entries + plans)
}

fun confirmDayPlans(diary: Diary, date: LocalDate, today: LocalDate): Diary {
    val day = date.toString()
    val ids = diary.entries.asSequence().filter { it.date == day && it.planned }.mapTo(hashSetOf()) { it.id }
    return diary.confirmPlans(date, today, ids)
}

private val shortDate = DateTimeFormatter.ofPattern("d MMM")
private val plannerDate = DateTimeFormatter.ofPattern("EEEE, d MMM")

@Composable private fun RowScope.PlanTotals(data: Diary, label: String, totals: Nutrients, count: Int) {
    Column(Modifier.weight(1f)) {
        Hint(label)
        if (count == 0) {
            Text("None")
            return@Column
        }
        Text(totals["kcal"]?.let(data::energy) ?: "Unknown")
        macros.forEachIndexed { index, key ->
            val grams = totals[key]?.let { "${it.fmt()} g" } ?: "unknown"
            Text("${key.replaceFirstChar(Char::uppercase)} $grams", color = macroColors[index], fontSize = 12.sp)
        }
    }
}

@Composable private fun PlannerDay(app: App, day: LocalDate, today: LocalDate, projection: DayProjection) {
    val data = app.data
    val count = projection.eatenCount + projection.plannedCount
    val title = day.format(plannerDate) + if (day == today) " · Today" else ""
    Group {
        Column(Modifier.fillMaxWidth().clickable(onClickLabel = "Open diary") {
            app.date = day
            app.open("Diary")
        }.heightIn(min = 48.dp).padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Heading(title)
            if (count == 0) Hint("No entries")
            else Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PlanTotals(data, "Eaten", projection.eaten, projection.eatenCount)
                PlanTotals(data, "Planned", projection.planned, projection.plannedCount)
                PlanTotals(data, "Projected", projection.projected, count)
            }
        }
        if (day <= today && projection.plannedCount > 0) {
            TextButton({ app.save(confirmDayPlans(data, day, LocalDate.now()), "Plans marked as eaten") }, enabled = !app.busy) {
                Text("Confirm planned eaten")
            }
        }
    }
}

@Composable fun PlannerScreen(app: App) {
    val data = app.data
    val today = LocalDate.now()
    var anchor by rememberSaveable { mutableStateOf(app.date) }
    val days = weekDays(anchor, data.pref("week"))
    val start = days.first()
    val next = start.plusWeeks(1)
    val projections = remember(data, start) {
        val range = start.toString()..days.last().toString()
        val week = data.copy(entries = data.entries.filter { it.date in range })
        days.associateWith { dayProjection(week, it) }
    }
    val preview = remember(data, start) { copyWeekAsPlans(data, start, next) }
    val count = preview.entries.size - data.entries.size
    var confirm by rememberSaveable(start) { mutableStateOf(false) }
    Page {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton({ anchor = start.minusWeeks(1) }) { Icon(Icons.Outlined.ChevronLeft, "Previous week") }
            Text("${start.format(shortDate)} to ${days.last().format(shortDate)} ${days.last().year}",
                Modifier.weight(1f), textAlign = TextAlign.Center)
            IconButton({ anchor = next }) { Icon(Icons.Outlined.ChevronRight, "Next week") }
        }
        projections.forEach { (day, projection) -> PlannerDay(app, day, today, projection) }
        Action("Copy this week to next week as plans", count > 0 && !app.busy) { confirm = true }
        if (count == 0) Hint("No new portions to copy. Imported totals and duplicates are skipped.")
    }
    if (confirm && count > 0) Confirm("Copy $count ${if (count == 1) "portion" else "portions"}?",
        "Add plans for ${next.format(shortDate)} to ${next.plusDays(6).format(shortDate)}. Imported totals and duplicates are skipped.",
        { confirm = false }) {
        confirm = false
        app.save(preview, "Plans added to next week")
    }
}
