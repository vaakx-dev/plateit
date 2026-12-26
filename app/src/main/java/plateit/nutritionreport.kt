package plateit

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

internal fun nutrientName(key: String) = when (key) {
    "kcal" -> "Calories"
    "saturated", "trans", "polyunsaturated", "monounsaturated" -> "${key.replaceFirstChar { it.uppercase() }} fat"
    else -> key.replaceFirstChar { it.uppercase() }
}

private const val LB_PER_KG = 2.20462262185

fun Diary.kg(value: Double) = if (pref("weight") == "lb") value / LB_PER_KG else value

internal fun Diary.weightInput(kg: Double?): String {
    if (kg == null) return ""
    val value = if (pref("weight") == "lb") kg * LB_PER_KG else kg
    return value.signedAmount(2)
}

internal fun Double.signedAmount(decimals: Int) = fmt(decimals).let { if (it == "-0") "0" else it }

fun Diary.weight(kg: Double) = "${weightInput(kg)} ${if (pref("weight") == "lb") "lb" else "kg"}"

internal fun Diary.editedWeight(input: String, original: Double?): Double? {
    if (input == weightInput(original)) return original
    return input.goalNumber()?.takeIf { it > 0 }?.let(::kg)
}

fun percentages(values: List<Double>): List<Int> {
    val sum = values.sum()
    if (!sum.isFinite() || sum <= 0 || values.any { it < 0 }) return emptyList()
    val exact = values.map { it / sum * 100 }
    val result = exact.map { it.toInt() }.toMutableList()
    exact.indices.sortedByDescending { exact[it] - result[it] }.take(100 - result.sum()).forEach { result[it]++ }
    return result
}

fun Nutrients.split(): List<Int> = percentages(energyPerGram.map { (key, factor) ->
    (get(key) ?: return emptyList()) * factor
})

internal class Consumption(val entries: List<Entry>) {
    val totals = entries.map { it.nutrients }.total()
    private val counts = entries.flatMap { it.food.nutrients.keys }.groupingBy { it }.eachCount()
    fun unknown(key: String) = entries.size - counts.getOrDefault(key, 0)
    fun complete(key: String) = totals[key]?.takeIf { unknown(key) == 0 }
    fun contributors(key: String) = entries.mapNotNull { entry ->
        val amount = entry.food.nutrients[key]?.times(entry.amount) ?: return@mapNotNull null
        if (amount > 0) entry to amount else null
    }.sortedByDescending { it.second }
}

internal fun Diary.consumed(start: LocalDate, end: LocalDate): List<Entry> {
    val range = start.toString()..end.toString()
    return entries.filter { !it.planned && it.date in range }
}

internal data class MealEnergy(val name: String, val slot: Int, val kcal: Double?)

internal fun Diary.mealEnergy(rows: List<Entry>): List<MealEnergy> {
    val grouped = rows.groupBy { it.meal }
    val order = meals + (grouped.keys - meals).sorted()
    return order.mapIndexedNotNull { slot, name ->
        val entries = grouped[name] ?: return@mapIndexedNotNull null
        MealEnergy(name, slot, Consumption(entries).complete("kcal"))
    }
}

internal fun Diary.weekStart(date: LocalDate): LocalDate {
    val day = if (pref("week") == "Sunday") DayOfWeek.SUNDAY else DayOfWeek.MONDAY
    return date.with(TemporalAdjusters.previousOrSame(day))
}

internal class WeeklyIntake(rows: List<Entry>) {
    val days = rows.groupBy { it.date }.mapValues { Consumption(it.value).complete("kcal") }
    val missing = days.filterValues { it == null }.keys.sorted()
    val average = if (days.isEmpty() || missing.isNotEmpty()) null else days.values.filterNotNull().average()
    val insufficient = days.size < 2

    fun changeFrom(previous: WeeklyIntake): Double? {
        if (average == null || previous.average == null) return null
        return average - previous.average
    }
}

internal data class WeightSample(val reading: Reading, val mean: Double?)

internal fun Diary.weightHistory(): List<WeightSample> {
    val weights = readings.filter { it.kind == "weight" }.sortedWith(readingOrder)
    var first = 0
    return weights.mapIndexed { index, reading ->
        val start = LocalDate.parse(reading.date).minusDays(6).toString()
        while (weights[first].date < start) first++
        val mean = if (first == index) null else weights.subList(first, index + 1).map { it.value }.average()
        WeightSample(reading, mean)
    }
}

internal data class WeightProgress(val startDate: String?, val starting: Double?, val current: Reading?, val change: Double?)

internal fun Diary.weightProgress(today: String): WeightProgress {
    val current = currentWeight(today)
    val start = pref("startDate").takeIf { it.isNotBlank() }
    val first = readings.asSequence().filter { it.kind == "weight" && it.date <= today && (start == null || it.date >= start) }
        .minWithOrNull(readingOrder)
    val configured = pref("startWeight").goalNumber()?.takeIf { it > 0 }
    val starting = configured ?: first?.value
    val change = if (first != null && current != null && starting != null && (configured != null || first != current)) current.value - starting else null
    return WeightProgress(start ?: first?.date, starting, current, change)
}
