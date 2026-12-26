package plateit

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.retain.RetainedEffect
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import java.time.LocalDate
import kotlinx.coroutines.*

private val sampleExport = listOf(
    "Date,Meal,Calories (Cal),Protein (grams)\n2024-01-08,Breakfast,340,14\n2024-01-08,Morning tea,120,3\n2024-01-08,Afternoon tea,170,5\n2024-01-09,Lunch,520,21",
    "Date,Weight (kilograms)\n2024-01-08,72",
    "Date,Exercise,Exercise Calories,Exercise Minutes,Steps\n2024-01-08,,0,0,8500\n2024-01-09,Walking,95,25,"
)

private fun ContentResolver.readExport(selection: List<Uri>): List<String> {
    var remaining = 32 * 1024 * 1024
    val csv = mutableListOf<String>()
    for (uri in selection) {
        val path = uri.path.orEmpty().split('/', '\\', ':')
        if ("__MACOSX" in path || path.last().startsWith("._")) continue
        val name = query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
        }
        if (name?.startsWith("._") == true) continue
        val bytes = requireNotNull(openInputStream(uri)).use { it.bounded(remaining) }
        val contents = documents(bytes)
        remaining -= contents.sumOf { it.toByteArray().size }
        require(remaining >= 0 && csv.size + contents.size <= 100)
        csv += contents
    }
    require(csv.isNotEmpty())
    return csv
}

private class ImportSession {
    val scope = MainScope()
    var files by mutableStateOf(emptyList<String>())
    var options by mutableStateOf(ImportOptions())
    var export by mutableStateOf<ExportData?>(null)
    var working by mutableStateOf(false)
    var synthetic by mutableStateOf(false)
    var receipt by mutableStateOf("")

