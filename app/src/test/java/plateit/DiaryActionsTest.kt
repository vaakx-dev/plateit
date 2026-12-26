package plateit

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class DiaryActionsTest {
    private val today = LocalDate.of(2024, 3, 1)
    private val toast = Food(name = "Toast", nutrients = mapOf("kcal" to 70.0, "protein" to 5.0))
    private val meal = Entry(date = today.toString(), food = toast, amount = 2.0)

    @Test fun savingAndLoggingMealDoesNotFillInMissingNutrients() {
        val quick = Food(name = "Quick add", nutrients = mapOf("kcal" to 90.0))
        val rows = listOf(meal, Entry(food = quick))
        val saved = Diary(entries = rows).saveMeal("Breakfast", rows)
        val food = FoodLibrary(saved, emptyList()).search("Breakfast", "My meals").single()
        val logged = saved.withPortions(listOf(Portion(food, 0.5)), today, "Lunch", today)
        assertEquals(mapOf("kcal" to 115.0), logged.entries.last().nutrients)
        assertEquals(listOf(1.0, 0.5), logged.entries.last().portions().map { it.amount })
    }

    @Test fun importedTotalsCannotBecomeFoodsOrPlans() {
        val rows = listOf(meal, meal.copy(id = id(), food = Food(kind = "aggregate")))
        assertThrows(IllegalArgumentException::class.java) { Diary().saveMeal("Breakfast", rows) }
        TransferMode.entries.forEach { mode ->
            assertThrows(IllegalArgumentException::class.java) { transferEntries(rows, mode, today, today) }
        }
    }

    @Test fun streakEndsTodayAndCountsEachEatenDateOnceAcrossLeapDay() {
        val yesterday = meal.copy(id = id(), date = "2024-02-29")
        val diary = Diary(entries = listOf(yesterday, yesterday.copy(id = id()), meal.copy(planned = true)))
        assertEquals(0, diary.streakThrough(today))
        assertEquals(2, diary.copy(entries = diary.entries + meal.copy(id = id())).streakThrough(today))
    }

    @Test fun confirmationReplacesOnlySelectedDuePlansOnce() {
        val future = meal.copy(id = id(), planned = true, date = today.plusDays(1).toString())
        val other = meal.copy(id = id(), planned = true)
        val diary = Diary(entries = listOf(meal.copy(planned = true), other, future))
        val selected = setOf(meal.id, future.id)
        assertEquals(diary, diary.confirmPlans(today.plusDays(1), today, selected))
        val confirmed = diary.confirmPlans(today, today, selected)
        assertEquals(listOf(meal, other, future), confirmed.entries)
        assertEquals(confirmed, confirmed.confirmPlans(today, today, selected))
    }

    @Test fun copyWarnsOnMatchingDestinationAndMoveDoesNotCountItsOwnSource() {
        val rows = listOf(meal)
        val diary = Diary(entries = rows)
        val duplicate = transferEntries(rows, TransferMode.Copy, today, today)
        assertTrue(duplicate.hasDuplicates(diary))
        assertNotEquals(meal.id, duplicate.rows.single().id)
        val move = transferEntries(rows, TransferMode.Move, today, today)
        assertFalse(move.hasDuplicates(diary))
        val future = transferEntries(rows, TransferMode.Move, today.plusDays(1), today, "Dinner")
        assertEquals(meal.copy(meal = "Dinner", date = "2024-03-02", planned = true), future.applyTo(diary).entries.single())
        val past = transferEntries(future.rows, TransferMode.Copy, today.minusDays(1), today)
        assertTrue(past.rows.single().planned)
    }
}
