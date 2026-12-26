package plateit

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DirectionsWalk
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import java.time.LocalDate
import java.util.Locale

private const val APPEARANCE = "Appearance & accessibility"
private const val UNITS = "Language & units"
private const val LOGGING = "Meals & logging"
private const val DASHBOARD = "Today & shortcuts"
internal val shortcuts = mapOf("weight" to "Weight", "water" to "Water", "steps" to "Steps", "exercise" to "Exercise", "fast" to "Intermittent fasting", "sleep" to "Sleep", "glucose" to "Glucose")
private val preferenceKeys = setOf("appearance", "large", "contrast", "streak", "summary", "remaining", "mealPreviews", "energy", "weight", "length", "water", "glucose", "week", "sort", "portion", "mealMacros", "meal", "shake")

private data class Destination(val title: String, val aliases: String = "", val summary: String = "", val route: String = title, val argument: String = "")

private fun Destination.icon() = when (route) {
    "Profile" -> Icons.Outlined.AccountCircle
    "Streak" -> Icons.Outlined.LocalFireDepartment
    "Weight", WEIGHT_GOALS -> Icons.Outlined.MonitorWeight
    "Measurements" -> Icons.Outlined.Straighten
    "Weekly report" -> Icons.Outlined.Assessment
    "Nutrition", MACRO_GOALS, NUTRIENT_GOALS -> Icons.Outlined.BarChart
    "Library" -> if (argument.isBlank()) Icons.Outlined.RestaurantMenu else Icons.AutoMirrored.Outlined.MenuBook
    "Barcode" -> Icons.Outlined.QrCodeScanner
    "Plan week" -> Icons.Outlined.DateRange
    "Reminders" -> Icons.Outlined.Notifications
    "Apps & Devices" -> Icons.Outlined.Devices
    "Track" -> when (argument) {
        "water" -> Icons.Outlined.WaterDrop
        "sleep" -> Icons.Outlined.Bedtime
        "glucose" -> Icons.Outlined.Bloodtype
        "fast" -> Icons.Outlined.Timer
        "steps" -> Icons.AutoMirrored.Outlined.DirectionsWalk
        else -> Icons.Outlined.FitnessCenter
    }
    LOGGING, MEAL_GOALS -> Icons.Outlined.Restaurant
    DASHBOARD -> Icons.Outlined.Today
    APPEARANCE -> Icons.Outlined.Contrast
    UNITS -> Icons.Outlined.Language
    "Settings" -> Icons.Outlined.Settings
    "Privacy" -> Icons.Outlined.Lock
    "Backup & transfer" -> Icons.Outlined.Save
    "Import MyFitnessPal" -> Icons.Outlined.FileOpen
    "Getting started" -> Icons.Outlined.Explore
    "My Premium" -> Icons.Outlined.StarOutline
    "Help" -> Icons.AutoMirrored.Outlined.HelpOutline
    "Report a problem" -> Icons.Outlined.BugReport
    "About" -> Icons.Outlined.Info
    else -> Icons.Outlined.TrackChanges
}

