package plateit

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

class ArchiveTest {
    private val date = "2024-02-29"
    private val food = Food(name = "Peas", nutrients = mapOf("kcal" to 120.0, "protein" to 7.0), grams = 100.0)
    private val entry = Entry(date = date, food = food, amount = 0.5, zone = "Australia/Sydney")
    private val diary = Diary(started = true, entries = listOf(entry), foods = listOf(food), complete = setOf(date))

    @Test fun encryptedArchivePreservesSnapshotsAndRejectsWrongKeyOrDamage() {
        val recipe = Food(name = "Soup", kind = "recipe", ingredients = listOf(Portion(food)), cookedGrams = 125.5)
        val data = diary.copy(
            foods = listOf(food.copy(name = "Green peas"), recipe),
            readings = listOf(Reading(date = date, value = 71.125, unit = "kg")),
            goals = listOf(Goal(date, nutrients = mapOf("kcal" to 1800.0))),
            notes = mapOf(date to "Café"), prefs = mapOf("energy" to "kJ")
        )
        val passphrase = "Brûlée for two"
        val archive = backup(data, passphrase)
        assertEquals(data, restore(archive, passphrase))
        assertThrows(Exception::class.java) { restore(archive, "different passphrase") }
        archive[archive.lastIndex] = (archive.last().toInt() xor 1).toByte()
        assertThrows(Exception::class.java) { restore(archive, passphrase) }
    }

    @Test fun firstReleaseArchiveIsStillReadable() {
        val original = java.util.Base64.getDecoder().decode(
            "cGxhdGVpdC0xCgAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAACzHW367+0asU5CpMYs2H80JebF9TGBWmYEyq1vecrK9ktP" +
            "F3M3dbNZQAE8OA1yujqO9RvVUIQdZkfiwXcNxrKkgnBw71+TKKeyc5gWbkz7UbdIty2BYvdzKi4TalHwOm5x04H9CXAKZw/" +
            "atvmQ2P6f0/G7gunOYAEks4xPqj/W2LryTtxj8Fx8MBg9XkrlfY1lRW+MhdwIYPvotkAwueggCJe5a6fRbj0v57z8V7AZG6" +
            "mlYsmhuLJ4ia79g8DmnRyvRjDnVZbyk8VY"
        )
        assertEquals(Diary(), restore(original, "long passphrase"))
    }

    @Test fun optionalMeasurementsMayBeNullButNutrientValuesCannot() {
        val source = json.toJson(diary).replace("\"grams\":", "\"ml\":null,\"cookedGrams\":null,\"grams\":")
        assertEquals(diary, decodeDiary { source.reader() })
        val invalid = source.replace("\"protein\":7.0", "\"protein\":null")
        assertThrows(IllegalArgumentException::class.java) { decodeDiary { invalid.reader() } }
    }

    @Test fun invalidRecordsCannotBeSilentlyDefaultedOrCoerced() {
        val source = json.toJson(diary)
        listOf(
            source.replace("\"started\":true", "\"started\":\"true\""),
            source.replace("\"version\":1", "\"version\":2,\"version\":1"),
            source.replace("\"id\":\"${entry.id}\",", ""),
            source.replace(date, "2023-02-29"),
            json.toJson(diary.copy(entries = listOf(entry, entry))),
            json.toJson(diary.copy(entries = listOf(entry.copy(amount = 0.0))))
        ).forEach { invalid -> assertThrows(Exception::class.java) { decodeDiary { invalid.reader() } } }
    }

    @Test fun exportKeepsUnknownsBlankAndEscapesSpreadsheetFormulas() {
        val name = "=1+1,\"quoted\"\nsecond line"
        val rows = parseCsv(csv(diary.copy(entries = listOf(entry.copy(food = food.copy(name = name))))).decodeToString())
        val fields = rows.first().zip(rows.last()).toMap()
        assertEquals("'$name", fields["name"])
        assertEquals("60.0", fields["kcal"])
        assertEquals("3.5", fields["protein (g)"])
        assertEquals("", fields["sugar (g)"])
    }

    @Test fun acceptsSmallZip64Exports() {
        val archive = java.util.Base64.getDecoder().decode(
            "UEsDBC0AAAAIAC6rml1BDRLT//////////8IABQAZm9vZC5jc3YBABAAKAAAAAAAAAAqAAAAAAAAAHNJLEnV8U1NzNFxTszJ" +
            "L8pMLeYyMjAy0TUw0jWy1HHJzMtLLdIxNDAAAFBLAQItAC0AAAAIAC6rml1BDRLT//////////8IABQAAAAAAAAAAACAAQAA" +
            "AABmb29kLmNzdgEAEAAoAAAAAAAAACoAAAAAAAAAUEsGBiwAAAAAAAAALQAtAAAAAAAAAAAAAQAAAAAAAAABAAAAAAAAAEoAAAAA" +
            "AAAAZAAAAAAAAABQSwYHAAAAAK4AAAAAAAAAAQAAAFBLBQYAAAAAAQABAEoAAABkAAAAAAA="
        )
        assertEquals(listOf("Date,Meal,Calories\n2024-02-29,Dinner,100"), documents(archive))
    }

    @Test fun incompleteZipCannotBecomeAPartialImport() {
        val output = ByteArrayOutputStream()
        val csv = "Date,Weight (kg)\n$date,71.125"
        ZipOutputStream(output).use {
            it.putNextEntry(ZipEntry("__MACOSX/measurements.csv"))
            it.write(byteArrayOf(-1))
            it.putNextEntry(ZipEntry("folder/._measurements.csv"))
            it.write(byteArrayOf(-1))
            it.putNextEntry(ZipEntry("measurements.csv"))
            it.write(csv.toByteArray())
        }
        val archive = output.toByteArray()
        assertEquals(listOf(csv), documents(archive))
        assertThrows(Exception::class.java) { documents(archive.copyOf(archive.size - 1)) }
    }
}
