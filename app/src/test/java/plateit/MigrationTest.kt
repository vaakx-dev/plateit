package plateit

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

class MigrationTest {
    @Test fun zipPreviewKeepsSourceDatesAndIndependentMeasurements() {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            fun add(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
            for (name in listOf("__MACOSX/Measurement.csv", "export/._Measurement.csv")) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(byteArrayOf(0, -1))
                zip.closeEntry()
            }
            add("export/Nutrition.csv", "\uFEFFDate,Meal,Calories (kJ),Protein (g),Notes\r\n03/04/2021,Late snack,418.4,,\"fruit,\r\n\"\"oats\"\"\"")
            add("Measurement.CSV", "Date;Weight (lbs);Waist;Neck (cm)\n2021-04-03;150;30;\n2021-04-04;bad;;35")
            add("Exercise.csv", "Date,Activity,Exercise Calories,Minutes,Steps,Daily Burn\n2021-04-03,Walking,180,35,\"5,200\",2100")
        }
        val export = inspectExport(documents(bytes.toByteArray()), ImportOptions(order = "DMY", length = "in"))
        val preview = export.preview(Diary(), mapOf("Late snack" to "Snacks"))
        val meal = preview.entries.single()
        assertEquals("2021-04-03", meal.date)
        assertEquals("Snacks", meal.meal)
        assertEquals("aggregate", meal.food.kind)
        assertEquals(100.0, meal.nutrients.getValue("kcal"), 0.0001)
        assertFalse(meal.nutrients.containsKey("protein"))
        val values = preview.readings.associateBy { it.kind }
        assertEquals(68.0388555, values.getValue("weight").value, 0.0001)
        assertEquals(76.2, values.getValue("waist").value, 0.0001)
        assertEquals(35.0, values.getValue("neck").value, 0.0)
        assertEquals(5200.0, values.getValue("steps").value, 0.0)
        assertEquals(35, values.getValue("exercise").minutes)
        assertEquals(180.0, values.getValue("exercise").value, 0.0)
        assertEquals(2, export.issues.size)
        assertEquals(6, preview.count)
        preview.applyTo(Diary()).checked()
    }

    @Test fun unrecognisedLabelRequiresAnExplicitUnitInsteadOfGuessing() {
        val file = "Date,Weight (livres)\n2021-02-01,150"
        val columns = exportColumns(file)
        val ambiguous = inspectExport(listOf(file), ImportOptions(weight = "kg"))
        assertTrue(ambiguous.records.isEmpty())
        assertTrue(columns.last().needsUnit)
        val mapped = columns.map { if (it.needsUnit) it.copy(unit = "lb") else it }
        val export = inspectExport(listOf(file), ImportOptions(columns = listOf(mapped)))
        assertEquals(68.0388555, export.preview(Diary(), emptyMap()).readings.single().value, 0.0001)
    }

    @Test fun sameSlotCombinesDistinctSourceMealsWithoutOverwritingLocalFood() {
        val csv = "Date,Meal,Calories\n2021-02-01,Morning tea,200\n2021-02-01,Afternoon tea,250"
        val export = inspectExport(listOf(csv), ImportOptions())
        val preview = export.preview(Diary(), emptyMap())
        assertEquals(listOf("Other", "Other"), preview.entries.map { it.meal })
        assertEquals(450.0, preview.entries.sumOf { it.nutrients.getValue("kcal") }, 0.0)
        assertEquals(0, preview.conflicts)
        val saved = preview.applyTo(Diary()).checked()
        val mapping = export.meals.associateWith { "Snacks" }
        assertEquals(2, export.preview(saved, mapping).duplicates)
        val local = Diary(entries = listOf(Entry(date = "2021-02-01", meal = "Snacks")))
        assertEquals(2, export.preview(local, mapping).conflicts)
    }

    @Test fun labelledUnitsOverrideDefaultsAndConvertToDiaryUnits() {
        val files = listOf(
            "Date,Energy (Cal),Protein (grams),Sodium (µg),Potassium (milligrams),Fat (gram)\n2021-02-01,375,12,16000,450,8",
            "Date,Weight (kilograms)\n2021-02-01,70",
            "Date,Weight (pounds)\n2021-02-02,150"
        )
        val preview = inspectExport(files, ImportOptions(weight = "lb", energy = "kJ")).preview(Diary(), emptyMap())
        assertEquals(emptyList<String>(), preview.skipped)
        assertEquals(mapOf("kcal" to 375.0, "protein" to 12.0, "sodium" to 16.0, "potassium" to 450.0, "fat" to 8.0), preview.entries.single().nutrients)
        assertEquals(70.0, preview.readings.first().value, 0.0)
        assertEquals(68.0388555, preview.readings.last().value, 0.0001)
    }

    @Test fun stepsAndRepeatedWorkoutsSurviveWithoutPhantomActivityOrRepeatImports() {
        val file = "Date,Exercise,Exercise Calories,Exercise Minutes,Steps\n" +
            "2021-02-01,,0,0,8500\n2021-02-01,Walking,95,25,\n2021-02-01,Walking,115,30,"
        val preview = migrate(listOf(file), Diary(), "ISO", "", emptyMap())
        assertEquals(8500.0, preview.readings.single { it.kind == "steps" }.value, 0.0)
        assertEquals(listOf(25, 30), preview.readings.filter { it.kind == "exercise" }.map { it.minutes })
        val saved = preview.applyTo(Diary()).checked()
        val repeat = migrate(listOf(file), saved, "ISO", "", emptyMap())
        assertEquals(0, repeat.count)
        assertEquals(3, repeat.duplicates)
    }

    @Test fun repeatsCannotMoveAnImportedMealOrOverwriteLocalReadings() {
        val files = listOf("Date,Meal,Calories\n2021-02-01,Late,100\n2021-02-01,Late,100\n2021-02-02,Late,200",
            "Date,Weight (kg),Waist (cm)\n2021-02-01,65,72")
        val original = Diary(started = true, readings = listOf(Reading(date = "2021-02-01", value = 68.0)))
        val preview = inspectExport(files, ImportOptions()).preview(original, mapOf("Late" to "Snacks"), through = "2021-02-01")
        assertEquals(1, preview.duplicates)
        assertEquals(1, preview.conflicts)
        assertEquals(1, preview.outside)
        val saved = preview.applyTo(original)
        val again = migrate(files, saved, "ISO", "kg", mapOf("Late" to "Lunch"))
        assertEquals(1, again.count)
        assertEquals("2021-02-02", again.entries.single().date)
        val subsequent = again.applyTo(saved).copy(notes = mapOf("2021-02-01" to "Walk"))
        val undone = subsequent.undoImport(preview.batch)
        assertEquals(original.readings, undone.readings)
        assertEquals(again.entries, undone.entries)
        assertEquals(subsequent.notes, undone.notes)
    }

    @Test fun invalidOrAmbiguousValuesAreNotGuessed() {
        val files = listOf("Date,Weight,Hips\n01/02/2020,100,35\n2020-01-01,100,35\n2020-02-30,100,35",
            "Date,Exercise,Calories Burned\n2020-01-01,Tracker adjustment,300")
        assertEquals(0, migrate(files, Diary(), "ISO", "Choose", emptyMap()).count)
        assertThrows(IllegalStateException::class.java) { parseCsv("Date,Meal\n2020-01-01,\"lunch") }
        assertThrows(IllegalArgumentException::class.java) { parseCsv("Date,Meal\n2020-01-01,\"lunch\"extra") }
    }

    @Test fun foodItemCsvIsNotAnAggregateNutritionSummary() {
        val data = Diary(entries = listOf(Entry(food = Food(name = "Pear", nutrients = mapOf("kcal" to 85.0)))))
        val preview = migrate(documents(csv(data)), Diary(), "ISO", "kg", emptyMap())
        assertEquals(0, preview.count)
        assertEquals(1, preview.skipped.size)
    }

    @Test fun dailyTotalBlocksAllMealsAndLocalFoodBlocksDailyTotals() {
        val daily = "Date,Calories\n2020-01-01,2400"
        val meal = "Date,Meal,Calories\n2020-01-01,Breakfast,500"
        val saved = migrate(listOf(daily), Diary(), "ISO", "", emptyMap()).applyTo(Diary())
        assertEquals(1, migrate(listOf(meal), saved, "ISO", "", emptyMap()).conflicts)
        val local = Diary(entries = listOf(Entry(date = "2020-01-01", meal = "Dinner")))
        assertEquals(1, migrate(listOf(daily), local, "ISO", "", emptyMap()).conflicts)
    }
}
