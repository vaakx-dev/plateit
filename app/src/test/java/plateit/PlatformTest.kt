package plateit

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.ZipInputStream

class PlatformTest {
    @Test fun shakeNeedsTwoSeparatePeaksAndRespectsCooldown() {
        val detector = ShakeDetector()
        assertFalse(detector.detect(1000,100.0))
        assertFalse(detector.detect(1100,800.0))
        assertFalse(detector.detect(1150,900.0))
        assertTrue(detector.detect(1400,850.0))
        assertFalse(detector.detect(1700,950.0))
        assertFalse(detector.detect(1800,950.0))
        assertFalse(detector.detect(32000,950.0))
        assertTrue(detector.detect(32200,950.0))
    }
    @Test fun reportContainsOnlyReviewedText() {
        val text = "plateit\n\nTouch target on a 320 × 640 display"
        ZipInputStream(report(text).inputStream()).use { input ->
            assertEquals("report.txt",input.nextEntry.name)
            assertEquals(text,input.readBytes().decodeToString())
            assertNull(input.nextEntry)
        }
    }
    @Test fun liquidProfilesRemainIndependentOfMass() {
        val profiles = File("src/main/assets/afcd.json").reader().use { json.fromJson(it,Array<Food>::class.java).toList() }
        val volume = profiles.filter { it.ml != null }
        assertEquals(213,volume.size)
        assertEquals(1588,profiles.count { it.grams != null })
        for (liquid in volume) {
            val mass = profiles.single { it.id == liquid.id.removeSuffix(":mL") + ":g" }
            assertEquals(mass.name,liquid.name)
            assertNull(mass.ml)
            assertNull(liquid.grams)
        }
        assertTrue(volume.any { liquid -> profiles.any { it.name == liquid.name && it.grams != null && it.nutrients["kcal"] != liquid.nutrients["kcal"] } })
    }
}
