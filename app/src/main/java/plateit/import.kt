package plateit

import java.time.LocalDate
import java.time.DateTimeException

private fun csvRows(text: String) = sequence {
    val delimiter = text.take(65536).takeWhile { it != '\n' && it != '\r' }.let { line ->
        listOf(',', ';', '\t').maxBy { separator -> line.count { it == separator } }
    }
    var index = if (text.startsWith('\uFEFF')) 1 else 0
    var row = mutableListOf<String>()
    val field = StringBuilder()
    var quoted = false
    var closed = false
    while (index <= text.length) {
        val c = text.getOrNull(index++)
        require(c != '\u0000' && c != '\uFFFD') { "Choose a UTF-8 CSV file." }
        require(field.length <= 65536 && row.size < 256) { "CSV field or row too large." }
        when {
            c == null && quoted -> error("Unclosed quoted field.")
            quoted && c == '"' && text.getOrNull(index) == '"' -> { field.append('"'); index++ }
            quoted && c == '"' -> { quoted = false; closed = true }
            quoted -> field.append(c)
            c == null || c == delimiter || c == '\n' || c == '\r' -> {
                row += field.toString().trim()
                field.clear()
                closed = false
                if (c != delimiter) {
                    if (row.any { it.isNotEmpty() }) yield(row.toList())
                    row = mutableListOf()
                }
            }
            closed -> require(c.isWhitespace()) { "Unexpected text after a quoted field." }
            c == '"' -> { require(field.isBlank()) { "Unexpected quote in CSV." }; field.clear(); quoted = true }
            else -> field.append(c)
        }
    }
}

fun parseCsv(text: String): List<List<String>> = csvRows(text).toList()

internal enum class ExportField(val label: String, vararg val aliases: String) {
    Skip("Skip"), Date("Date", "entry date", "day"), Meal("Meal", "meal name"),
    Calories("Calories", "energy", "kcal", "kilojoules", "kj"),
    Carbs("Carbs", "carbohydrates", "total carbohydrates"), Protein("Protein"), Fat("Fat", "total fat"),
    Saturated("Saturated fat"), Trans("Trans fat"), Mono("Monounsaturated fat"), Poly("Polyunsaturated fat"),
    Fibre("Fibre", "fiber", "dietary fiber"), Sugar("Sugar", "sugars"), Sodium("Sodium"),
    Potassium("Potassium"), Cholesterol("Cholesterol"),
    Weight("Weight"), Waist("Waist"), Hips("Hips"), Neck("Neck"), Steps("Steps"),
    Activity("Activity", "exercise", "exercise name", "workout"),
    Burned("Exercise calories", "calories burned", "workout calories"),
    Minutes("Minutes", "duration", "exercise minutes", "duration minutes"),
    DailyBurn("Daily burn", "total calories burned", "tracker calories", "daily calorie burn", "daily calories burned")
}

private val aliases = buildMap {
    for (field in ExportField.entries) for (name in field.aliases.toList() + field.label) put(name.lowercase().replace(" ", ""), field)
}
private val headerPattern = Regex("""([^()]+?)(?:\s*\(([^()]+)\))?""")
private val numberPattern = Regex("""(?:\d{1,3}(?:,\d{3})+|\d+)(?:\.\d+)?""")
private val datePattern = Regex("""(\d{1,4})[./-](\d{1,2})[./-](\d{1,4})(?:[ T]\d\d?:\d\d(?::\d\d)?(?: [AP]M)?)?""", RegexOption.IGNORE_CASE)
private val tracker = Regex("""\b(daily|tracker|adjustment|total burn)\b""", RegexOption.IGNORE_CASE)
private const val DAILY = "Daily summary"
private const val SOURCE = "MyFitnessPal · "

private val grams = mapOf("g" to 1.0, "mg" to 0.001, "µg" to 0.000001, "kg" to 1000.0)

private fun canonicalUnit(unit: String) = when (unit) {
    "gram", "grams" -> "g"
    "milligram", "milligrams" -> "mg"
    "microgram", "micrograms", "μg", "ug", "mcg" -> "µg"
    "kilogram", "kilograms" -> "kg"
    "pound", "pounds", "lbs" -> "lb"
    "cal", "calorie", "calories", "kilocalorie", "kilocalories" -> "kcal"
    "kj", "kilojoule", "kilojoules" -> "kJ"
    "centimetre", "centimetres", "centimeter", "centimeters" -> "cm"
    "inch", "inches" -> "in"
    "minute", "minutes" -> "min"
    else -> unit
}

