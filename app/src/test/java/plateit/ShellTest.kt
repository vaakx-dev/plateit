package plateit

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.util.zip.ZipInputStream

class ShellTest {
    @Test fun shakeRequiresTwoOppositeReversalsAndKeepsCooldownAcrossPauses() {
        val detector = ShakeDetector()
        assertFalse(detector.detect(1000, 20.0, 0.0, 0.0))
        assertFalse(detector.detect(1200, -19.0, 2.0, 1.0))
        assertTrue(detector.detect(1400, 22.0, 0.0, 3.0))
        detector.reset()
        for (time in listOf(2000L, 32000L)) {
            assertFalse(detector.detect(time, 0.0, 0.0, 20.0))
            assertFalse(detector.detect(time + 150, 0.0, 0.0, -20.0))
            assertEquals(time == 32000L, detector.detect(time + 300, 0.0, 0.0, 20.0))
        }
    }

    @Test fun bumpsPerpendicularMotionAndIsolatedReversalsDoNotTriggerReports() {
        val detector = ShakeDetector()
        for (time in 0L..1200L step 150) assertFalse(detector.detect(time, 25.0, 0.0, 0.0))
        assertFalse(detector.detect(1300, -10.0, 24.0, 0.0))
        assertFalse(detector.detect(1450, 19.0, 0.0, 0.0))
        assertFalse(detector.detect(1600, -20.0, 0.0, 0.0))
        assertFalse(detector.detect(2800, 20.0, 0.0, 0.0))
    }

    @Test fun roundedNegativesDoNotShowNegativeZero() {
        assertEquals("0", (-0.0).fmt())
        assertEquals("0", (-0.49).fmt(0))
        assertEquals("0", (-0.0049).fmt(2))
        assertEquals("-0.01", (-0.0051).fmt(2))
        assertEquals("-10", (-10.0).fmt())
    }

    @Test fun eachBackRestoresTheCallerDateAndStateKey() {
        val day = LocalDate.of(2026, 4, 17)
        val root = listOf(Route("Today", date = day))
        val diary = root.push("Diary", date = day.plusDays(1))
        val food = diary.push("Log food", date = day.plusDays(7))
        val restored = startupStack(Result.success(Diary(started = true)), food)
        assertEquals(day.plusDays(7), restored.last().date)
        assertEquals(diary, restored.pop())
        assertEquals(root, restored.pop().pop())
        assertEquals(root, root.pop())
        assertEquals(root.single().key, Route("Today").key)
    }

    @Test fun unreadableDiaryNeverReopensAStaleRouteOrStartsAnEmptyDiary() {
        val saved = listOf(Route("Diary"), Route("Track", "weight"))
        val failure = Result.failure<Diary?>(IllegalStateException("Unreadable"))
        val recovery = startupStack(failure, saved)
        assertEquals("Recovery", recovery.single().title)
        assertEquals("Welcome", startupStack(Result.success(null), saved).single().title)
        assertEquals("Today", startupStack(Result.success(Diary(started = true)), recovery).single().title)
    }

    @Test fun queuedPreferenceEditsPreserveOtherWritesAndExplicitRemovals() {
        val base = Diary(prefs = mapOf("energy" to "kJ"))
        val committed = base.copy(prefs = base.prefs + ("contrast" to "true"), readings = listOf(Reading(value = 82.0)))
        val edited = committed.applyEdit(base, base.copy(prefs = mapOf("large" to "true")))
        assertEquals(committed.readings, edited.readings)
        assertEquals(mapOf("contrast" to "true", "large" to "true"), edited.prefs)
    }

    @Test fun reportContainsOnlyReviewedTextAndOptedInImageBytes() {
        val image = byteArrayOf(1, 2, 3, 4)
        ZipInputStream(report("Issue", image).inputStream()).use { zip ->
            assertEquals("report.txt", zip.nextEntry.name)
            assertEquals("Issue", zip.readBytes().decodeToString())
            assertEquals("screenshot.png", zip.nextEntry.name)
            assertArrayEquals(image, zip.readBytes())
            assertNull(zip.nextEntry)
        }
    }
}
