package plateit

import org.junit.Assert.*
import org.junit.Test

class ProfileTest {
    @Test fun measurementsSavePortableNumbersAndAllowClearing() {
        assertEquals(mapOf("height" to "175.5", "birth" to "1988"), profileMeasurements(" 175,50 ", " 1988 ", 2025))
        assertEquals(mapOf("height" to "", "birth" to ""), profileMeasurements(" ", "", 2025))
        assertNull(profileMeasurements("0", "1990", 2025))
        assertNull(profileMeasurements("173.5", "2026", 2025))
    }

    @Test fun restoreOnlyTheSelectedLibraryItemAndKeepLoggedSnapshot() {
        val original = Food(name = "Soup", kind = "recipe", servings = 2.0)
        val updated = original.copy(servings = 4.0, archived = true)
        val other = Food(name = "Soup", kind = "meal", archived = true)
        val diary = Diary(foods = listOf(other, updated), entries = listOf(Entry(food = original)))
        val restored = diary.restoreFood(updated.id)
        val library = FoodLibrary(restored, emptyList())
        assertEquals(4.0, library.search("Soup", "My recipes").single().servings, 0.0)
        assertTrue(library.search("Soup", "My meals").isEmpty())
        assertEquals(original, restored.entries.single().food)
    }
}