internal data class ExportColumn(val name: String, val field: ExportField, val unit: String) {
    val choices get() = when (field) {
        ExportField.Calories, ExportField.Burned -> listOf("kcal", "kJ")
        ExportField.Weight -> listOf("kg", "lb", "g")
        ExportField.Waist, ExportField.Hips, ExportField.Neck -> listOf("cm", "in")
        ExportField.Minutes -> listOf("min")
        ExportField.Steps -> listOf("steps")
        in nutrients -> grams.keys.toList()
        else -> emptyList()
    }
    val needsUnit get() = unit.isNotBlank() && choices.isNotEmpty() && unit !in choices
}
internal fun exportColumns(text: String): List<ExportColumn> {
    val header = csvRows(text).firstOrNull() ?: error("Empty CSV.")
    require(header.size > 1 && header.all { it.length <= 150 }) { "Choose an export with a header row." }
    return header.map { name ->
        val parts = headerPattern.matchEntire(name.lowercase())?.groupValues
        val key = parts?.get(1)?.replace(" ", "").orEmpty()
        val unit = canonicalUnit(when (key) {
            "kj", "kilojoules", "kcal" -> key
            else -> parts?.get(2)?.trim().orEmpty()
        })
        ExportColumn(name, aliases[key] ?: ExportField.Skip, unit)
    }
}

internal data class ImportOptions(
    val order: String = "ISO", val weight: String = "", val length: String = "", val energy: String = "kcal",
    val columns: List<List<ExportColumn>> = emptyList()
)

private fun sourceDate(raw: String, order: String, today: LocalDate): String {
    val (a, b, c) = datePattern.matchEntire(raw)?.destructured ?: error("Invalid date")
    val date = try {
        when {
            a.length == 4 -> LocalDate.of(a.toInt(), b.toInt(), c.toInt())
            c.length != 4 -> error("Use a four-digit year")
            order == "DMY" -> LocalDate.of(c.toInt(), b.toInt(), a.toInt())
            order == "MDY" -> LocalDate.of(c.toInt(), a.toInt(), b.toInt())
            else -> error("Choose day or month first")
        }
    } catch (_: DateTimeException) { error("Invalid date") }
    require(date.year > 0 && date <= today) { "Invalid or future date" }
    return date.toString()
}

private fun amount(raw: String): Double {
    require(raw.length <= 32 && numberPattern.matches(raw)) { "Invalid number" }
    return raw.replace(",", "").toDouble().also { require(it <= 1e8) { "Amount too large" } }
}

private val nutrients = mapOf(
    ExportField.Carbs to "carbs", ExportField.Protein to "protein", ExportField.Fat to "fat",
    ExportField.Saturated to "saturated", ExportField.Trans to "trans", ExportField.Mono to "monounsaturated",
    ExportField.Poly to "polyunsaturated", ExportField.Fibre to "fibre", ExportField.Sugar to "sugar",
    ExportField.Sodium to "sodium", ExportField.Potassium to "potassium", ExportField.Cholesterol to "cholesterol"
)
private val measurements = listOf(ExportField.Weight, ExportField.Waist, ExportField.Hips, ExportField.Neck, ExportField.Steps)

internal data class ExportRecord(val row: String, val entry: Entry? = null, val reading: Reading? = null) {
    val date = entry?.date ?: requireNotNull(reading).date
}
internal data class ExportData(val records: List<ExportRecord>, val issues: List<String>, val headers: List<String>, val batch: String) {
    val first = records.minOfOrNull { it.date }
    val last = records.maxOfOrNull { it.date }
    val meals = records.mapNotNull { it.entry?.meal }.distinct()
}

