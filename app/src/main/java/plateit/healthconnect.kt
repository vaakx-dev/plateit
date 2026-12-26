package plateit

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.*
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.AggregateGroupByPeriodRequest
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Mass
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.time.*
import java.time.temporal.ChronoUnit
import kotlin.reflect.KClass
import kotlinx.coroutines.*

private const val PROVIDER = "Health Connect"
private const val KEEP_LOCAL = "Keep plateit"
private const val HEALTH_ID = "hc:"
private val windows = listOf("7", "30", "90")
private val exportedNutrients = setOf("kcal", "carbs", "protein", "fat", "fibre", "sugar", "sodium")
private val mealTypes = mapOf(
    "Breakfast" to MealType.MEAL_TYPE_BREAKFAST, "Lunch" to MealType.MEAL_TYPE_LUNCH,
    "Dinner" to MealType.MEAL_TYPE_DINNER, "Snacks" to MealType.MEAL_TYPE_SNACK
)

private fun healthSource(origin: String) = if (origin.isBlank()) PROVIDER else "$PROVIDER · $origin"

private fun Record.reading(kind: String, at: ZonedDateTime, value: Double, name: String = "", minutes: Int = 0): Reading? {
    if (readingError(kind, value, name, minutes) != null) return null
    return Reading(
        id = "$HEALTH_ID$kind:${metadata.id}", date = at.toLocalDate().toString(),
        time = at.toLocalTime().truncatedTo(ChronoUnit.MINUTES).toString(), kind = kind,
        value = value, unit = tracking.getValue(kind), name = name, minutes = minutes,
        source = healthSource(metadata.dataOrigin.packageName)
    )
}

internal fun WeightRecord.healthReading(zone: ZoneId) =
    reading("weight", time.atZone(zoneOffset ?: zone), weight.inKilograms)

internal fun HydrationRecord.healthReading(zone: ZoneId) =
    reading("water", startTime.atZone(startZoneOffset ?: zone), volume.inMilliliters)

internal fun SleepSessionRecord.healthReading(zone: ZoneId): Reading? {
    val hours = Duration.between(startTime, endTime).toMillis() / 3_600_000.0
    return reading("sleep", endTime.atZone(endZoneOffset ?: zone), hours.coerceAtMost(24.0))
}

internal fun ExerciseSessionRecord.healthReading(zone: ZoneId, activeEnergy: Energy?): Reading? {
    val minutes = Duration.between(startTime, endTime).toMinutes().toInt()
    val name = title?.takeIf { it.isNotBlank() } ?: "Exercise"
    return reading("exercise", startTime.atZone(startZoneOffset ?: zone), activeEnergy?.inKilocalories ?: 0.0,
        if (activeEnergy == null) "$name (duration only)" else name, minutes)
}

internal fun dailySteps(date: LocalDate, total: Long, origins: List<String>) = Reading(
    id = "${HEALTH_ID}steps:$date", date = date.toString(), kind = "steps", value = total.toDouble(),
    unit = tracking.getValue("steps"), source = healthSource(origins.sorted().joinToString(", "))
)

internal fun NutritionRecord.healthEntry(zone: ZoneId, meals: List<String>): Entry? {
    val values = buildMap {
        energy?.let { put("kcal", it.inKilocalories) }
        totalCarbohydrate?.let { put("carbs", it.inGrams) }
        totalFat?.let { put("fat", it.inGrams) }
        protein?.let { put("protein", it.inGrams) }
        dietaryFiber?.let { put("fibre", it.inGrams) }
        sugar?.let { put("sugar", it.inGrams) }
        sodium?.let { put("sodium", it.inMilligrams) }
    }
    if (values.isEmpty() || values.values.any { !it.isFinite() || it < 0 }) return null
    val local = startTime.atZone(startZoneOffset ?: zone)
    val meal = meals.find { mealTypes[it] == mealType } ?: meals.find { it == "Other" } ?: meals.last()
    val key = "${HEALTH_ID}nutrition:${metadata.id}"
    val food = Food(id = key, name = name?.takeIf { it.isNotBlank() } ?: "Nutrition total", kind = "aggregate",
        nutrients = values, serving = "record", source = healthSource(metadata.dataOrigin.packageName))
    return Entry(id = key, date = local.toLocalDate().toString(), meal = meal, food = food,
        timestamp = startTime.toEpochMilli(), zone = local.zone.id)
}

