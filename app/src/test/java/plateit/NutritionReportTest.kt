package plateit

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class NutritionReportTest {
    @Test fun sevenDayTrendUsesOnlyMeasuredDatesIncludingEarlierHistory() {
        val diary = Diary(readings = listOf(
            Reading(date = "2024-03-01", value = 71.0),
            Reading(date = "2024-02-24", value = 73.0, source = "Import"),
            Reading(date = "2024-02-23", value = 78.0),
            Reading(date = "2024-02-29", kind = "waist", value = 82.0),
            Reading(date = "2024-03-08", value = 70.0)
        ))
        val samples = diary.weightHistory()
        assertEquals(listOf("2024-02-23", "2024-02-24", "2024-03-01", "2024-03-08"), samples.map { it.reading.date })
        assertEquals(listOf(null, 75.5, 72.0, null), samples.map { it.mean })
    }

    @Test fun intakeExcludesPlansAndMissingDaysButKeepsUnknownNutrientsDistinctFromZero() {
        val day = LocalDate.of(2024, 2, 24)
        val entry = Entry(date = day.toString(), food = Food(nutrients = mapOf("kcal" to 100.0, "protein" to 4.0, "fat" to 0.0)))
        val quick = entry.copy(id = "quick", food = Food(nutrients = mapOf("kcal" to 50.0)))
        val secondDay = entry.copy(id = "second", date = "2024-03-01", amount = 2.0)
        val diary = Diary(entries = listOf(entry, quick, secondDay, entry.copy(planned = true), entry.copy(date = "2024-03-02")))
        val rows = diary.consumed(day, day.plusDays(6))
        assertEquals(175.0, WeeklyIntake(rows).average!!, 0.0)
        val intake = Consumption(rows)
        assertNull(intake.complete("protein"))
        assertEquals(1, intake.unknown("protein"))
        assertEquals(12.0, intake.totals.getValue("protein"), 0.0)
        assertEquals(listOf(secondDay to 8.0, entry to 4.0), intake.contributors("protein"))
        assertEquals(0.0, Consumption(listOf(entry)).complete("fat")!!, 0.0)
    }

    @Test fun changeStartsAtTheFirstApplicableWeightNotAnEarlierReading() {
        val first = Reading(date = "2025-02-01", value = 82.0)
        val diary = Diary(readings = listOf(first))
        val baseline = diary.weightProgress("2025-02-05")
        assertEquals(first.date, baseline.startDate)
        assertEquals(82.0, baseline.starting)
        assertNull(baseline.change)
        val configured = diary.copy(prefs = mapOf("startDate" to "2025-02-03", "startWeight" to "80"))
        val progress = configured.weightProgress("2025-02-05")
        assertEquals("2025-02-03", progress.startDate)
        assertEquals(80.0, progress.starting)
        assertNull(progress.change)
        val later = configured.copy(readings = listOf(first, Reading(date = "2025-02-06", value = 79.5)))
        assertNull(later.weightProgress("2025-02-05").change)
        assertEquals(-0.5, later.weightProgress("2025-02-07").change)
        val measured = later.copy(prefs = configured.prefs - "startWeight").weightProgress("2025-02-07")
        assertEquals(79.5, measured.starting)
        assertNull(measured.change)
    }

    @Test fun sameDayMeasurementsUseTimeAndRoundedChangesNeverShowNegativeZero() {
        val early = Reading(date = "2025-02-03", time = "07:05", value = 80.0)
        val late = Reading(date = "2025-02-03", time = "17:30", value = 79.999)
        val diary = Diary(readings = listOf(late, early))
        assertEquals(listOf(early, late), diary.weightHistory().map { it.reading })
        val progress = diary.weightProgress("2025-02-04")
        assertEquals(late, progress.current)
        assertEquals(-0.001, progress.change!!, 1e-10)
        for (unit in listOf("kg", "lb")) {
            val data = diary.copy(prefs = mapOf("weight" to unit))
            assertEquals(data.weight(0.0), data.weight(progress.change))
            assertTrue(data.weight(-0.1).startsWith("-"))
        }
    }

    @Test fun weeklyComparisonUsesLoggedDaysAndIdentifiesIncompleteDaysOnEitherSide() {
        fun food(day: Int, kcal: Double?) = Entry(date = LocalDate.of(2025, 2, day).toString(),
            food = Food(nutrients = kcal?.let { mapOf("kcal" to it) }.orEmpty()))
        val previous = WeeklyIntake(listOf(food(4, 800.0), food(4, 1200.0), food(8, 1700.0)))
        val rows = listOf(food(10, 2200.0), food(12, 1400.0), food(15, 1650.0))
        val current = WeeklyIntake(rows)
        assertFalse(previous.insufficient)
        assertFalse(current.insufficient)
        assertEquals(-100.0, current.changeFrom(previous))
        val incomplete = WeeklyIntake(rows + listOf(food(15, null), food(10, null), food(10, null)))
        assertEquals(listOf("2025-02-10", "2025-02-15"), incomplete.missing)
        assertEquals(1400.0, incomplete.days["2025-02-12"])
        assertNull(incomplete.average)
        assertNull(incomplete.changeFrom(previous))
        assertNull(current.changeFrom(incomplete))
        val empty = WeeklyIntake(emptyList())
        val oneDay = WeeklyIntake(listOf(food(4, 1200.0), food(4, 0.0)))
        assertTrue(empty.insufficient)
        assertNull(empty.changeFrom(previous))
        assertTrue(oneDay.insufficient)
        assertEquals(1200.0, oneDay.average)
    }

    @Test fun reportingWeekDefaultsToMondayEvenWithAnEmptyPreference() {
        val sunday = LocalDate.of(2025, 1, 5)
        for (prefs in listOf(emptyMap(), mapOf("week" to ""), mapOf("week" to "Monday"))) {
            assertEquals(LocalDate.of(2024, 12, 30), Diary(prefs = prefs).weekStart(sunday))
        }
        assertEquals(sunday, Diary(prefs = mapOf("week" to "Sunday")).weekStart(sunday))
    }

    @Test fun mealSlicesFollowConfiguredSlotsAndKeepHistoricalMealsAndUnknownEnergy() {
        val diary = Diary(meals = listOf("Brunch", "Snack", "Dinner", "Other"))
        val dinner = Entry(meal = "Dinner", food = Food(nutrients = mapOf("kcal" to 420.0)))
        val brunch = dinner.copy(meal = "Brunch", amount = 0.5)
        val history = dinner.copy(meal = "Lunch")
        val slices = diary.mealEnergy(listOf(dinner, history, brunch, dinner.copy(food = Food())))
        assertEquals(listOf("Brunch", "Dinner", "Lunch"), slices.map { it.name })
        assertEquals(listOf(210.0, null, 420.0), slices.map { it.kcal })
        assertEquals(slices.size, slices.distinctBy { it.slot }.size)
        assertEquals(diary.mealEnergy(listOf(dinner)).single().slot, slices[1].slot)
    }

    @Test fun splitUsesEnergyAndAllocatesTheFinalPercentOnlyForKnownNonzeroTotals() {
        val grams = mapOf("carbs" to 9.0, "fat" to 4.0, "protein" to 9.0)
        assertEquals(listOf(34, 33, 33), grams.split())
        assertTrue((grams - "fat").split().isEmpty())
        assertTrue(grams.scaled(0.0).split().isEmpty())
    }
}
