package plateit

import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.*
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Mass
import androidx.health.connect.client.units.Volume
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class HealthConnectTest {
    private val start = Instant.parse("2025-04-08T15:30:00Z")
    private val end = start.plusSeconds(42 * 60)
    private val offset = ZoneOffset.ofHours(10)
    private val day = LocalDate.parse("2025-04-09")
    private val metadata = Metadata.manualEntryWithId("record-id")

    @Test fun weightAndWaterUseDiaryUnitsAndRecordedLocalTime() {
        val weight = WeightRecord(start, offset, Mass.grams(72450.0), metadata).healthReading(ZoneOffset.UTC)!!
        assertEquals(72.45, weight.value, 0.00001)
        assertEquals("kg", weight.unit)
        assertEquals("2025-04-09", weight.date)
        assertEquals("01:30", weight.time)
        val water = HydrationRecord(start, null, end, null, Volume.liters(0.375), metadata).healthReading(offset)!!
        assertEquals(375.0, water.value, 0.0)
        assertEquals("mL", water.unit)
        assertEquals(weight.date, water.date)
        assertNull(WeightRecord(start, offset, Mass.kilograms(0.0), metadata).healthReading(offset))
    }

    @Test fun sleepUsesElapsedHoursOnWakeDateAndCapsLongSessions() {
        fun sleep(seconds: Long) = SleepSessionRecord(start, null, start.plusSeconds(seconds), null, metadata)
            .healthReading(ZoneOffset.UTC)!!
        val overnight = sleep(9 * 3600 + 1800)
        assertEquals(9.5, overnight.value, 0.0)
        assertEquals("2025-04-09", overnight.date)
        assertEquals(24.0, sleep(27 * 3600).value, 0.0)
    }

    @Test fun exerciseOnlyCreditsMeasuredActiveCalories() {
        val session = ExerciseSessionRecord(start, offset, end, offset, metadata,
            ExerciseSessionRecord.EXERCISE_TYPE_WALKING, title = "Morning walk")
        val exercise = session.healthReading(offset, Energy.kilocalories(157.5))!!
        assertEquals("Morning walk", exercise.name)
        assertEquals(42, exercise.minutes)
        assertEquals(157.5, exercise.value, 0.0)
        assertEquals(0.0, session.healthReading(offset, null)!!.value, 0.0)
    }

    @Test fun oneProviderTotalPerDaySurvivesRepeatedImportsAndCorrections() {
        val steps = dailySteps(day, 4350, listOf("watch.example", "phone.example"))
        val nextDay = dailySteps(day.plusDays(1), 720, listOf("phone.example"))
        val first = Diary().previewHealth(listOf(steps, steps, nextDay), emptyList())
        assertEquals(2, first.added)
        assertEquals(1, first.duplicates)
        assertEquals("Health Connect · phone.example, watch.example", steps.source)
        val update = dailySteps(day, 5010, listOf("phone.example"))
        val local = first.diary.copy(prefs = mapOf("hcPriority" to "Keep plateit"))
        val kept = local.previewHealth(listOf(update, nextDay), emptyList())
        assertEquals(1, kept.conflicts)
        assertEquals(1, kept.duplicates)
        assertEquals(local, kept.diary)
        val remote = local.copy(prefs = mapOf("hcPriority" to "Health Connect"))
        val replaced = remote.previewHealth(listOf(update), emptyList())
        assertEquals(1, replaced.conflicts)
        assertEquals(5010.0, replaced.diary.readings.single { it.date == day.toString() }.value, 0.0)
        assertTrue(nextDay in replaced.diary.readings)
    }

    @Test fun aDailyStepTotalReplacesAllOverlappingLocalRowsTogether() {
        val first = Reading(kind = "steps", date = day.toString(), value = 1200.0)
        val second = first.copy(id = id(), value = 800.0)
        val diary = Diary(readings = listOf(first, second), prefs = mapOf("hcPriority" to "Health Connect"))
        val total = dailySteps(day, 1200, listOf("watch.example"))
        val preview = diary.previewHealth(listOf(total), emptyList())
        assertEquals(1, preview.conflicts)
        assertEquals(listOf(total), preview.diary.readings)
    }

    @Test fun untimedManualWeightConflictsButDistinctTimesDoNot() {
        val imported = WeightRecord(start, offset, Mass.kilograms(76.0), metadata).healthReading(offset)!!
        val manual = Reading(date = imported.date, value = 74.0)
        val later = manual.copy(id = id(), time = "12:30")
        val local = Diary(readings = listOf(manual, later))
        val preview = local.previewHealth(listOf(imported), emptyList())
        assertEquals(local, preview.diary)
        val remote = local.copy(prefs = mapOf("hcPriority" to "Health Connect"))
        val result = remote.previewHealth(listOf(imported), emptyList())
        assertEquals(setOf(later, imported), result.diary.readings.toSet())
        assertEquals(1, result.diary.previewHealth(listOf(imported), emptyList()).duplicates)
    }

    @Test fun nutritionRetainsMeasuredTotalsAndNeverReplacesAPlan() {
        val record = NutritionRecord(start, offset, end, offset, metadata, name = "Lunch total",
            mealType = MealType.MEAL_TYPE_LUNCH, energy = Energy.kilocalories(580.0),
            totalCarbohydrate = Mass.grams(63.0), totalFat = Mass.grams(18.0), protein = Mass.grams(29.0),
            sodium = Mass.grams(0.3))
        val imported = record.healthEntry(ZoneOffset.UTC, Diary().meals)!!
        assertEquals("Lunch", imported.meal)
        assertEquals(day.toString(), imported.date)
        assertEquals(mapOf("kcal" to 580.0, "carbs" to 63.0, "fat" to 18.0, "protein" to 29.0,
            "sodium" to 300.0), imported.nutrients)
        val plan = imported.copy(id = id(), planned = true)
        val diary = Diary(entries = listOf(plan), prefs = mapOf("hcPriority" to "Health Connect"))
        val first = diary.previewHealth(emptyList(), listOf(imported))
        assertEquals(1, first.added)
        assertEquals(listOf(plan, imported), first.diary.checked().entries)
        val again = first.diary.previewHealth(emptyList(), listOf(imported))
        assertEquals(1, again.duplicates)
        assertEquals(first.diary, again.diary)
    }

    @Test fun writeBackIsOptInAndIdempotentAndExcludesPlansAndProviderCopies() {
        val food = Food(name = "Rice", nutrients = mapOf("kcal" to 240.0, "carbs" to 52.0))
        val eaten = Entry(food = food, amount = 0.5, timestamp = start.toEpochMilli(), zone = offset.id, date = day.toString())
        val weight = Reading(value = 61.0, date = day.toString())
        val original = Diary(entries = listOf(eaten, eaten.copy(id = id(), planned = true),
            eaten.copy(id = id(), food = food.copy(source = "Health Connect · food.example"))),
            readings = listOf(weight, weight.copy(id = id(), source = "Health Connect · scale.example")))
        val writeFood = HealthPermission.getWritePermission(NutritionRecord::class)
        val both = setOf(writeFood, HealthPermission.getWritePermission(WeightRecord::class))
        assertTrue(original.healthExports(end, offset, both).isEmpty())
        val enabled = original.copy(prefs = mapOf("hcWriteBack" to "true"))
        val nutrition = enabled.healthExports(end, offset, setOf(writeFood)).single() as NutritionRecord
        assertEquals(120.0, nutrition.energy!!.inKilocalories, 0.0)
        assertEquals(26.0, nutrition.totalCarbohydrate!!.inGrams, 0.0)
        assertNull(nutrition.protein)
        val retry = enabled.healthExports(end.plusSeconds(1), offset, both)
        assertEquals(2, retry.size)
        assertEquals(nutrition.metadata.clientRecordId, retry.filterIsInstance<NutritionRecord>().single().metadata.clientRecordId)
        assertEquals(61.0, retry.filterIsInstance<WeightRecord>().single().weight.inKilograms, 0.0)
        assertTrue(enabled.copy(example = true).healthExports(end, offset, both).isEmpty())
    }
}