internal data class HealthPreview(val diary: Diary, val added: Int, val duplicates: Int, val conflicts: Int) {
    val summary get() = "$added new · $duplicates duplicates skipped · $conflicts conflicts"
}

private fun Reading.overlaps(other: Reading): Boolean = kind == other.kind && (
    kind == "steps" || time == other.time || kind == "weight" && (time.isBlank() || other.time.isBlank())
)

internal fun Diary.previewHealth(readings: List<Reading>, entries: List<Entry>): HealthPreview {
    val replace = pref("hcPriority") == PROVIDER
    var added = 0
    var duplicates = 0
    var conflicts = 0
    fun <T> merge(
        current: List<T>, incoming: List<T>, id: (T) -> String, date: (T) -> String,
        overlaps: (T, T) -> Boolean, same: (T, T) -> Boolean
    ): List<T> {
        if (incoming.isEmpty()) return current
        val rows = current.associateByTo(linkedMapOf(), id)
        val days = current.groupByTo(mutableMapOf(), date)
        for (row in incoming) {
            val today = days.getOrPut(date(row)) { mutableListOf() }
            val matching = today.filterTo(mutableSetOf()) { overlaps(it, row) }
            val previous = rows[id(row)]
            if (matching.size == 1 && (previous == null || previous in matching) && same(matching.first(), row)) {
                duplicates++
                continue
            }
            if (previous != null) matching.add(previous)
            if (matching.isEmpty()) added++ else {
                conflicts++
                if (!replace) continue
                for (prior in matching) {
                    rows.remove(id(prior))
                    days.getValue(date(prior)).remove(prior)
                }
            }
            rows[id(row)] = row
            today.add(row)
        }
        return rows.values.toList()
    }
    val mergedReadings = merge(this.readings, readings, Reading::id, Reading::date, Reading::overlaps) { a, b ->
        a.value == b.value && a.minutes == b.minutes && a.name == b.name
    }
    val mergedEntries = merge(this.entries, entries, Entry::id, Entry::date, { a, b ->
        !a.planned && a.timestamp == b.timestamp && a.food.name == b.food.name
    }) { a, b -> a.meal == b.meal && a.nutrients == b.nutrients }
    return HealthPreview(copy(readings = mergedReadings, entries = mergedEntries), added, duplicates, conflicts)
}

private enum class Metric(val label: String, type: KClass<out Record>, writable: Boolean = false) {
    Weight("Weight", WeightRecord::class, true), Steps("Steps", StepsRecord::class),
    Exercise("Exercise", ExerciseSessionRecord::class), Sleep("Sleep", SleepSessionRecord::class),
    Water("Water", HydrationRecord::class), Nutrition("Nutrition", NutritionRecord::class, true);

    val key = "hc$label"
    val read = HealthPermission.getReadPermission(type)
    val write = if (writable) HealthPermission.getWritePermission(type) else null
}

private val Diary.healthDays get() = pref("hcDays").takeIf { it in windows }?.toLong() ?: 7L
private val Diary.healthMetrics get() = Metric.entries.filter { pref(it.key) != "false" }
private val activeCalories get() = HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class)

private suspend fun <T : Record> HealthConnectClient.records(
    type: KClass<T>, range: TimeRangeFilter, ownPackage: String
): List<T> = buildList {
    var token: String? = null
    do {
        val page = readRecords(ReadRecordsRequest(type, range, pageToken = token))
        page.records.filterTo(this) { it.metadata.dataOrigin.packageName != ownPackage }
        token = page.pageToken
    } while (token != null)
}

private suspend fun HealthConnectClient.stepTotals(start: LocalDateTime, end: LocalDateTime): List<Reading> {
    val request = AggregateGroupByPeriodRequest(setOf(StepsRecord.COUNT_TOTAL),
        TimeRangeFilter.between(start, end), Period.ofDays(1))
    return aggregateGroupByPeriod(request).mapNotNull { day ->
        val total = day.result[StepsRecord.COUNT_TOTAL] ?: return@mapNotNull null
        dailySteps(day.startTime.toLocalDate(), total, day.result.dataOrigins.map { it.packageName })
    }
}

