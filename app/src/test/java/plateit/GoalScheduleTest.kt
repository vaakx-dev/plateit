package plateit

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class GoalScheduleTest {
    @Test fun customMondayFallsBackWithoutRewritingPreviousWeeks() {
        val defaults = Goal("2025-01-01", nutrients = mapOf("kcal" to 1800.0))
        val monday = Goal("2025-01-01", 1, mapOf("kcal" to 2200.0))
        val data = Diary(goals = listOf(defaults, monday))
            .allocate("2025-01-06", mapOf("Breakfast" to 0.25, "Other" to 0.75))
            .reviseGoals(listOf(Goal("2025-01-13", 1, removed = true)))
        fun breakfast(date: String): Double {
            val goal = data.goal(date)
            return goal.nutrients.getValue("kcal") * goal.meals.getValue("Breakfast")
        }
        assertTrue(data.goal("2025-01-05").meals.isEmpty())
        assertEquals(550.0, breakfast("2025-01-06"), 0.0)
        assertEquals(450.0, breakfast("2025-01-07"), 0.0)
        assertEquals(450.0, breakfast("2025-01-13"), 0.0)
    }

    @Test fun renameAndArchiveCarryThroughFutureGoalsOnly() {
        val first = Goal("2025-01-01", nutrients = mapOf("kcal" to 1800.0), meals = mapOf("Breakfast" to 1.0))
        val data = Diary(goals = listOf(first, first.copy(date = "2025-04-15")))
            .changeMeals("2025-03-01", listOf("Brunch", "Other"), "Breakfast", "Brunch")
        assertEquals("Brunch", data.pref("meal"))
        assertEquals(1.0, data.goal("2025-04-16").meals["Brunch"])
        val archived = data.changeMeals("2025-04-01", listOf("Other"), "Brunch", null)
        assertEquals(1.0, archived.goal("2025-01-01").meals["Breakfast"])
        assertEquals(1.0, archived.goal("2025-03-31").meals["Brunch"])
        assertTrue(archived.goal("2025-04-16").meals.isEmpty())
        assertEquals("Other", archived.pref("meal"))
    }

    @Test fun energyFromGramsAndPercentagesAgreesAndMissingIsNotZero() {
        val ratio = mapOf("carbs" to "50", "fat" to "30", "protein" to "20")
        val grams = mapOf("carbs" to "225", "fat" to "60", "protein" to "90")
        val expected = mapOf("carbs" to 225.0, "fat" to 60.0, "protein" to 90.0, "kcal" to 1800.0)
        assertEquals(expected, macroGoal(GoalMode.Percent, 1800.0, ratio, null))
        assertEquals(expected, macroGoal(GoalMode.Grams, null, grams, null))
        assertNull(macroGoal(GoalMode.Grams, null, mapOf("protein" to "80"), null))
        for (key in grams.keys) assertNull(macroGoal(GoalMode.Grams, null, grams + (key to "  "), null))
        val protein = macroGoal(GoalMode.Grams, null, mapOf("carbs" to "0", "fat" to "0", "protein" to "80"), null)!!
        assertEquals(320.0, protein["kcal"])
        assertEquals(protein, macroGoal(GoalMode.Percent, 320.0, protein.macroShares().displaySplit(100.0), null))
        assertNull(macroGoal(GoalMode.Percent, 1800.0, ratio + ("fat" to "29.9999"), null))
        assertNull(macroGoal(GoalMode.Grams, null, grams + ("carbs" to "NaN"), null))
        assertEquals(1450.0, macroGoal(GoalMode.Estimate, 2000.0, emptyMap(), -0.5)?.get("kcal"))
    }

    @Test fun micronutrientsFollowOverridesUntilTheNextExplicitChange() {
        val daily = Goal("2025-01-01", nutrients = mapOf("kcal" to 2100.0, "sodium" to 2000.0))
        val custom = Goal("2025-02-01", 1, mapOf("kcal" to 2400.0, "sodium" to 2000.0))
        val future = Goal("2025-03-01", nutrients = mapOf("kcal" to 1800.0, "sodium" to 1700.0))
        val changed = Diary(goals = listOf(daily, custom, future))
            .nutrientGoals("2025-01-14", setOf("sodium", "fibre"), mapOf("fibre" to 30.0))
        assertEquals(2000.0, changed.goal("2025-01-13").nutrients["sodium"])
        assertEquals(mapOf("kcal" to 2400.0, "fibre" to 30.0), changed.goal("2025-02-03").nutrients)
        assertEquals(future.nutrients, changed.goal("2025-03-02").nutrients)
    }

    @Test fun blankNutrientsLeaveTrackingAloneButClearAnExistingTarget() {
        val diary = Diary()
        val keys = setOf("saturated")
        assertSame(diary, diary.nutrientGoals("2025-01-01", keys, emptyMap()))
        val started = diary.nutrientGoals("2025-01-01", keys, mapOf("saturated" to 0.0))
        val cleared = started.nutrientGoals("2025-01-03", keys, emptyMap())
        assertEquals(0.0, cleared.goal("2025-01-02").nutrients["saturated"])
        assertNull(cleared.scheduled("2025-01-03", 0))
    }

    @Test fun backdatingNeverCrossesTrackingWithoutTargets() {
        val first = Goal("2025-01-01", nutrients = mapOf("kcal" to 1800.0))
        val stop = Goal("2025-03-01", removed = true)
        val restart = first.copy(date = "2025-04-01")
        val diary = Diary(goals = listOf(first, restart, stop))
            .allocate("2025-02-01", mapOf("Other" to 1.0))
            .nutrientGoals("2025-02-02", setOf("fibre"), mapOf("fibre" to 28.0))
            .macroGoals("2025-01-15", 0, mapOf("kcal" to 2000.0))
        assertEquals(mapOf("kcal" to 2000.0, "fibre" to 28.0), diary.goal("2025-02-20").nutrients)
        assertEquals(mapOf("Other" to 1.0), diary.goal("2025-02-20").meals)
        assertNull(diary.scheduled("2025-03-15", 0))
        assertEquals(restart, diary.goal("2025-04-07"))
    }

    @Test fun backdatedMacrosFollowSnapshotsButStopAtAChangedSplitEvenWithTheSameCalories() {
        val daily = Goal("2025-01-01", nutrients = mapOf("kcal" to 1800.0))
        val monday = daily.copy(weekday = 1)
        val later = daily.copy(date = "2025-03-01", nutrients = mapOf("kcal" to 1800.0, "carbs" to 225.0, "fat" to 60.0, "protein" to 90.0))
        val diary = Diary(goals = listOf(daily, monday, later))
            .nutrientGoals("2025-02-01", setOf("fibre"), mapOf("fibre" to 30.0))
            .allocate("2025-02-10", mapOf("Breakfast" to 1.0))
            .changeMeals("2025-02-15", listOf("Brunch", "Other"), "Breakfast", "Brunch")
        val changed = diary.macroGoals("2025-01-10", 0, mapOf("kcal" to 2100.0))
        assertEquals(daily, changed.goal("2025-01-09"))
        assertEquals(2100.0, changed.goal("2025-02-02").nutrients["kcal"])
        assertEquals(1.0, changed.goal("2025-02-11").meals["Breakfast"])
        assertEquals(mapOf("kcal" to 2100.0, "fibre" to 30.0), changed.goal("2025-02-20").nutrients)
        assertEquals(1.0, changed.goal("2025-02-20").meals["Brunch"])
        assertEquals(1800.0, changed.goal("2025-02-24").nutrients["kcal"])
        assertEquals(diary.goal("2025-03-04"), changed.goal("2025-03-04"))
    }

    @Test fun backdatedEnergyCanStartBeforeTheFirstNutrientOnlySnapshot() {
        val diary = Diary().nutrientGoals("2025-02-01", setOf("fibre"), mapOf("fibre" to 30.0))
            .macroGoals("2025-01-01", 0, mapOf("kcal" to 1900.0))
        assertEquals(mapOf("kcal" to 1900.0), diary.goal("2025-01-10").nutrients)
        assertEquals(mapOf("kcal" to 1900.0, "fibre" to 30.0), diary.goal("2025-02-10").nutrients)
    }

    @Test fun mealEditorUsesTheSpecificDayThenDefaultThenAnotherActiveDayWithEnergy() {
        val date = "2025-01-06"
        val monday = Goal(date, 1, mapOf("fibre" to 25.0))
        val tuesday = Goal(date, 2, mapOf("kcal" to 1800.0))
        val diary = Diary(goals = listOf(monday, tuesday))
        assertEquals(tuesday, diary.mealSchedule(date))
        val daily = Goal(date, nutrients = mapOf("kcal" to 2000.0))
        val changed = diary.reviseGoals(listOf(daily)).allocate(date, mapOf("Other" to 1.0))
        assertEquals(0, changed.mealSchedule(date)?.weekday)
        assertEquals(2, changed.mealSchedule("2025-01-07")?.weekday)
        assertEquals(monday, changed.goal(date))
        assertEquals(1.0, changed.goal("2025-01-07").meals["Other"])
        assertEquals(1.0, changed.goal("2025-01-08").meals["Other"])
        assertNull(diary.mealSchedule("2025-01-05"))
    }

    @Test fun profileEstimateRequiresAdultInputsAndUsesTheLatestApplicableWeight() {
        val today = LocalDate.of(2025, 8, 3)
        val prefs = mapOf("height" to "176", "birth" to "1995", "activity" to "Active")
        val diary = Diary(prefs = prefs, readings = listOf(
            Reading(date = "2025-08-03", time = "17:00", value = 70.0),
            Reading(date = "2025-08-03", time = "08:00", value = 72.0),
            Reading(date = "2025-08-04", value = 75.0)
        ))
        assertEquals(2436.6, diary.maintenance(today)!!.kcal, 1e-8)
        for (key in prefs.keys) assertNull(diary.copy(prefs = prefs - key).maintenance(today))
        assertNull(diary.copy(readings = emptyList()).maintenance(today))
        assertNull(diary.copy(prefs = prefs + ("birth" to "2011")).maintenance(today))
    }

    @Test fun manualMaintenanceUsesTheSavedSplitAndFlagsLowOrRapidChanges() {
        val existing = mapOf("kcal" to 1800.0, "carbs" to 225.0, "fat" to 60.0, "protein" to 90.0, "sodium" to 1000.0)
        val estimate = macroGoal(GoalMode.Estimate, 2800.0, emptyMap(), -0.5, existing)!!
        assertEquals(mapOf("kcal" to 2250.0, "carbs" to 281.25, "fat" to 75.0, "protein" to 112.5), estimate)
        assertNull(macroGoal(GoalMode.Estimate, 2800.0, emptyMap(), null, existing))
        assertFalse(estimateNeedsReview(1200.0, -1.0))
        assertTrue(estimateNeedsReview(1199.9, 0.0))
        assertTrue(estimateNeedsReview(2000.0, -1.01))
        assertTrue(estimateNeedsReview(3200.0, 1.01))
    }

    @Test fun untouchedPoundsRetainExactStoredKilogramsIncludingWeeklyRate() {
        val diary = Diary(prefs = mapOf("weight" to "lb"))
        for (kg in listOf(73.12345, 67.45678, 0.45678)) {
            val input = diary.weightInput(kg)
            assertEquals(kg, diary.editedWeight(input, kg)!!, 0.0)
            assertNull(diary.editedWeight("", kg))
            assertEquals(45.359237, diary.editedWeight("100", kg)!!, 1e-8)
        }
    }

    @Test fun roundedMealAmountsReopenWithExactTotal() {
        val shares = listOf("Breakfast", "Dinner", "Other").associateWith { 1.0 / 3 }
        val fields = shares.displaySplit(1850.0)
        assertNotNull(fields.splitTarget(1850.0))
        assertNull((fields + ("Other" to "")).splitTarget(1850.0))
        assertNull((fields + ("Other" to "-1")).splitTarget(1850.0))
        assertNull((fields + ("Other" to "616.6669")).splitTarget(1850.0))
    }
}