    fun load(app: App, sample: Boolean, read: () -> List<String>) = scope.launch {
        working = true
        try {
            val (csv, columns) = withContext(Dispatchers.IO) {
                val contents = read()
                contents to contents.map(::exportColumns)
            }
            synthetic = sample
            options = ImportOptions(columns = columns)
            files = csv
            receipt = ""
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { app.error = "Choose a readable UTF-8 CSV or an unencrypted ZIP containing CSVs. Limit: 100 files, 32 MB total. Nothing was imported." }
        finally { working = false }
    }

    fun review(app: App) = scope.launch {
        working = true
        try { export = withContext(Dispatchers.Default) { inspectExport(files, options) } }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { app.error = "${e.message ?: "Check the file format."} Nothing was imported." }
        finally { working = false }
    }

    fun finish(summary: String = "") {
        receipt = summary
        files = emptyList()
        export = null
        options = ImportOptions()
    }
}

@Composable internal fun ImportScreen(app: App) {
    val resolver = LocalContext.current.applicationContext.contentResolver
    val session = retain { ImportSession() }
    RetainedEffect(session) { onRetire { session.scope.cancel() } }
    val picker = rememberLauncherForActivityResult(OpenMultipleDocuments()) { selection ->
        if (selection.isNotEmpty()) session.load(app, false) { resolver.readExport(selection) }
    }
    val review = session.export
    when {
        session.working -> Page { Text("Reading export…"); LinearProgressIndicator() }
        review != null -> {
            BackHandler { session.export = null }
            ImportReview(app, review, session.synthetic, { session.export = null }, session::finish)
        }
        session.files.isNotEmpty() -> {
            BackHandler { session.finish() }
            Page {
                if (session.synthetic) Hint("Synthetic sample data. Nothing will be added to your diary.")
                ImportMapping(session.options) { session.options = it }
                Action("Review import") { session.review(app) }
                TextButton({ session.finish() }) { Text("Cancel") }
            }
        }
        else -> Page {
            if (session.receipt.isNotEmpty()) {
                Heading(if (session.synthetic) "Sample complete" else "Import complete")
                Text(session.receipt)
                if (!session.synthetic) Action("Open diary") { app.home("Diary") }
            }
            Hint("In MyFitnessPal Premium or Premium+, choose Reports → Export on the web or Nutrition → Export on mobile. Select the emailed ZIP or individual CSV files. Nothing is uploaded.")
            if (app.data.example) Item("Clear example diary before importing") { app.open("Privacy") }
            else Action("Choose ZIP or CSV") { picker.launch(arrayOf("*/*")) }
            TextButton({ session.load(app, true) { sampleExport } }) { Text("Try synthetic sample export") }
            Hint("Meal totals stay separate from individual foods. Printable reports, recipes, goals and settings aren’t supported.")
            ImportHistory(app) { session.receipt = "" }
        }
    }
}

@Composable private fun ImportMapping(options: ImportOptions, update: (ImportOptions) -> Unit) {
    Heading("Date order")
    Hint("Year-first dates are always read as year, month, day.")
    Choices(listOf("ISO", "DMY", "MDY"), options.order) { update(options.copy(order = it)) }
    val unlabelled = options.columns.flatten().filter { it.unit.isEmpty() }.map { it.field }
    if (ExportField.Weight in unlabelled) {
        Text("Unlabelled weight")
        Choices(listOf("kg", "lb"), options.weight) { update(options.copy(weight = it)) }
    }
    if (unlabelled.any { it in listOf(ExportField.Waist, ExportField.Hips, ExportField.Neck) }) {
        Text("Unlabelled measurements")
        Choices(listOf("cm", "in"), options.length) { update(options.copy(length = it)) }
    }
    if (ExportField.Calories in unlabelled || ExportField.Burned in unlabelled) {
        Text("Unlabelled energy")
        Choices(listOf("kcal", "kJ"), options.energy) { update(options.copy(energy = it)) }
    }
    Heading("Column mapping")
    Hint("Check each match. Skip unknown columns and daily calorie burn.")
    options.columns.forEachIndexed { file, columns ->
        var expanded by rememberSaveable { mutableStateOf(columns.any { it.needsUnit }) }
        Group {
            Item("CSV ${file + 1}", columns.joinToString { it.name }, if (expanded) "Hide" else "Edit") { expanded = !expanded }
            val ignored = columns.filter { it.field == ExportField.Skip }
            if (ignored.isNotEmpty()) Hint("Skipped: ${ignored.joinToString { it.name }}")
            if (columns.any { it.needsUnit }) Hint("Choose a unit for unrecognised labels, or skip those columns.")
            if (expanded) columns.forEachIndexed { index, column ->
                fun replace(next: ExportColumn) {
                    val changed = columns.toMutableList().apply { set(index, next) }
                    update(options.copy(columns = options.columns.toMutableList().apply { set(file, changed) }))
                }
                var open by remember { mutableStateOf(false) }
                Box {
                    Item(column.name.ifBlank { "Column ${index + 1}" }, value = column.field.label) { open = true }
                    DropdownMenu(open, { open = false }) {
                        ExportField.entries.forEach { field ->
                            DropdownMenuItem(text = { Text(field.label) }, onClick = {
                                open = false
                                replace(column.copy(field = field))
                            })
                        }
                    }
                }
                if (column.unit.isNotEmpty() && column.choices.isNotEmpty()) {
                    Choices(column.choices, column.unit) { replace(column.copy(unit = it)) }
                }
            }
        }
    }
}

@Composable private fun ImportReview(app: App, export: ExportData, synthetic: Boolean, back: () -> Unit, done: (String) -> Unit) {
    val data = if (synthetic) remember { Diary(meals = app.data.meals, prefs = app.data.prefs) } else app.data
    var from by rememberSaveable { mutableStateOf(export.first) }
    var through by rememberSaveable { mutableStateOf(export.last) }
    var mapping by retain { mutableStateOf(emptyMap<String, String>()) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    val rangeValid = from.orEmpty() <= through.orEmpty()
    val result = key(from, through, mapping, data) {
        produceState<Migration?>(null) {
            value = withContext(Dispatchers.Default) { export.preview(data, mapping, from, through) }
        }
    }.value
    Page {
        if (synthetic) Hint("Synthetic sample data. This preview uses an empty diary and saves nothing.")
        if (export.first != null) {
            Group {
                Text("From")
                DateButton(LocalDate.parse(from)) { from = it.toString() }
                Text("Through")
                DateButton(LocalDate.parse(through)) { through = it.toString() }
                if (!rangeValid) Hint("Choose an end date on or after the start date.")
            }
        }
        if (export.meals.isNotEmpty()) {
            Heading("Meal mapping")
            Hint("Meals mapped to the same slot on a day are added together. Each source total stays labelled separately.")
            export.meals.forEach { source ->
                Text(source)
                val target = data.importMeal(source, mapping)
                Choices(data.meals, target) { mapping = mapping + (source to it) }
            }
        }
        Heading("Review import")
        if (result == null) LinearProgressIndicator()
        else {
            Text("${result.count} new records · ${result.duplicates} duplicates · ${result.conflicts} overlaps")
            Hint("${result.outside} outside range · ${export.issues.size} unsupported rows or fields. Existing records take priority.")
            if (result.entries.isNotEmpty()) Text("Meal totals: ${result.entries.size}")
            val counts = remember(result) { result.readings.groupingBy { it.kind }.eachCount() }
            counts.forEach { (kind, count) -> Text("${kind.replaceFirstChar { it.uppercase() }}: $count") }
            if (result.count > 0) Details("Inspect records", result.count) { index ->
                if (index < result.entries.size) {
                    val entry = result.entries[index]
                    "${entry.date} · ${entry.food.source} → ${entry.meal} · ${data.energy(entry.food.nutrients.getValue("kcal"))}"
                } else {
                    val reading = result.readings[index - result.entries.size]
                    val value = if (reading.kind == "exercise") "${data.energy(reading.value)} · ${reading.minutes} min" else "${reading.value.fmt(2)} ${reading.unit}"
                    "${reading.date} · ${reading.name.ifEmpty { reading.kind }} · $value"
                }
            }
            if (result.skipped.isNotEmpty()) Details("Skipped details", result.skipped.size) { result.skipped[it] }
            if (result.count == 0) Hint("Nothing new to import. Check date order, units and column mapping.")
            else if (synthetic) Action("Finish sample", rangeValid) {
                done("Previewed ${result.count} synthetic records. Your diary was not changed.")
            }
            else Action("Import ${result.count} records", rangeValid && !app.busy) { confirm = true }
        }
        TextButton(back) { Text("Edit mapping") }
    }
    if (!synthetic && confirm && result != null) Confirm("Import ${result.count} records?", "Add records from $from through $through without replacing existing data.", { confirm = false }) {
        confirm = false
        app.save(result.applyTo(data)) {
            app.date = LocalDate.parse(result.entries.maxOfOrNull { it.date } ?: result.readings.maxOf { it.date })
            done("Added ${result.count} records. Skipped ${result.duplicates} duplicates and ${result.conflicts} overlaps. ${export.issues.size} unsupported rows or fields.")
        }
    }
}

@Composable private fun Details(title: String, count: Int, line: (Int) -> String) {
    var page by rememberSaveable(count) { mutableIntStateOf(-1) }
    Item(title, value = if (page < 0) "$count" else "Hide") { page = if (page < 0) 0 else -1 }
    if (page < 0) return
    val end = minOf(page + 20, count)
    for (index in page until end) Hint(line(index))
    if (page > 0) TextButton({ page -= 20 }) { Text("Previous") }
    if (end < count) TextButton({ page = end }) { Text("Next · $end of $count") }
}

@Composable private fun ImportHistory(app: App, removed: () -> Unit) {
    val data = app.data
    val batches = remember(data) {
        val entries = data.entries.filter { it.food.kind == "aggregate" && it.batch.isNotBlank() }.map { it.batch to it.date }
        val readings = data.readings.filter { it.source == "MyFitnessPal" && it.batch.isNotBlank() }.map { it.batch to it.date }
        (entries + readings).groupBy({ it.first }, { it.second })
    }
    if (batches.isEmpty()) return
    var undo by rememberSaveable { mutableStateOf("") }
    Heading("Import history")
    batches.keys.reversed().forEach { batch ->
        val dates = batches.getValue(batch)
        Item("${dates.min()} to ${dates.max()}", "${dates.size} records", "Undo import") { undo = batch }
    }
    if (undo.isNotEmpty()) Confirm("Undo import?", "Remove this batch and any edits to its readings. Other records stay in the diary.", { undo = "" }) {
        app.save(data.undoImport(undo), done = removed)
        undo = ""
    }
}
