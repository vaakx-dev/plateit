package plateit

import java.time.LocalDate

fun streak(data: Diary): Int = data.streakThrough(LocalDate.now())

internal fun Diary.streakThrough(today: LocalDate): Int {
    val logged = entries.asSequence().filterNot { it.planned }.map { it.date }.toHashSet()
    var count = 0
    while (today.minusDays(count.toLong()).toString() in logged) count++
    return count
}

fun Diary.targets(date: String): Nutrients {
    val base = goal(date).nutrients
    if (pref("exercise") != "true" || "kcal" !in base) return base
    val exercise = readings.sumOf { if (it.date == date && it.kind == "exercise") it.value else 0.0 }
    return base + ("kcal" to base.getValue("kcal") + exercise)
}

fun Entry.portions(): List<Portion> = if (food.ingredients.isEmpty()) listOf(Portion(food, amount))
    else food.ingredients.map { it.copy(amount = amount * it.amount / food.servings) }

internal fun Diary.saveMeal(name: String, rows: List<Entry>): Diary {
    require(name.isNotBlank() && rows.isNotEmpty() && rows.none { it.food.kind == "aggregate" })
    val portions = rows.flatMap { it.portions() }
    val meal = Food(name = name.trim(), kind = "meal", ingredients = portions,
        nutrients = portions.batch())
    return copy(foods = foods + meal)
}

internal fun Diary.confirmPlans(date: LocalDate, today: LocalDate, ids: Set<String>): Diary {
    if (date > today) return this
    return copy(entries = entries.map {
        if (it.date == date.toString() && it.planned && it.id in ids) it.copy(planned = false) else it
    })
}

internal enum class TransferMode { Copy, Move, Plan }

internal data class DiaryTransfer(val rows: List<Entry>, val removed: Set<String>) {
    fun hasDuplicates(data: Diary): Boolean {
        val targets = rows.groupBy { it.date to it.meal }
        return data.entries.any { existing ->
            existing.id !in removed && targets[existing.date to existing.meal]?.any {
                it.food.id == existing.food.id || it.food.name.equals(existing.food.name, true)
            } == true
        }
    }

    fun applyTo(data: Diary): Diary = data.copy(entries = data.entries.filterNot { it.id in removed } + rows)
}

internal fun transferEntries(
    source: List<Entry>, mode: TransferMode, destination: LocalDate, today: LocalDate, meal: String? = null
): DiaryTransfer {
    require(source.isNotEmpty() && source.none { it.food.kind == "aggregate" })
    val moving = mode == TransferMode.Move
    val first = LocalDate.parse(source.minOf { it.date })
    val rows = source.map { row ->
        val day = destination.plusDays(LocalDate.parse(row.date).toEpochDay() - first.toEpochDay())
        val planned = mode == TransferMode.Plan || day > today || row.planned
        val slot = meal ?: row.meal
        if (moving) row.copy(date = day.toString(), meal = slot, planned = planned)
        else Entry(date = day.toString(), meal = slot, food = row.food, amount = row.amount, planned = planned)
    }
    return DiaryTransfer(rows, if (moving) source.mapTo(mutableSetOf()) { it.id } else emptySet())
}
