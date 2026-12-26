package plateit

import org.junit.Assert.*
import org.junit.Test

class StoreTest {
    @Test fun oldEditsAndDeletesHaveBoundedWritesAndSurviveReordering() {
        val rows = List(36524) { Reading(id = it.toString(), date = "2020-01-01", value = 50.0) }
        val stored = mutableMapOf<String, Pair<String, Reading>>()
        fun apply(before: List<Reading>, after: List<Reading>): Int {
            var writes = 0
            updateRecords(before, after, Reading::id, { key ->
                assertNotNull(stored.remove(key))
                writes++
            }) { key, previous, reading ->
                assertNull(stored.put(key, previous to reading))
                writes++
            }
            val loaded = orderedRecords(stored.values.toMap(), Reading::id)
            assertEquals(after, loaded)
            return writes
        }
        apply(emptyList(), rows)
        val edited = rows.toMutableList().apply { this[2] = this[2].copy(value = 75.0) }
        assertEquals(2, apply(rows, edited))
        val removed = edited.filterNot { it.id == "1" }
        assertEquals(3, apply(edited, removed))
        val moved = removed.drop(1) + removed.first()
        assertEquals(4, apply(removed, moved))
        assertEquals(0, apply(moved, moved.toList()))
    }

    @Test fun incompleteRecordChainCannotSilentlyLoseHistory() {
        val linked = mapOf("" to Reading(id = "a"), "lost" to Reading(id = "c"))
        assertThrows(NoSuchElementException::class.java) { orderedRecords(linked, Reading::id) }
    }
}