private suspend fun HealthConnectClient.preview(diary: Diary, ownPackage: String): HealthPreview {
    val granted = permissionController.getGrantedPermissions()
    val metrics = diary.healthMetrics.filter { it.read in granted }
    if (metrics.isEmpty()) throw SecurityException()
    val zone = ZoneId.systemDefault()
    val now = LocalDateTime.now(zone)
    val start = now.toLocalDate().minusDays(diary.healthDays - 1).atStartOfDay()
    val range = TimeRangeFilter.between(start, now)
    val readings = mutableListOf<Reading>()
    val entries = mutableListOf<Entry>()
    for (metric in metrics) when (metric) {
        Metric.Weight -> records(WeightRecord::class, range, ownPackage).mapNotNullTo(readings) { it.healthReading(zone) }
        Metric.Steps -> readings += stepTotals(start, now)
        Metric.Sleep -> records(SleepSessionRecord::class, range, ownPackage).mapNotNullTo(readings) { it.healthReading(zone) }
        Metric.Water -> records(HydrationRecord::class, range, ownPackage).mapNotNullTo(readings) { it.healthReading(zone) }
        Metric.Nutrition -> records(NutritionRecord::class, range, ownPackage).mapNotNullTo(entries) { it.healthEntry(zone, diary.meals) }
        Metric.Exercise -> for (session in records(ExerciseSessionRecord::class, range, ownPackage)) {
            val energy = if (activeCalories in granted) {
                val total = ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL
                aggregate(AggregateRequest(setOf(total), TimeRangeFilter.between(session.startTime, session.endTime),
                    setOf(session.metadata.dataOrigin)))[total]
            } else null
            session.healthReading(zone, energy)?.let(readings::add)
        }
    }
    return diary.previewHealth(readings, entries)
}

internal fun Diary.healthExports(now: Instant, zone: ZoneId, granted: Set<String>): List<Record> = buildList {
    if (example || pref("hcWriteBack") != "true") return@buildList
    val today = now.atZone(zone).toLocalDate()
    val dates = today.minusDays(healthDays - 1).toString()..today.toString()
    val selected = healthMetrics.filter { it.write in granted }
    if (Metric.Weight in selected) for (row in readings) {
        if (row.kind != "weight" || row.date !in dates || row.source.startsWith(PROVIDER)) continue
        val time = if (row.time.isBlank()) LocalTime.MIDNIGHT else LocalTime.parse(row.time)
        val at = LocalDate.parse(row.date).atTime(time).atZone(zone)
        if (at.toInstant() > now) continue
        add(WeightRecord(at.toInstant(), at.offset, Mass.kilograms(row.value),
            Metadata.manualEntry("weight:${row.id}", now.toEpochMilli())))
    }
    if (Metric.Nutrition in selected) for (row in entries) {
        if (row.planned || row.date !in dates || row.food.source.startsWith(PROVIDER)) continue
        val local = Instant.ofEpochMilli(row.timestamp).atZone(ZoneId.of(row.zone))
        val at = local.with(LocalDate.parse(row.date))
        val start = at.toInstant()
        if (start > now) continue
        val values = row.nutrients
        if (values.keys.none { it in exportedNutrients }) continue
        add(NutritionRecord(start, at.offset, start.plusMillis(1), at.offset,
            metadata = Metadata.manualEntry("nutrition:${row.id}", now.toEpochMilli()),
            name = row.food.name, mealType = mealTypes[row.meal] ?: MealType.MEAL_TYPE_UNKNOWN,
            energy = values["kcal"]?.let(Energy::kilocalories), protein = values["protein"]?.let(Mass::grams),
            totalCarbohydrate = values["carbs"]?.let(Mass::grams), totalFat = values["fat"]?.let(Mass::grams),
            dietaryFiber = values["fibre"]?.let(Mass::grams), sugar = values["sugar"]?.let(Mass::grams),
            sodium = values["sodium"]?.let(Mass::milligrams)))
    }
}

suspend fun exportToHealthConnect(context: Context, diary: Diary): Int = withContext(Dispatchers.IO) {
    val client = HealthConnectClient.getOrCreate(context)
    val granted = client.permissionController.getGrantedPermissions()
    val records = diary.healthExports(Instant.now(), ZoneId.systemDefault(), granted)
    records.chunked(500).forEach { client.insertRecords(it) }
    records.size
}