@Composable private fun Directory(app: App, settings: Boolean) {
    val data = app.data
    val today = LocalDate.now().toString()
    val goal = remember(data.goals, today) { data.goal(today) }
    val target = goal.nutrients["kcal"]?.let(data::energy) ?: "No energy target"
    val weight = remember(data.readings, today) { data.currentWeight(today) }
    val count = remember(data.entries, today) { streak(data) }
    var query by rememberSaveable { mutableStateOf("") }
    val profile = Destination("Profile", "name initials avatar height birth year activity", listOf(data.pref("initials"), data.pref("name")).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "Local profile" })
    val groups = linkedMapOf(
        "" to listOf(profile, Destination("Streak", "logged days", if (count == 1) "1 day" else "$count days"), Destination("Weight", "progress graph trend", weight?.let { data.weight(it.value) } ?: "Not logged")),
        "Progress" to listOf(
            Destination("Goals", "targets", target),
            Destination("Measurements", "waist hips neck length"), Destination("My weekly report", "progress", route = "Weekly report"),
            Destination("Nutrition", "calories macros charts"), Destination("Recipes, meals & foods", "library", route = "Library"),
            Destination("Recipe discovery", "saved recipes", "My recipes", "Library", "My recipes")
        ),
        "Goals" to listOf(
            Destination(MACRO_GOALS, "calories protein carbs fat macros weekdays estimate grams percent", target),
            Destination(MEAL_GOALS, "share allocation split", if (goal.meals.isEmpty()) "Off" else "On"),
            Destination(NUTRIENT_GOALS, units.keys.filterNot { it in macros }.joinToString()),
            Destination(WEIGHT_GOALS, "starting weekly change rate maintain gain lose"),
            Destination(FITNESS, "exercise energy workouts minutes")
        ),
        "Trackers" to (shortcuts.filterKeys { it != "weight" } + ("routine" to "Workout routines")).map { (key, label) -> Destination(label, key, route = "Track", argument = key) },
        "Planning & devices" to listOf(
            Destination("Plan week", "planner schedule"),
            Destination("Barcode", "scanner scan food"),
            Destination("Reminders", "notifications alarms quiet hours"),
            Destination("Apps & Devices", "health connect sync permissions")
        ),
        "Your app" to listOf(
            Destination(LOGGING, "order rename archive restore private foods recipes search portion default meal macros", "${data.meals.size} meals · ${data.pref("sort", "Recent")}"),
            Destination(DASHBOARD, "dashboard pin remaining shortcuts nutrition summary meal previews", shortcuts.filterKeys { data.pref("pin:$it") == "true" }.values.joinToString()),
            Destination(APPEARANCE, "theme night mode dark light contrast larger text distractions", data.pref("appearance", "System")),
            Destination(UNITS, "kilojoules kilograms pounds kg kcal kJ fluid week time regional", "${data.pref("energy", "kcal")} · ${data.pref("weight", "kg")} · ${data.pref("water", "mL")}")
        ),
        "Manage" to listOf(Destination("Settings"), Destination("Privacy", "permissions clear reset delete app lock biometric pin recents screenshots"), Destination("Backup & transfer", "restore export recovery"), Destination("Import MyFitnessPal", "ZIP CSV")),
        "Support" to listOf(Destination("Getting started", "welcome example setup"), Destination("My Premium", "included features"), Destination("Help", "learn guides"), Destination("Report a problem", "shake support", if (data.pref("shake") == "true") "Shake enabled" else ""), Destination("About", "version sources licences channel release dev", "Updates and food sources"))
    )
    val terms = query.trim().split(Regex("\\s+"))
    Page {
        Field(if (settings) "Search settings" else "Search More", query) { query = it }
        var found = false
        groups.forEach { (name, rows) ->
            if (query.isBlank() && (name == "Goals" || name == "Your app" && !settings || name == "Trackers" && settings)) return@forEach
            val matches = rows.filter { row ->
                val visible = if (settings) row.title != "Settings" && (query.isNotBlank() || name !in setOf("", "Progress") || row.title in setOf("Profile", "Goals")) else true
                visible && terms.all { "$name ${row.title} ${row.aliases} ${row.summary}".contains(it, true) }
            }
            if (matches.isNotEmpty()) {
                found = true
                if (name.isNotEmpty()) Heading(name)
                Group {
                    matches.forEachIndexed { index, row ->
                        if (index != 0) HorizontalDivider(color = colors.outlineVariant)
                        Item(row.icon(), row.title, row.summary) {
                            if (row.route == "Barcode") app.log()
                            app.open(row.route, row.argument)
                        }
                    }
                }
            }
        }
        if (!found) Hint("No matches. Try a feature or a unit.")
    }
}

@Composable internal fun ActivityLevel(current: String, onChange: (String) -> Unit) {
    Heading("Activity level")
    Choices(listOf("Unset", "Not very active", "Lightly active", "Active", "Very active"), current.ifBlank { "Unset" }) { onChange(if (it == "Unset") "" else it) }
}

@Composable private fun Profile(app: App) {
    val data = app.data
    val today = LocalDate.now()
    val weight = data.currentWeight(today.toString())
    var name by rememberSaveable { mutableStateOf(data.pref("name")) }
    var initials by rememberSaveable { mutableStateOf(data.pref("initials")) }
    var height by rememberSaveable { mutableStateOf(data.pref("height")) }
    var birth by rememberSaveable { mutableStateOf(data.pref("birth")) }
    var activity by rememberSaveable { mutableStateOf(data.pref("activity")) }
    val measurements = profileMeasurements(height, birth, today.year)
    Page {
        Field("Display name", name) { name = it.take(40) }
        Field("Avatar initials", initials) { initials = it.filter(Char::isLetter).uppercase().take(2) }
        Field("Height (cm)", height, true) { height = it }
        Field("Birth year", birth, true) { birth = it }
        if (measurements == null) ErrorHint("Use a positive height and a birth year from 1900 to ${today.year}, or leave them blank.")
        ActivityLevel(activity) { activity = it }
        Item("Current weight", weight?.date.orEmpty(), weight?.let { data.weight(it.value) } ?: "Not logged") { app.open("Weight") }
        Action("Save profile", measurements != null) {
            val profile = requireNotNull(measurements) + mapOf("name" to name.trim(), "initials" to initials, "activity" to activity)
            app.save(data.copy(prefs = data.prefs + profile), "Profile saved") { app.back() }
        }
    }
}

