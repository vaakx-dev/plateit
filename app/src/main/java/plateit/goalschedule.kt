package plateit

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import kotlin.math.abs

internal val readingOrder = compareBy<Reading>({ it.date }, { it.time })

internal fun Diary.currentWeight(today: String) = readings.asSequence().filter { it.kind == "weight" && it.date <= today }
    .maxWithOrNull(readingOrder)

internal val energyPerGram = mapOf("carbs" to 4, "fat" to 9, "protein" to 4)

internal fun Diary.scheduled(date: String, weekday: Int) = goals.asSequence()
    .filter { it.weekday == weekday && it.date <= date }.maxByOrNull { it.date }?.takeUnless { it.removed }

internal fun Diary.reviseGoals(changes: List<Goal>): Diary {
    val dates = changes.map { it.date to it.weekday }.toSet()
    return copy(goals = goals.filterNot { (it.date to it.weekday) in dates } + changes)
}

internal fun Diary.activeGoals(date: String) = (0..7).mapNotNull { scheduled(date, it)?.copy(date = date) }

internal fun Diary.mealSchedule(date: String): Goal? = goal(date).takeIf { "kcal" in it.nutrients }
    ?: activeGoals(date).firstOrNull { "kcal" in it.nutrients }

private fun Diary.untilNextChange(date: String, weekday: Int? = null, values: (Goal) -> Nutrients): List<Goal> {
    val active = if (weekday == null) activeGoals(date).associateBy { it.weekday } else {
        val base = scheduled(date, weekday) ?: scheduled(date, 0) ?: Goal(date)
        mapOf(weekday to base.copy(date = date, weekday = weekday))
    }
    val future = goals.filter { it.date > date && (weekday == null || it.weekday == weekday || it.weekday == 0 && it.removed) }
    val next = future.filter { goal ->
        val previous = active[goal.weekday] ?: active[0]
        goal.removed || values(goal) != previous?.let(values).orEmpty()
    }.minOfOrNull { it.date }
    return active.values + future.filter { next == null || it.date < next }
}

private val macroKeys = energyPerGram.keys + "kcal"

internal fun Diary.macroGoals(date: String, weekday: Int, targets: Nutrients): Diary {
    val affected = untilNextChange(date, weekday) { goal -> goal.nutrients.filterKeys { it in macroKeys } }
    return reviseGoals(affected.map { it.copy(nutrients = (it.nutrients - macroKeys) + targets) })
}

internal fun Diary.allocate(date: String, shares: Map<String, Double>): Diary {
    val affected = untilNextChange(date) { it.meals }
    return reviseGoals(affected.filter { "kcal" in it.nutrients }.map { it.copy(meals = shares) })
}

internal fun Diary.nutrientGoals(date: String, keys: Set<String>, targets: Nutrients): Diary {
    val goals = untilNextChange(date) { goal -> goal.nutrients.filterKeys { it in keys } }
    val defaults = if (targets.isEmpty() || goals.any { it.weekday == 0 && it.date == date }) emptyList() else listOf(Goal(date))
    val changes = (defaults + goals).mapNotNull {
        val nutrients = (it.nutrients - keys) + targets
        if (nutrients == it.nutrients) null else it.copy(nutrients = nutrients, removed = nutrients.isEmpty())
    }
    return if (changes.isEmpty()) this else reviseGoals(changes)
}

internal fun Diary.changeMeals(date: String, slots: List<String>, old: String, replacement: String?): Diary {
    val default = pref("meal", meals.first())
    val next = if (default == old) replacement ?: slots.first() else default
    val updated = copy(meals = slots, prefs = prefs + ("meal" to next))
    if (old !in meals || old in slots) return updated
    val affected = activeGoals(date) + goals.filter { it.date > date && !it.removed }
    return updated.reviseGoals(affected.filter { old in it.meals }.map {
        val shares = if (replacement == null) emptyMap() else it.meals.mapKeys { (key, _) -> if (key == old) replacement else key }
        it.copy(meals = shares)
    })
}

internal fun String.goalNumber(): Double? = trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }

internal fun Map<String, String>.splitTarget(total: Double): Map<String, Double>? {
    if (total <= 0 || !total.isFinite()) return null
    val amounts = mapValues { it.value.goalNumber() ?: return null }
    if (amounts.values.sumOf { BigDecimal.valueOf(it) }.compareTo(BigDecimal.valueOf(total)) != 0) return null
    return amounts.mapValues { it.value / total }
}

internal fun Map<String, Double>.displaySplit(total: Double): Map<String, String> {
    val target = BigDecimal.valueOf(total)
    var cumulative = 0.0
    var previous = BigDecimal.ZERO
    return mapValues {
        cumulative += it.value
        val boundary = target.multiply(BigDecimal.valueOf(cumulative)).setScale(4, RoundingMode.HALF_UP)
        val amount = boundary - previous
        previous = boundary
        amount.stripTrailingZeros().toPlainString()
    }
}

internal enum class GoalMode { Energy, Grams, Percent, Estimate }

internal data class Maintenance(val kcal: Double, val age: Int, val activityFactor: Double)

internal fun Diary.maintenance(today: LocalDate): Maintenance? {
    val weight = currentWeight(today.toString())?.value ?: return null
    val height = pref("height").goalNumber()?.takeIf { it > 0 } ?: return null
    val birth = pref("birth").toIntOrNull()?.takeIf { it in 1900..today.year - 18 } ?: return null
    val factor = when (pref("activity")) {
        "Not very active" -> 1.2
        "Lightly active" -> 1.375
        "Active" -> 1.55
        "Very active" -> 1.725
        else -> return null
    }
    val age = today.year - birth
    val resting = 10 * weight + 6.25 * height - 5 * age + (5 - 161) / 2.0
    val kcal = resting * factor
    return if (kcal.isFinite() && kcal > 0) Maintenance(kcal, age, factor) else null
}

internal fun estimateNeedsReview(kcal: Double, weeklyKg: Double) = kcal < 1200 || abs(weeklyKg) > 1

internal fun Nutrients.macroShares(): Nutrients {
    val energy = filterKeys { it in energyPerGram }.mapValues { (key, grams) -> grams * energyPerGram.getValue(key) }
    val total = energy.values.sum()
    return if (total > 0) energy.mapValues { it.value / total } else emptyMap()
}

internal fun macroGoal(mode: GoalMode, energy: Double?, fields: Map<String, String>, weeklyKg: Double?, existing: Nutrients = emptyMap()): Nutrients? {
    val parts = energyPerGram.mapValues { fields[it.key].orEmpty() }
    if (mode == GoalMode.Grams) {
        val grams = parts.mapValues { it.value.goalNumber() ?: return null }
        val kcal = grams.entries.sumOf { (key, amount) -> amount * energyPerGram.getValue(key) }
        return if (kcal > 0 && kcal.isFinite()) grams + ("kcal" to kcal) else null
    }
    if (energy == null || energy <= 0) return null
    val kcal = if (mode == GoalMode.Estimate) energy + (weeklyKg ?: return null) * 7700 / 7 else energy
    if (kcal <= 0 || !kcal.isFinite()) return null
    val ratios = when (mode) {
        GoalMode.Percent -> parts.splitTarget(100.0) ?: return null
        GoalMode.Estimate -> existing.macroShares()
        else -> emptyMap()
    }
    val grams = ratios.mapValues { (key, ratio) -> ratio * kcal / energyPerGram.getValue(key) }
    return grams + ("kcal" to kcal)
}