private fun Context.openHealth(intent: Intent, app: App) {
    try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        app.message("Open Health Connect from Android settings.")
    }
}

private fun HealthConnectClient.optionalReads(context: Context): Set<String> {
    val declared = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        .requestedPermissions.orEmpty()
    val history = HealthPermission.PERMISSION_READ_HEALTH_DATA_HISTORY
    return buildSet {
        if (activeCalories in declared) add(activeCalories)
        if (history in declared && features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_HISTORY) ==
            HealthConnectFeatures.FEATURE_STATUS_AVAILABLE) add(history)
    }
}

@Composable private fun SyncHistory(data: Diary) {
    data.pref("hcLastSync").toLongOrNull()?.let { stamp ->
        val last = Instant.ofEpochMilli(stamp).atZone(ZoneId.systemDefault())
        val stale = last.plusDays(1).isBefore(ZonedDateTime.now())
        Item(if (stale) "Last import · over a day ago" else "Last import",
            "${last.toLocalDate()} ${last.toLocalTime().truncatedTo(ChronoUnit.MINUTES)} · ${data.pref("hcLastSummary")}")
    }
    val error = data.pref("hcLastError")
    if (error.isNotEmpty()) Text(error, color = colors.error)
}

@Composable private fun HealthImport(app: App, client: HealthConnectClient, granted: Set<String>, refresh: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val data = app.data
    val selected = data.healthMetrics
    val optional = remember(client) { client.optionalReads(context) }
    val write = data.pref("hcWriteBack") == "true"
    val writes = selected.mapNotNull { it.write }
    val history = HealthPermission.PERMISSION_READ_HEALTH_DATA_HISTORY
    val requested = buildSet {
        selected.forEach { add(it.read) }
        if (write) addAll(writes)
        if (Metric.Exercise in selected && activeCalories in optional) add(activeCalories)
        if (selected.isNotEmpty() && data.healthDays > 30 && history in optional) add(history)
    }
    val contract = remember { PermissionController.createRequestPermissionResultContract() }
    val permissions = rememberLauncherForActivityResult(contract) { refresh() }
    var preview by remember(data, granted) { mutableStateOf<HealthPreview?>(null) }
    var working by remember { mutableStateOf(false) }
    val settings = { context.openHealth(Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS), app) }
    fun runHealth(action: String, work: suspend () -> Unit) {
        if (working || app.busy) return
        working = true
        scope.launch {
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val retry = if (e is SecurityException) "Check permissions and try again." else "Check Health Connect and try again."
                if (app.data === data) app.pref("hcLastError", "$action failed. $retry")
                refresh()
            } finally {
                working = false
            }
        }
    }
    if (working) {
        LinearProgressIndicator()
        return
    }
    val proposal = preview
    if (proposal != null) {
        Group {
            Item("Import preview", proposal.summary)
            if (proposal.conflicts > 0) Hint(if (data.pref("hcPriority") == PROVIDER)
                "Replace conflicting diary records with Health Connect values." else "Keep existing diary records on conflict.")
            Action("Confirm import", !app.busy) {
                val prefs = data.prefs + mapOf("hcLastSync" to System.currentTimeMillis().toString(),
                    "hcLastSummary" to proposal.summary, "hcLastError" to "")
                app.save(proposal.diary.copy(prefs = prefs), "Health Connect import saved") { preview = null }
            }
            TextButton({ preview = null }) { Text("Cancel") }
        }
        return
    }
    Group {
        Heading("Read from Health Connect")
        Metric.entries.forEach { metric ->
            val state = if (metric.read in granted) "Allowed" else "Not allowed"
            Toggle("${metric.label} · $state", metric in selected) { app.pref(metric.key, it.toString()) }
        }
        if (Metric.Exercise in selected && activeCalories !in granted) Hint("Exercise imports duration only without active calories access.")
        Item("Import window (days)")
        Choices(windows, data.healthDays.toString()) { app.pref("hcDays", it) }
        if (data.healthDays > 30 && history !in granted) Hint("Android may limit history to 30 days before you first granted access.")
        Item("On conflicting records")
        Choices(listOf(KEEP_LOCAL, PROVIDER), data.pref("hcPriority", KEEP_LOCAL)) { app.pref("hcPriority", it) }
    }
    Group {
        Toggle("Write back to Health Connect", write) { app.pref("hcWriteBack", it.toString()) }
        if (write) {
            Hint("Only selected weights and eaten nutrition in this window. Imported Health Connect records stay out.")
            selected.filter { it.write != null }.forEach { metric ->
                Item("Write ${metric.label.lowercase()}", value = if (metric.write in granted) "Allowed" else "Not allowed")
            }
        }
    }
    if (!granted.containsAll(requested)) Action("Request permissions", !app.busy) {
        try {
            permissions.launch(requested - granted)
        } catch (_: ActivityNotFoundException) {
            settings()
        }
    }
    if (data.example) Hint("Clear the example week before importing or exporting personal data.")
    val ready = !app.busy && !data.example
    Action("Preview import", ready && selected.any { it.read in granted }) {
        runHealth("Preview") {
            val result = withContext(Dispatchers.IO) { client.preview(data, context.packageName) }
            if (app.data === data) preview = result
        }
    }
    if (write) Action("Export to Health Connect", ready && writes.any { it in granted }) {
        runHealth("Export") {
            val count = exportToHealthConnect(context, data)
            if (app.data === data) app.save(data.copy(prefs = data.prefs - "hcLastError")) {
                app.message("$count records sent to Health Connect")
            }
        }
    }
    Group {
        Item("Health Connect permissions", onClick = settings)
        if (granted.isNotEmpty() || data.prefs.keys.any { it.startsWith("hc") }) Item("Disconnect", "Keeps imported records in your diary.") {
            runHealth("Disconnect") {
                client.permissionController.revokeAllPermissions()
                if (app.data === data) app.save(data.copy(prefs = data.prefs.filterNot { it.key.startsWith("hc") })) {
                    refresh()
                    settings()
                }
            }
        }
    }
}

