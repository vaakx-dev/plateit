package plateit

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import java.time.DayOfWeek
import java.time.LocalDate

private val schedules = listOf("Default") + DayOfWeek.entries.map { it.name.lowercase().replaceFirstChar(Char::uppercase) }
internal const val MACRO_GOALS = "Calorie & macro goals"
internal const val MEAL_GOALS = "Calorie goals by meal"
internal const val NUTRIENT_GOALS = "Additional nutrient goals"
internal const val WEIGHT_GOALS = "Weight & activity"
internal const val FITNESS = "Fitness goals"
internal val goalPages = setOf(MACRO_GOALS, MEAL_GOALS, NUTRIENT_GOALS, WEIGHT_GOALS, FITNESS, "Goals", "Goal history")

private fun Diary.targetText(goal: Goal?) = when {
    goal == null || goal.removed -> "Track only"
    else -> goal.nutrients["kcal"]?.let { energy(it) } ?: "Nutrients only"
}

@Composable fun Goals(app: App) {
    val data = app.data
    val today = LocalDate.now().toString()
    when (app.route.title) {
        WEIGHT_GOALS -> WeightGoals(app, today)
        FITNESS -> FitnessGoals(app)
        MACRO_GOALS, MEAL_GOALS, NUTRIENT_GOALS -> Page {
            var date by rememberSaveable { mutableStateOf(app.route.arg.ifBlank { today }) }
            Heading("Effective from")
            DateButton(LocalDate.parse(date)) { date = it.toString() }
            when (app.route.title) {
                MACRO_GOALS -> MacroGoals(app, date)
                MEAL_GOALS -> MealGoals(app, date)
                else -> NutrientGoals(app, date)
            }
        }
        "Goal history" -> Page {
            if (data.goals.isEmpty()) Hint("Set a target to start your history.")
            data.goals.sortedByDescending { it.date }.groupBy { it.date }.forEach { (date, changes) ->
                Heading(date)
                Group {
                    changes.forEach { goal ->
                        val details = goal.nutrients.filterKeys { it != "kcal" }.map { (k, v) -> "${nutrientName(k)} ${data.value(k, v)}" } +
                            goal.meals.map { (k, v) -> "$k ${(v * 100).fmt()}%" }
                        Item(schedules[goal.weekday], details.joinToString(" · "), if (goal.removed && goal.weekday > 0) "Use default" else data.targetText(goal))
                    }
                }
            }
        }
        else -> Page {
            val active = data.goal(today)
            val progress = data.weightProgress(today)
            val current = progress.current
            Heading("Weight")
            Group {
                Item("Starting weight", progress.startDate.orEmpty(), progress.starting?.let(data::weight) ?: "Unset") { app.open(WEIGHT_GOALS) }
                Item("Current weight", current?.date.orEmpty(), current?.let { data.weight(it.value) } ?: "Not logged") { app.open("Weight") }
                Item("Goal weight", data.pref("activity"), data.pref("goalWeight").positive()?.let(data::weight) ?: "Unset") { app.open(WEIGHT_GOALS) }
                Item("Weekly change", value = data.pref("rate").toDoubleOrNull()?.let { if (it == 0.0) "Maintain" else data.weight(it) } ?: "Unset") { app.open(WEIGHT_GOALS) }
            }
            Heading("Nutrition")
            Group {
                Item(MACRO_GOALS, "Default and custom days", data.targetText(active.takeIf { it.nutrients.isNotEmpty() })) { app.open(MACRO_GOALS) }
                Item(MEAL_GOALS, value = if (data.mealSchedule(today)?.meals.isNullOrEmpty()) "Off" else "On") { app.open(MEAL_GOALS) }
                Item(NUTRIENT_GOALS, "Fibre, sodium, vitamins and minerals") { app.open(NUTRIENT_GOALS) }
                Item("Goal history") { app.open("Goal history") }
            }
            Item(FITNESS, "Workouts, duration and exercise energy") { app.open(FITNESS) }
        }
    }
}