@Composable private fun Preference(app: App, key: String, label: String, options: List<String>) {
    val data = app.data
    Text(label)
    Choices(options, data.pref(key, options.first())) { value ->
        if (key == "meal") app.save(data.copy(prefs = data.prefs + (key to value)), "Default meal updated") { app.meal = value }
        else app.pref(key, value)
    }
}

@Composable private fun DeviceOption(app: App, label: String, description: String, action: String) {
    val context = LocalContext.current
    Item(label, description) {
        val intent = Intent(action)
        if (action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS) intent.data = Uri.parse("package:${context.packageName}")
        try { context.startActivity(intent) } catch (_: ActivityNotFoundException) { app.message("Open Android settings on this device.") }
    }
}

@Composable private fun Preferences(app: App) {
    val data = app.data
    Page {
        when (app.route.title) {
            APPEARANCE -> {
                Group {
                    Preference(app, "appearance", "Theme", listOf("System", "Light", "Dark"))
                    Toggle("Larger text", data.pref("large") == "true") { app.pref("large", it.toString()) }
                    Toggle("High contrast", data.pref("contrast") == "true") { app.pref("contrast", it.toString()) }
                }
                Heading("Reduce distractions")
                Group {
                    Toggle("Show streak in header", data.pref("streak") != "false") { app.pref("streak", it.toString()) }
                    Item("Today shortcuts", "Choose which trackers appear") { app.open(DASHBOARD) }
                }
            }
            DASHBOARD -> {
                Group {
                    Toggle("Nutrition summary", data.pref("summary") != "false") { app.pref("summary", it.toString()) }
                    Toggle("Remaining energy", data.pref("remaining") != "false") { app.pref("remaining", it.toString()) }
                    Toggle("Meal previews", data.pref("mealPreviews") != "false") { app.pref("mealPreviews", it.toString()) }
                }
                Heading("Pinned trackers")
                Group { shortcuts.forEach { (key, label) -> Toggle(label, data.pref("pin:$key") == "true") { app.pref("pin:$key", it.toString()) } } }
            }
            UNITS -> {
                Group {
                    Preference(app, "energy", "Energy", listOf("kcal", "kJ"))
                    Preference(app, "weight", "Weight", listOf("kg", "lb"))
                    Preference(app, "length", "Measurements", listOf("cm", "in"))
                    Preference(app, "water", "Fluids", listOf("mL", "L"))
                    Preference(app, "glucose", "Glucose", listOf("mmol/L", "mg/dL"))
                    Preference(app, "week", "Week starts", listOf("Monday", "Sunday"))
                }
                Group {
                    Item("App language", value = "English")
                    DeviceOption(app, "Device language & region", Locale.getDefault().displayName, Settings.ACTION_LOCALE_SETTINGS)
                    DeviceOption(app, "Device date & time", "Android settings", Settings.ACTION_DATE_SETTINGS)
                }
            }
            LOGGING -> {
                Group {
                    Preference(app, "sort", "Search order", listOf("Recent", "Frequent", "Name"))
                    Preference(app, "portion", "Repeat portion", listOf("Last", "One"))
                    Preference(app, "meal", "Default meal", data.meals)
                    MealMacroDisplay(app)
                }
                Heading("Meal order")
                Group {
                    data.meals.forEach { meal -> Item(meal) { app.open("Edit meal", meal) } }
                    Item("Add meal") { app.open("Add meal") }
                }
                val archived = data.prefs.filter { it.key.startsWith("archivedMeal:") }.values.filterNot { it in data.meals }
                if (archived.isNotEmpty()) {
                    Heading("Archived meal slots")
                    Group { archived.forEach { meal -> Item(meal, "Restore meal") { app.open("Restore meal", meal) } } }
                }
                val library = data.foods.filter { it.archived && it.kind != "aggregate" }
                if (library.isNotEmpty()) {
                    Heading("Archived foods, meals & recipes")
                    Group {
                        library.forEach { food ->
                            Item(food.name, food.kind.replaceFirstChar(Char::uppercase), "Restore") {
                                app.save(data.restoreFood(food.id), "Restored ${food.name}")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun MealSlot(app: App) {
    val data = app.data
    val old = app.route.arg
    val editing = old in data.meals
    var name by rememberSaveable { mutableStateOf(old) }
    var position by rememberSaveable { mutableStateOf((if (editing) data.meals.indexOf(old) + 1 else data.meals.size + 1).toString()) }
    val remaining = data.meals - old
    val valid = name.isNotBlank() && remaining.none { it.equals(name.trim(), true) } && position.toIntOrNull() in 1..remaining.size + 1
    val today = LocalDate.now().toString()
    fun save(replacement: String?) {
        val meals = remaining.toMutableList()
        if (replacement != null) meals.add(position.toInt() - 1, replacement)
        val next = data.changeMeals(today, meals, old, replacement)
        val prefs = if (replacement == null) next.prefs + ("archivedMeal:$old" to old) else next.prefs - "archivedMeal:$old" - "archivedMeal:$replacement"
        app.save(next.copy(prefs = prefs), "Meals updated") {
            if (app.meal !in meals) app.meal = next.pref("meal", meals.first())
            app.back()
        }
    }
    Page {
        Field("Meal name", name) { name = it.take(40) }
        Field("Position (1 to ${remaining.size + 1})", position, true) { position = it }
        if (!valid) ErrorHint("Use a unique name and a position in range.")
        if (editing) Hint("Existing entries keep their original meal names.")
        Action(if (editing) "Save meal" else app.route.title, valid) { save(name.trim()) }
        if (editing && remaining.isNotEmpty()) {
            Hint("Archiving keeps old entries and turns off allocations that use this meal from today.")
            TextButton({ save(null) }) { Text("Archive meal") }
        }
    }
}

@Composable private fun Privacy(app: App) {
    val data = app.data
    val context = LocalContext.current
    val locked = data.pref("appLock") == "true"
    var lockError by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf("") }
    Page {
        Hint("Records stay in this app on this device. Anyone with access to the unlocked app can read them. CSV exports and reports are unencrypted. Review report text, display details and any screenshot before sharing.")
        Group {
            Toggle("App lock", locked) { enable ->
                lockError = if (!enable) "" else when (appLockCapability(context)) {
                    AppLockCapability.Available -> ""
                    AppLockCapability.NotEnrolled -> "Set up a PIN or biometrics in Android settings first."
                    AppLockCapability.Unavailable -> "Device authentication is unavailable. Check Android security settings."
                }
                if (lockError.isBlank()) app.pref("appLock", enable.toString())
            }
            if (lockError.isNotBlank()) {
                ErrorHint(lockError)
                DeviceOption(app, "Security settings", "Set up a screen lock", Settings.ACTION_SECURITY_SETTINGS)
            } else Hint("Require your device PIN, screen lock or biometrics when returning to plateit.")
            if (Build.VERSION.SDK_INT < 33 && !locked) {
                Toggle("Hide preview in Recents", data.pref("secureRecents") == "true") { app.pref("secureRecents", it.toString()) }
                Hint("On this Android version this also blocks screenshots.")
            }
            if (locked) Hint("App lock hides the Recents preview and blocks screenshots.")
        }
        Group {
            DeviceOption(app, "Permissions", "Android app settings", Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            Item("Report a problem", "Review diagnostic details") { app.open("Report a problem") }
            Item("Backup & transfer") { app.open("Backup & transfer") }
        }
        Group {
            Item("Reset preferences", "Keep diary, foods, goals and readings") { confirm = "Reset preferences" }
            val deleteLabel = if (data.example) "Clear example diary" else "Delete local diary"
            Item(deleteLabel, "Includes foods, goals, profile and saved recovery copy") { confirm = deleteLabel }
        }
    }
    if (confirm.isNotEmpty()) {
        val reset = confirm == "Reset preferences"
        val detail = if (reset) "Restore system theme, standard text, kcal, kg, mL and weeks starting Monday. Reset Today, logging preferences and shake reporting. Keep profile, meals and goals." else "All local records and the recovery copy will be deleted. Export a backup first. This cannot be undone."
        Confirm("$confirm?", detail, { confirm = "" }) {
            if (reset) {
                val prefs = data.prefs.filterNot { it.key in preferenceKeys || it.key.startsWith("pin:") }
                app.save(data.copy(prefs = prefs), "Preferences reset") { app.meal = data.meals.first() }
            } else app.erase()
            confirm = ""
        }
    }
}

@Composable fun SettingsScreen(app: App) {
    when (app.route.title) {
        in goalPages -> Goals(app)
        "Profile" -> Profile(app)
        "Privacy" -> Privacy(app)
        "My Premium" -> Page {
            Hint("Included with plateit. No subscription or payment required.")
            Group {
                Item("Custom daily targets") { app.open("Goals") }
                Item("History graphs") { app.open("Weight") }
                Item("Backup & transfer") { app.open("Backup & transfer") }
            }
        }
        APPEARANCE, UNITS, LOGGING, DASHBOARD -> Preferences(app)
        "Add meal", "Edit meal", "Restore meal" -> MealSlot(app)
        else -> Directory(app, app.route.title == "Settings")
    }
}
