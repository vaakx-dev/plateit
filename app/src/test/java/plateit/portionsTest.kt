package plateit

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class PortionsTest {
    private val day = LocalDate.of(2025, 6, 1)
    private val oats = Food(name = "Rolled oats", grams = 100.0, nutrients = mapOf("kcal" to 400.0, "protein" to 10.0))
    private val drink = Food(name = "Oat drink", ml = 250.0, nutrients = mapOf("kcal" to 100.0))

    @Test fun yieldChangesConcentrationWithoutChangingHistory() {
        val ingredients = listOf(Portion(oats, 5.0), Portion(drink, 4.0))
        val batch = ingredients.batch()
        assertEquals(mapOf("kcal" to 2400.0), batch)
        val recipe = Food(name = "Porridge", kind = "recipe", ingredients = ingredients, nutrients = batch.scaled(0.25), servings = 4.0, cookedGrams = 1200.0)
        val amount = Quantity("300", "g")
        val diary = Diary(foods = listOf(recipe)).withPortions(listOf(amount.portion(recipe)!!), day, "Lunch", day)
        val cooked = recipe.copy(cookedGrams = 1000.0)
        val next = diary.withPortions(listOf(amount.portion(cooked)!!), day, "Dinner", day)
        assertEquals(listOf(600.0, 720.0), next.entries.map { it.nutrients["kcal"] })
        assertEquals(1200.0, next.foods.single().cookedGrams)
        assertEquals(listOf(1200.0, 1000.0), next.entries.map { it.food.cookedGrams })
    }

    @Test fun reviewUsesOnlyKnownConversionsAndPlansAllSelectionsTogether() {
        assertNull(Quantity("100", "mL").portion(oats))
        assertNull(Quantity("100", "g").portion(drink))
        listOf("0", "-1", "NaN", "1e400", "1e308", "").forEach { assertNull(Quantity(it).portion(oats)) }
        val portions = listOf(Quantity("50", "g").portion(oats)!!, Quantity("125", "mL").portion(drink)!!)
        val plan = Diary().withPortions(portions, day.plusDays(1), "Breakfast", day)
        assertEquals(listOf(200.0, 50.0), plan.entries.map { it.nutrients["kcal"] })
        assertTrue(plan.entries.all { it.planned && it.date == "2025-06-02" && it.meal == "Breakfast" })
        assertEquals(2, plan.entries.map { it.id }.distinct().size)
    }

    @Test fun searchRespectsHistorySettingsAndPrivateUpdates() {
        val entries = listOf(Entry(food = drink, timestamp = 8, amount = 0.5), Entry(food = oats, timestamp = 3), Entry(food = oats, timestamp = 5, amount = 2.0))
        val current = oats.copy(name = "Organic rolled oats", barcode = "00123456")
        val diary = Diary(foods = listOf(current), entries = entries)
        val recent = FoodLibrary(diary, emptyList())
        assertEquals(listOf(drink, current), recent.search("oat"))
        assertEquals(current, recent.search(" oats   organic ", "My foods").single())
        assertEquals(current, recent.search("00123456").single())
        assertEquals(2.0, recent.amount(current), 0.0)
        val frequent = FoodLibrary(diary.copy(prefs = mapOf("sort" to "Frequent", "portion" to "One")), emptyList())
        assertEquals(current, frequent.search("").first())
        assertEquals(1.0, frequent.amount(current), 0.0)
        val archived = FoodLibrary(diary.copy(foods = listOf(current.copy(archived = true))), emptyList())
        assertEquals(listOf(drink), archived.search("oat"))
    }
}
