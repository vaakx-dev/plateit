package plateit

import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.Locale

fun id() = UUID.randomUUID().toString()
fun Double.fmt(decimals: Int = 1) = String.format(Locale.US, "%.${decimals}f", this).let { if (decimals == 0) it else it.trimEnd('0').trimEnd('.') }.let { if (it == "-0") "0" else it }

// Nutrients per serving. Keys: kcal, carbs, fat, protein, fibre, sugar, sodium etc.
typealias Nutrients = Map<String, Double>
fun Nutrients.scaled(count: Double) = mapValues { it.value * count }
fun Iterable<Nutrients>.total(): Nutrients = buildMap { for (row in this@total) for ((key, amount) in row) put(key, (get(key) ?: 0.0) + amount) }

data class Food(
    val id: String = id(), val name: String = "", val kind: String = "food",
    val nutrients: Nutrients = emptyMap(), val serving: String = "serving",
    val grams: Double? = null, val ml: Double? = null, val source: String = "Personal",
    val barcode: String = "", val favourite: Boolean = false, val archived: Boolean = false,
    val ingredients: List<Portion> = emptyList(), val servings: Double = 1.0,
    val cookedGrams: Double? = null, val directions: String = ""
)
data class Portion(val food: Food = Food(), val amount: Double = 1.0)
data class Entry(
    val id: String = id(), val date: String = LocalDate.now().toString(), val meal: String = "Breakfast",
    val food: Food = Food(), val amount: Double = 1.0, val planned: Boolean = false,
    val batch: String = "", val timestamp: Long = System.currentTimeMillis(), val zone: String = ZoneId.systemDefault().id
) { val nutrients get() = food.nutrients.scaled(amount) }

data class Goal(val date: String = LocalDate.now().toString(), val weekday: Int = 0,
    val nutrients: Nutrients = emptyMap(), val meals: Map<String, Double> = emptyMap(), val removed: Boolean = false)

// kind: weight (kg), waist/hips/neck (cm), steps, exercise (kcal), water (ml), glucose, sleep (hours), fast (hours), routine.
data class Reading(val id: String = id(), val date: String = LocalDate.now().toString(), val kind: String = "weight",
    val value: Double = 0.0, val name: String = "", val minutes: Int = 0, val time: String = "",
    val source: String = "Manual", val batch: String = "", val unit: String = "")

data class Diary(
    val version: Int = 1, val started: Boolean = false, val example: Boolean = false,
    val foods: List<Food> = emptyList(), val entries: List<Entry> = emptyList(),
    val readings: List<Reading> = emptyList(), val goals: List<Goal> = emptyList(),
    val meals: List<String> = listOf("Breakfast", "Lunch", "Dinner", "Snacks", "Other"),
    val notes: Map<String, String> = emptyMap(), val complete: Set<String> = emptySet(),
    val prefs: Map<String, String> = emptyMap()
) {
    fun pref(key: String, default: String = "") = prefs[key] ?: default
    fun goal(date: String): Goal {
        val weekday = LocalDate.parse(date).dayOfWeek.value
        return scheduled(date, weekday) ?: scheduled(date, 0) ?: Goal(date)
    }
    fun energy(kcal: Double): String = if (pref("energy") == "kJ") "${(kcal * 4.184).fmt(0)} kJ" else "${kcal.fmt(0)} kcal"
}