internal fun inspectExport(files: List<String>, options: ImportOptions, today: LocalDate = LocalDate.now()): ExportData {
    val batch = id()
    val records = mutableListOf<ExportRecord>()
    val issues = mutableListOf<String>()
    val headers = mutableListOf<String>()
    files.forEachIndexed { file, text ->
        val columns = options.columns.getOrNull(file) ?: exportColumns(text)
        headers += columns.joinToString { it.name }
        val fields = columns.map { it.field }.filterNot { it == ExportField.Skip }
        val prefix = "CSV ${file + 1}"
        require(fields.distinct().size == fields.size) { "$prefix: map each field only once." }
        if (ExportField.Date !in fields || fields.size < 2) {
            issues += "$prefix: map Date and at least one other field."
            return@forEachIndexed
        }
        if (columns.any { it.name.lowercase() in setOf("servings", "food name", "food item") }) {
            issues += "$prefix: Individual food exports are not meal totals. Choose a nutrition summary."
            return@forEachIndexed
        }
        val indexes = columns.indices.associateBy { columns[it].field }
        fun unit(field: ExportField) = indexes[field]?.let { columns[it].unit }.orEmpty()
        val workout = ExportField.Activity in fields || ExportField.Burned in fields
        val nutrition = ExportField.Calories in fields && !workout && ExportField.DailyBurn !in fields && ExportField.Minutes !in fields
        csvRows(text).drop(1).forEachIndexed rowLoop@ { index, row ->
            require(records.size + issues.size < 100000) { "Too many records. Export a shorter date range." }
            val location = "$prefix · row ${index + 2}"
            fun get(field: ExportField) = indexes[field]?.let { row.getOrNull(it) }.orEmpty()
            val date = try {
                require(row.size == columns.size) { "Wrong column count" }
                sourceDate(get(ExportField.Date), options.order, today)
            } catch (e: IllegalStateException) {
                issues += "$location: ${e.message}"; return@rowLoop
            } catch (e: IllegalArgumentException) {
                issues += "$location: ${e.message}"; return@rowLoop
            }
            var handled = false
            fun attempt(label: String, read: () -> ExportRecord?) {
                handled = true
                try { read()?.let { records += it } }
                catch (e: IllegalArgumentException) { issues += "$location · $label: ${e.message}" }
            }
            fun energy(field: ExportField): Double {
                val value = amount(get(field))
                val scale = unit(field).ifBlank { canonicalUnit(options.energy.lowercase()) }
                require(scale == "kcal" || scale == "kJ") { "Unsupported energy unit" }
                return if (scale == "kJ") value / 4.184 else value
            }
            fun reading(kind: String, value: Double, units: String, name: String = "", minutes: Int = 0) =
                ExportRecord(location, reading = Reading(date = date, kind = kind, value = value, name = name,
                    minutes = minutes, unit = units, source = "MyFitnessPal", batch = batch))
            if (nutrition) attempt("Meal") {
                val meal = if (ExportField.Meal in fields) get(ExportField.Meal) else DAILY
                require(meal.length in 1..100 && meal.lowercase() !in listOf("total", "totals", "daily total")) { "Not a meal" }
                val facts = mutableMapOf("kcal" to energy(ExportField.Calories))
                for ((field, key) in nutrients) {
                    val raw = get(field)
                    if (raw.isEmpty()) continue
                    val expected = if (key in listOf("sodium", "potassium", "cholesterol")) "mg" else "g"
                    val scale = requireNotNull(grams[unit(field).ifBlank { expected }]) { "Check ${field.label} units" }
                    facts[key] = amount(raw) * (scale / grams.getValue(expected))
                }
                val food = Food(name = if (meal == DAILY) "Imported daily total" else "Imported meal total", kind = "aggregate",
                    nutrients = facts, serving = if (meal == DAILY) "daily total" else "meal total", source = SOURCE + meal)
                ExportRecord(location, entry = Entry(date = date, meal = meal, food = food, batch = batch))
            }
            for (field in measurements) {
                if (get(field).isEmpty()) continue
                attempt(field.label) {
                    val value = amount(get(field))
                    val kind = field.label.lowercase()
                    require(value > 0 || field == ExportField.Steps) { "Must be positive" }
                    when (field) {
                        ExportField.Weight -> {
                            val scale = unit(field).ifBlank { options.weight }
                            val kg = when (scale) {
                                "kg" -> value
                                "lb", "lbs" -> value * 0.45359237
                                "g" -> value / 1000
                                else -> throw IllegalArgumentException("Choose kg or lb for unlabelled weights")
                            }
                            reading(kind, kg, "kg")
                        }
                        ExportField.Steps -> {
                            require(value % 1 == 0.0 && unit(field) in listOf("", "steps")) { "Expected whole steps" }
                            reading(kind, value, "steps")
                        }
                        else -> {
                            val scale = unit(field).ifBlank { options.length }
                            require(scale in listOf("cm", "in")) { "Choose cm or in for unlabelled measurements" }
                            reading(kind, if (scale == "cm") value else value * 2.54, "cm")
                        }
                    }
                }
            }
            if (get(ExportField.DailyBurn).isNotEmpty()) {
                issues += "$location: Daily burn isn't an exercise"; handled = true
            }
            if (workout && (get(ExportField.Activity).isNotEmpty() || get(ExportField.Burned).isNotEmpty())) attempt("Exercise") {
                val minutes = get(ExportField.Minutes).ifEmpty { "0" }.let(::amount)
                val field = if (ExportField.Burned in fields) ExportField.Burned else ExportField.Calories
                val burned = energy(field)
                if (minutes == 0.0 && burned == 0.0) {
                    require(get(ExportField.Steps).isNotEmpty()) { "No exercise duration or energy" }
                    return@attempt null
                }
                val name = get(ExportField.Activity).ifBlank { "Workout" }
                require(name.length <= 250 && !tracker.containsMatchIn(name)) { "Unsupported activity or tracker adjustment" }
                require(minutes % 1 == 0.0 && minutes <= 1440 && unit(ExportField.Minutes) in listOf("", "min")) { "Invalid minutes" }
                reading("exercise", burned, "kcal", name, minutes.toInt())
            }
            if (!handled) issues += "$location: No supported values"
        }
    }
    return ExportData(records, issues, headers, batch).also {
        require(it.meals.size <= 100) { "Too many meal names. Check the Meal column mapping." }
    }
}