@Composable private fun MacroGoals(app: App, date: String) {
    val data = app.data
    var schedule by rememberSaveable { mutableStateOf(schedules.first()) }
    val day = schedules.indexOf(schedule)
    val override = data.scheduled(date, day)
    val base = override ?: data.scheduled(date, 0) ?: Goal(date)
    var mode by rememberSaveable(day, date) { mutableStateOf(if (macros.any { it in base.nutrients }) GoalMode.Grams else GoalMode.Energy) }
    fun grams(values: Nutrients) = values.filterKeys { it in macros }.mapValues { it.value.fmt(6) }
    fun energyField(kcal: Double?) = kcal?.let { (it * data.factor()).fmt(6) }.orEmpty()
    var fields by rememberSaveable(day, date) { mutableStateOf(grams(base.nutrients)) }
    var energy by rememberSaveable(day, date) { mutableStateOf(energyField(base.nutrients["kcal"])) }
    val estimate = if (mode == GoalMode.Estimate) data.maintenance(LocalDate.now()) else null
    var manual by rememberSaveable(day, date) { mutableStateOf<String?>(null) }
    val input = if (mode == GoalMode.Estimate) manual ?: energyField(estimate?.kcal) else energy
    val rate = data.pref("rate").toDoubleOrNull()
    val result = macroGoal(mode, input.goalNumber()?.div(data.factor()), fields, rate, base.nutrients)
    val unit = data.pref("energy", "kcal")
    Choices(schedules, schedule) { schedule = it }
    if (day != 0 && override == null) Hint("Using the default until you save a custom target.")
    Choices(GoalMode.entries.map { it.name }, mode.name) { name ->
        val next = GoalMode.valueOf(name)
        if (next != mode) {
            val source = result?.takeIf { mode != GoalMode.Energy } ?: base.nutrients
            if (next == GoalMode.Grams) fields = grams(source)
            if (next == GoalMode.Percent) fields = source.macroShares().displaySplit(100.0)
            if (mode == GoalMode.Grams && result != null) energy = energyField(result["kcal"])
            mode = next
        }
    }
    if (mode == GoalMode.Estimate) {
        if (estimate == null) Hint("Enter maintenance yourself, or add a current weight, height, adult birth year and activity level for an estimate.")
        else Hint("Profile estimate: ${data.energy(estimate.kcal)}/day. Mifflin-St Jeor midpoint of female and male estimates, age about ${estimate.age}, ${data.pref("activity").lowercase()} (×${estimate.activityFactor}). Adjust maintenance below.")
        Hint("Daily target = maintenance + weekly change × 7,700 kcal/kg ÷ 7. Actual needs vary. Review before saving.")
        Item("Weekly change", value = rate?.let { data.weight(it) } ?: "Set a rate") { app.open(WEIGHT_GOALS) }
    }
    if (mode != GoalMode.Grams) Field(if (mode == GoalMode.Estimate) "Maintenance ($unit/day)" else "Energy ($unit)", input, true) {
        if (mode == GoalMode.Estimate) manual = it else energy = it
    }
    if (mode == GoalMode.Grams || mode == GoalMode.Percent) {
        Hint("Carbs and protein supply 4 kcal/g, fat 9 kcal/g.")
        macros.forEach { key ->
            Field("${nutrientName(key)} (${if (mode == GoalMode.Percent) "%" else "g"})", fields[key].orEmpty(), true) { fields = fields + (key to it) }
        }
        if (mode == GoalMode.Percent) Hint("${fields.values.sumOf { it.goalNumber() ?: 0.0 }.fmt(4)}% of 100%. Enter all three percentages.")
        else Hint("Enter all three amounts. Use 0 for none.")
    } else if (base.nutrients.keys.any { it in macros }) {
        Hint(if (mode == GoalMode.Estimate) "Keeps your current macro percentages." else "This energy-only target will clear macro targets for this schedule.")
    }
    Heading("Preview")
    if (result == null) Hint("Enter a positive daily total and check the values above.") else Group {
        Item(schedule, date, data.energy(result.getValue("kcal")))
        if (macros.any { it in result }) MacroText(result, false)
    }
    val caution = mode == GoalMode.Estimate && result != null && rate != null && estimateNeedsReview(result.getValue("kcal"), rate)
    var reviewed by remember(day, date, mode, input, rate) { mutableStateOf(false) }
    if (caution) {
        Hint("Targets below 1,200 kcal/day or changes over 1 kg/week may be unsafe. Review with a qualified health professional.")
        Toggle("I’ve reviewed this estimate", reviewed) { reviewed = it }
    }
    Action("Save goals", result != null && (!caution || reviewed)) {
        app.save(data.macroGoals(date, day, requireNotNull(result)), "Goals updated") { app.back() }
    }
    val active = data.activeGoals(date)
    if (day == 0 && active.isNotEmpty() || day != 0 && override != null) {
        val label = if (day == 0) "Track without targets" else "Remove override"
        if (day == 0) Hint("Tracking without targets clears active daily and weekday targets from this date. Later scheduled changes still apply.")
        TextButton({
            val changes = active.filter { day == 0 || it.weekday == day }.map { Goal(date, it.weekday, removed = true) }
            app.save(data.reviseGoals(changes), "Goals updated") { app.back() }
        }) { Text(label) }
    }
}