@Composable private fun RemoveHealthImports(app: App) {
    val data = app.data
    val count = remember(data) {
        data.readings.count { it.id.startsWith(HEALTH_ID) } + data.entries.count { it.id.startsWith(HEALTH_ID) }
    }
    if (count == 0) return
    var confirm by remember { mutableStateOf(false) }
    TextButton({ confirm = true }, enabled = !app.busy) { Text("Remove imported copies ($count)") }
    if (confirm) Confirm("Remove imported copies?", "Remove $count imported records from this diary, including local edits. Health Connect will not change.", { confirm = false }) {
        confirm = false
        app.save(data.copy(readings = data.readings.filterNot { it.id.startsWith(HEALTH_ID) },
            entries = data.entries.filterNot { it.id.startsWith(HEALTH_ID) }), "Imported copies removed")
    }
}

@Composable fun AppsDevicesScreen(app: App) {
    val context = LocalContext.current
    var revision by remember { mutableIntStateOf(0) }
    var status by remember { mutableIntStateOf(0) }
    var access by remember { mutableStateOf<Pair<HealthConnectClient, Set<String>>?>(null) }
    var failed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        revision++
        onPauseOrDispose { }
    }
    LaunchedEffect(revision) {
        failed = false
        try {
            status = HealthConnectClient.getSdkStatus(context)
            if (status == HealthConnectClient.SDK_AVAILABLE) {
                val client = HealthConnectClient.getOrCreate(context)
                access = client to client.permissionController.getGrantedPermissions()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    Page {
        Heading(PROVIDER)
        SyncHistory(app.data)
        when {
            failed -> {
                Hint("Could not check Health Connect permissions.")
                Action("Retry") { revision++ }
            }
            status == HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> {
                Hint("Install or update Health Connect to connect your diary.")
                Action("Open Google Play") {
                    val url = Uri.parse("https://play.google.com/store/apps/details?id=com.google.android.apps.healthdata")
                    context.openHealth(Intent(Intent.ACTION_VIEW, url), app)
                }
            }
            status == HealthConnectClient.SDK_UNAVAILABLE -> Hint("Health Connect is unavailable on this device or Android version.")
            else -> access?.let { (client, granted) -> HealthImport(app, client, granted) { revision++ } }
                ?: LinearProgressIndicator()
        }
        RemoveHealthImports(app)
    }
}