data class Migration(val entries: List<Entry>, val readings: List<Reading>, val skipped: List<String>, val headers: List<String>, val batch: String,
    val duplicates: Int = 0, val conflicts: Int = 0, val outside: Int = 0) {
    val count = entries.size + readings.size
    fun applyTo(data: Diary): Diary {
        require(!data.example && count > 0)
        return data.copy(started = true, entries = data.entries + entries, readings = data.readings + readings)
    }
}

internal fun Diary.importMeal(source: String, mapping: Map<String, String>) =
    mapping[source] ?: meals.find { it.equals(source, true) } ?: meals.last()

private data class Workout(val name: String, val minutes: Int, val kcal: Double)

internal fun ExportData.preview(data: Diary, mapping: Map<String, String>, from: String? = first, through: String? = last): Migration {
    val entries = mutableListOf<Entry>()
    val readings = mutableListOf<Reading>()
    val skipped = issues.toMutableList()
    val mealDays = data.entries.mapTo(mutableSetOf()) { it.date }
    val daily = mutableSetOf<String>()
    val occupied = mutableSetOf<Pair<String, String>>()
    val origins = mutableMapOf<Pair<String, String>, Nutrients>()
    fun rememberMeal(entry: Entry) {
        if (entry.food.kind != "aggregate" || !entry.food.source.startsWith(SOURCE)) {
            occupied += entry.date to entry.meal.lowercase()
            return
        }
        val source = entry.food.source.removePrefix(SOURCE)
        if (source == DAILY) daily += entry.date
        origins[entry.date to source.lowercase()] = entry.food.nutrients
    }
    data.entries.forEach(::rememberMeal)
    fun key(r: Reading) = Triple(r.date, r.kind,
        if (r.kind == "exercise") Workout(r.name.lowercase(), r.minutes, r.value) else null)
    val known = data.readings.associateByTo(mutableMapOf(), ::key)
    var duplicates = 0
    var conflicts = 0
    var outside = 0
    for (record in records) {
        val date = record.date
        if ((from != null && date < from) || (through != null && date > through)) { outside++; continue }
        fun skip(label: String, duplicate: Boolean) {
            if (duplicate) duplicates++ else conflicts++
            skipped += "${record.row}: $date · $label · ${if (duplicate) "Duplicate" else "Overlap"}"
        }
        val entry = record.entry
        if (entry != null) {
            val source = entry.meal
            val meal = data.importMeal(source, mapping)
            require(meal in data.meals) { "Choose an active meal." }
            val origin = origins[date to source.lowercase()]
            if (origin != null || date in daily || (source == DAILY && date in mealDays) || date to meal.lowercase() in occupied) {
                skip(source, origin == entry.food.nutrients); continue
            }
            rememberMeal(entry)
            mealDays += date
            entries += entry.copy(meal = meal)
        } else {
            val reading = requireNotNull(record.reading)
            val existing = known.putIfAbsent(key(reading), reading)
            if (existing == null) readings += reading
            else skip(reading.name.ifEmpty { reading.kind }, existing.value == reading.value && existing.minutes == reading.minutes)
        }
    }
    return Migration(entries, readings, skipped, headers, batch, duplicates, conflicts, outside)
}

fun migrate(files: List<String>, data: Diary, format: String, unit: String, mapping: Map<String,String>): Migration =
    inspectExport(files, ImportOptions(order = format, weight = unit)).preview(data, mapping)

internal fun Diary.undoImport(batch: String): Diary {
    require(batch.isNotBlank())
    return copy(entries = entries.filterNot { it.batch == batch }, readings = readings.filterNot { it.batch == batch },
        prefs = if (pref("lastImport") == batch) prefs - "lastImport" else prefs)
}