@Composable private fun MealGoals(app: App, date: String) {
    val data = app.data
    val goal = data.mealSchedule(date)
    if (goal == null) {
        Item("Set a daily energy target first") { app.open(MACRO_GOALS, date) }
        MealMacroDisplay(app)
        return
    }
    val energy = goal.nutrients.getValue("kcal")
    val unit = data.pref("energy", "kcal")
    var enabled by rememberSaveable(date) { mutableStateOf(goal.meals.isNotEmpty()) }
    var mode by rememberSaveable(date) { mutableStateOf("Percent") }
    val total = if (mode == "Percent") 100.0 else (energy * data.factor()).fmt(0).toDouble()
    val suffix = if (mode == "Percent") "%" else unit
    val initial = data.meals.associateWith { goal.meals[it] ?: 0.0 }.displaySplit(total)
    var fields by rememberSaveable(date, mode) { mutableStateOf(initial) }
    Toggle("Enable meal goals", enabled) { enabled = it }
    val shares = if (fields == initial && goal.meals.isNotEmpty() && data.meals.containsAll(goal.meals.keys)) goal.meals else fields.splitTarget(total)
    if (enabled) {
        Choices(listOf("Percent", unit), mode) { mode = it }
        Item("${schedules[goal.weekday]} daily total", value = data.energy(energy))
        data.meals.forEach { meal -> Field("$meal ($suffix)", fields[meal].orEmpty(), true) { fields = fields + (meal to it) } }
        val remaining = total - fields.values.sumOf { it.goalNumber() ?: 0.0 }
        Hint("Unallocated: ${remaining.signedAmount(4)} $suffix. Meal shares scale with each day's energy target.")
        if (shares == null) Hint("Enter a non-negative amount for every meal and match the daily total.")
    }
    Action("Save meal goals", !enabled || shares != null) {
        app.save(data.allocate(date, if (enabled) requireNotNull(shares) else emptyMap()), "Meal goals updated") { app.back() }
    }
    MealMacroDisplay(app)
}

@Composable internal fun MealMacroDisplay(app: App) {
    Heading("Meal macros")
    Choices(listOf("Off", "Grams", "Percent"), app.data.pref("mealMacros", "Off")) { app.pref("mealMacros", it) }
}

@Composable private fun NutrientGoals(app: App, date: String) {
    val data = app.data
    val base = data.scheduled(date, 0) ?: Goal(date)
    val keys = units.keys - macros.toSet()
    var fields by rememberSaveable(date) { mutableStateOf(base.nutrients.filterKeys { it in keys }.mapValues { it.value.fmt(6) }) }
    Hint("Applies to all days. Leave a target blank to unset it.")
    keys.forEach { key ->
        val limit = if (key in setOf("sodium", "saturated", "trans", "sugar", "added sugar", "cholesterol")) " limit" else ""
        Field("${nutrientName(key)}$limit (${units[key]})", fields[key].orEmpty(), true) { fields = fields + (key to it) }
    }
    val values = fields.filterValues { it.isNotBlank() }
    val valid = values.values.all { it.goalNumber() != null }
    if (!valid) Hint("Use non-negative numbers or leave fields blank.")
    Action("Save nutrient goals", valid) {
        val targets = values.mapValues { requireNotNull(it.value.goalNumber()) }
        val updated = data.nutrientGoals(date, keys, targets)
        if (updated === data) app.back() else app.save(updated, "Nutrient goals updated") { app.back() }
    }
}

