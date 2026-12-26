package plateit

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class PlannerTest {
    private val monday = LocalDate.of(2024, 12, 30)
    private val sunday = LocalDate.of(2025, 1, 5)
    private val oats = Food(name = "Oats", nutrients = mapOf("kcal" to 100.0, "carbs" to 15.0, "protein" to 5.0))

    @Test fun weekCrossesYearBoundaryAndDefaultsToMondayEvenOnSunday() {
        val days = weekDays(sunday, "")
        assertEquals(monday, days.first())
        assertEquals(sunday, days.last())
        assertEquals(7, days.distinct().size)
        assertEquals(days, weekDays(LocalDate.of(2025, 1, 1)))
        assertEquals(sunday, weekDays(sunday, "Sunday").first())
    }

    @Test fun missingValuesOnlyInvalidateAffectedTotals() {
        val eaten = Entry(date = monday.toString(), food = oats, amount = 2.0)
        val planned = Entry(date = monday.toString(), planned = true, amount = 0.5,
            food = Food(name = "Milk", nutrients = mapOf("kcal" to 80.0, "protein" to 4.0, "fat" to 0.0)))
        val diary = Diary(entries = listOf(eaten, planned, planned.copy(date = sunday.toString())))
        val day = dayProjection(diary, monday)
        assertEquals(1, day.plannedCount)
        assertEquals(200.0, day.eaten["kcal"])
        assertEquals(40.0, day.planned["kcal"])
        assertEquals(0.0, day.planned["fat"])
        assertEquals(30.0, day.eaten["carbs"])
        assertEquals(mapOf("kcal" to 240.0, "protein" to 12.0), day.projected)
        val incomplete = dayProjection(diary.copy(entries = diary.entries + Entry(date = monday.toString(), food = Food(name = "Soup"))), monday)
        assertNull(incomplete.eaten["kcal"])
        assertNull(incomplete.projected["kcal"])
        assertEquals(day.planned, incomplete.planned)
        assertEquals(day.planned, dayProjection(diary, sunday).projected)
        assertTrue(dayProjection(diary, monday.plusDays(1)).projected.isEmpty())
    }

    @Test fun copyPreservesWeekdayAndPortionsAndSkipsAggregatesAndDuplicates() {
        val next = monday.plusWeeks(1)
        val tuesday = Entry(date = monday.plusDays(1).toString(), food = oats, amount = 1.5)
        val planned = Entry(date = sunday.toString(), meal = "Dinner", food = oats, planned = true)
        val imported = Entry(date = monday.toString(), food = Food(name = "Meal total", kind = "aggregate"))
        val existing = tuesday.copy(id = id(), date = next.plusDays(1).toString())
        val diary = Diary(entries = listOf(tuesday, planned, imported, existing))
        val copied = copyWeekAsPlans(diary, monday, next).checked()
        val added = (copied.entries - diary.entries.toSet()).single()
        assertEquals("2025-01-12", added.date)
        assertEquals("Dinner", added.meal)
        assertEquals(oats, added.food)
        assertTrue(added.planned)
        assertNotEquals(planned.id, added.id)
        assertEquals(copied, copyWeekAsPlans(copied, monday, next))
        val withoutExisting = copyWeekAsPlans(Diary(entries = listOf(tuesday)), monday, next)
        assertEquals("2025-01-07", withoutExisting.entries.last().date)
        assertEquals(1.5, withoutExisting.entries.last().amount, 0.0)
    }

    @Test fun confirmingPlansChangesOnlyTheSelectedDayOnceItArrives() {
        val first = Entry(date = monday.toString(), food = oats, planned = true)
        val second = first.copy(id = id(), meal = "Lunch")
        val later = first.copy(id = id(), date = sunday.toString())
        val diary = Diary(entries = listOf(first, second, later))
        assertEquals(diary, confirmDayPlans(diary, sunday, monday))
        val confirmed = confirmDayPlans(diary, monday, monday)
        assertEquals(listOf(first.copy(planned = false), second.copy(planned = false), later), confirmed.entries)
        assertEquals(confirmed, confirmDayPlans(diary, monday, sunday))
        assertEquals(confirmed, confirmDayPlans(confirmed, monday, sunday))
    }
}
