package plateit

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class ReadingRulesTest {
    @Test fun movingMeasurementReplacesOnlySameNamedMeasurementOnDestinationDate() {
        val arm = Reading(kind = "other", name = "Arm", date = "2025-04-01", value = 31.0)
        val earlier = arm.copy(id = id(), date = "2025-03-31")
        val hip = arm.copy(id = id(), name = "Hip")
        val data = Diary(readings = listOf(arm, earlier, hip))
        val moved = earlier.copy(date = arm.date, name = "arm", value = 32.0)
        val conflicts = data.conflictsWith(moved)
        assertEquals(listOf(arm), conflicts)
        assertEquals(setOf(hip, moved), data.saveReading(moved, conflicts).readings.toSet())
    }

    @Test fun multipleWaterPortionsButOnlyOneDailyStepTotal() {
        val water = Reading(kind = "water", value = 200.0)
        val steps = Reading(kind = "steps", value = 2500.0)
        val data = Diary(readings = listOf(water, steps))
        assertTrue(data.conflictsWith(water.copy(id = id())).isEmpty())
        assertEquals(listOf(steps), data.conflictsWith(steps.copy(id = id())))
        assertNotNull(readingError("steps", 0.5, "", null))
        assertNull(readingError("steps", 0.0, "", null))
    }

    @Test fun fastAcrossSydneyClockChangeUsesElapsedHoursAndLocalEndDateOnce() {
        val start = Instant.parse("2025-10-04T15:30:00Z")
        val end = Instant.parse("2025-10-04T16:30:00Z")
        val zone = ZoneId.of("Australia/Sydney")
        val data = Diary(prefs = mapOf("fastStart" to start.toEpochMilli().toString()))
        assertNull(data.endFast(start.minusSeconds(1), zone))
        val stopped = requireNotNull(data.endFast(end, zone))
        val fast = stopped.readings.single()
        assertEquals(1.0, fast.value, 0.0)
        assertEquals("2025-10-05", fast.date)
        assertEquals("03:30", fast.time)
        assertNull(stopped.endFast(end, zone))
    }
}