@Composable private fun WeightGoals(app: App, today: String) {
    val data = app.data
    val unit = data.pref("weight", "kg")
    val starting = data.pref("startWeight").positive()
    val target = data.pref("goalWeight").positive()
    val rate = data.pref("rate").toDoubleOrNull()
    val magnitude = rate?.let { kotlin.math.abs(it) }?.takeIf { it > 0 }
    var start by rememberSaveable { mutableStateOf(data.weightInput(starting)) }
    var date by rememberSaveable {
        val first = data.weightProgress(today).startDate
        mutableStateOf(first?.takeIf { runCatching { LocalDate.parse(it) }.isSuccess } ?: today)
    }
    var goal by rememberSaveable { mutableStateOf(data.weightInput(target)) }
    var choice by rememberSaveable { mutableStateOf(when { rate == null -> "Unset"; rate < 0 -> "Lose"; rate > 0 -> "Gain"; else -> "Maintain" }) }
    var change by rememberSaveable { mutableStateOf(data.weightInput(magnitude)) }
    var activity by rememberSaveable { mutableStateOf(data.pref("activity")) }
    val weekly = when (choice) {
        "Unset" -> null
        "Maintain" -> 0.0
        else -> data.editedWeight(change, magnitude)?.let { if (choice == "Lose") -it else it }
    }
    val startKg = data.editedWeight(start, starting)
    val goalKg = data.editedWeight(goal, target)
    val valid = (start.isBlank() || startKg != null && date <= today) && (goal.isBlank() || goalKg != null) && (choice == "Unset" || weekly != null)
    Page {
        Field("Starting weight ($unit)", start, true) { start = it }
        if (start.isNotBlank()) { Heading("Starting date"); DateButton(LocalDate.parse(date)) { date = it.toString() } }
        else Hint("Uses your earliest recorded weight when blank.")
        Field("Goal weight ($unit)", goal, true) { goal = it }
        Heading("Weekly change")
        Choices(listOf("Unset", "Maintain", "Lose", "Gain"), choice) { choice = it }
        if (choice == "Gain" || choice == "Lose") Field("$unit per week", change, true) { change = it }
        ActivityLevel(activity) { activity = it }
        if (!valid) Hint("Enter positive weights and a starting date no later than today.")
        Action("Save weight goals", valid) {
            val fields = mapOf(
                "startWeight" to startKg?.toString(), "startDate" to date.takeIf { startKg != null },
                "goalWeight" to goalKg?.toString(), "rate" to weekly?.toString(), "activity" to activity
            )
            val prefs = (data.prefs - fields.keys) + fields.mapNotNull { (key, value) -> value?.let { key to it } }
            app.save(data.copy(prefs = prefs), "Weight goals saved") { app.back() }
        }
    }
}

@Composable private fun FitnessGoals(app: App) {
    val data = app.data
    var count by rememberSaveable { mutableStateOf(data.pref("workouts")) }
    var minutes by rememberSaveable { mutableStateOf(data.pref("minutes")) }
    var adjust by rememberSaveable { mutableStateOf(data.pref("exercise") == "true") }
    val valid = listOf(count, minutes).all { it.isBlank() || (it.toIntOrNull() ?: 0) > 0 }
    Page {
        Field("Workouts per week", count, true) { count = it }
        Field("Minutes per workout", minutes, true) { minutes = it }
        Toggle("Add exercise energy to daily goal", adjust) { adjust = it }
        Hint("Only logged workout energy counts. Steps do not add energy.")
        if (!valid) Hint("Enter positive whole numbers or leave fields blank.")
        Action("Save fitness goals", valid) {
            app.save(data.copy(prefs = data.prefs + mapOf("workouts" to count, "minutes" to minutes, "exercise" to adjust.toString())), "Fitness goals saved") { app.back() }
        }
    }
}
