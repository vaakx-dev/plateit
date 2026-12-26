package plateit

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.abs

@Composable fun DayPicker(app: App) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        IconButton({ app.date = app.date.minusDays(1) }) { Icon(Icons.Outlined.ChevronLeft, "Previous day") }
        DateButton(app.date) { app.date = it }
        IconButton({ app.date = app.date.plusDays(1) }) { Icon(Icons.Outlined.ChevronRight, "Next day") }
    }
    if (app.date != LocalDate.now()) TextButton({ app.date = LocalDate.now() }) { Text("Return to today") }
}

private val shortDate = DateTimeFormatter.ofPattern("EEE, d MMM")

@Composable private fun Week(app: App, days: Map<String, List<Entry>>) {
    val date = app.date
    val today = LocalDate.now()
    val start = if (date in today.minusDays(6)..today) today.minusDays(6)
        else app.data.weekStart(date)
    Row(Modifier.fillMaxWidth()) {
        repeat(7) {
            val day = start.plusDays(it.toLong())
            val current = date == day
            val rows = days[day.toString()].orEmpty()
            val logged = rows.any { !it.planned }
            val status = when { logged -> "Logged"; rows.isNotEmpty() -> "Planned"; else -> "Not logged" }
            val tint = if (current) colors.onPrimary else colors.onBackground
            Column(Modifier.weight(1f).background(if (current) colors.primary else Color.Transparent, shape)
                .clickable { app.date = day }.semantics(mergeDescendants = true) {
                    selected = current
                    contentDescription = "${day.format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy"))}, $status"
                }.padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(day.format(DateTimeFormatter.ofPattern("EEE")), fontSize = 12.sp, color = tint)
                Text(day.dayOfMonth.toString(), fontWeight = FontWeight.Bold, color = tint)
                if (rows.isEmpty()) Spacer(Modifier.size(16.dp))
                else Icon(if (logged) Icons.Outlined.Check else Icons.Outlined.Schedule, null, Modifier.size(16.dp), tint)
            }
        }
    }
}

private fun Diary.energyOf(rows: List<Entry>) = Consumption(rows).complete("kcal")?.let(::energy) ?: "Unknown"

@Composable private fun Summary(app: App, entries: List<Entry>, goals: Nutrients) {
    val data = app.data
    val totals = Consumption(entries)
    val kcal = totals.complete("kcal")
    val target = goals["kcal"]
    Group {
        Item(if (data.pref("energy") == "kJ") "Energy" else "Calories") { app.open("Nutrition") }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (entries.isEmpty()) "Not logged" else kcal?.let(data::energy) ?: "Unknown", Modifier.weight(1f), fontSize = 23.sp, fontWeight = FontWeight.Bold)
            if (target != null && kcal != null && data.pref("remaining") != "false") {
                Text(data.energy(abs(target - kcal)) + if (target >= kcal) " left" else " over", Modifier.widthIn(max = 132.dp))
            }
        }
        if (target != null) {
            val base = data.goal(app.date.toString()).nutrients["kcal"]
            Hint("Goal ${data.energy(target)}" + if (base != null && base != target) " (${data.energy(base)} + ${data.energy(target - base)} exercise)" else "")
            if (target > 0 && kcal != null) LinearProgressIndicator(progress = { (kcal / target).toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            macros.forEachIndexed { i, key -> Column(Modifier.weight(1f)) {
                Text(key.replaceFirstChar { it.uppercase() }, fontSize = 13.sp)
                val goal = goals[key]
                val amount = totals.complete(key)
                if (goal != null && goal > 0 && amount != null) LinearProgressIndicator(progress = { (amount / goal).toFloat().coerceIn(0f, 1f) }, color = macroColors[i], modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
                Text((amount?.fmt() ?: "Unknown") + (goal?.let { " / ${it.fmt()}" } ?: "") + " g", color = macroColors[i])
            } }
        }
        if (entries.any { !it.food.nutrients.keys.containsAll(macros) }) Hint("Partial nutrient data")
        Spacer(Modifier.height(8.dp))
    }
}

@Composable private fun Plans(app: App, rows: List<Entry>, dashboard: Boolean) {
    val data = app.data
    val plans = rows.filter { it.planned }
    if (plans.isEmpty()) return
    Group {
        Item("Planned, not eaten", value = data.energyOf(plans))
        if (plans.size < rows.size) Item("Projected total", value = data.energyOf(rows))
        if (!dashboard && app.date <= LocalDate.now()) {
            TextButton({ app.save(confirmDayPlans(data, app.date, LocalDate.now()), "Plans confirmed") }) { Text("Confirm all as eaten") }
        }
    }
}

@Composable private fun Meal(app: App, slot: String, rows: List<Entry>, yesterday: List<Entry>, dashboard: Boolean, target: Double?, select: () -> Unit) {
    val data = app.data
    val active = slot in data.meals
    val eaten = rows.filterNot { it.planned }
    val plans = rows.filter { it.planned }
    var repeat by rememberSaveable(app.date, slot) { mutableStateOf(false) }
    fun repeatMeal() {
        val change = transferEntries(yesterday, TransferMode.Copy, app.date, LocalDate.now())
        app.save(change.applyTo(data), "Meal repeated") { repeat = false }
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).clickable {
            when { rows.isEmpty() -> app.log(slot); dashboard -> app.open("Diary"); else -> select() }
        }.heightIn(min = 48.dp), verticalArrangement = Arrangement.Center) {
            Text(slot, fontWeight = FontWeight.Medium)
            if (rows.isEmpty()) Hint("Not logged")
            else if (dashboard) Hint((if (rows.first().planned) "Planned: " else "") + rows.first().food.name + if (rows.size > 1) " + ${rows.size - 1} more" else "")
            if (target != null) Hint("Goal ${data.energy(target)}")
            if (plans.isNotEmpty()) Hint("Planned ${data.energyOf(plans)}")
        }
        if (eaten.isNotEmpty()) Text(data.energyOf(eaten), Modifier.widthIn(max = 105.dp), fontSize = 12.sp)
        if (active) IconButton({ app.log(slot) }) { Icon(Icons.Outlined.Add, "Add to $slot") }
    }
    if (dashboard) return
    val macroView = data.pref("mealMacros")
    if (macroView in listOf("Grams", "Percent") && eaten.isNotEmpty()) {
        val consumption = Consumption(eaten)
        val values = consumption.totals.filterKeys { consumption.unknown(it) == 0 }
        MacroText(values, macroView == "Percent")
    }
    rows.forEach { entry ->
        val detail = if (entry.food.kind == "aggregate") entry.food.source else "${entry.amount.fmt(3)} × ${entry.food.serving}"
        Item(entry.food.name, (if (entry.planned) "Planned · " else "") + detail, data.energyOf(listOf(entry))) { app.open("Portion", entry.id) }
        if (entry.planned && app.date <= LocalDate.now()) TextButton({
            app.save(data.confirmPlans(app.date, LocalDate.now(), setOf(entry.id)), "Marked eaten")
        }) { Text("Confirm eaten") }
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        if (rows.isNotEmpty()) TextButton(select) { Text("Meal actions") }
        if (active && yesterday.isNotEmpty()) TextButton({ if (rows.isEmpty()) repeatMeal() else repeat = true }) { Text("Repeat yesterday") }
    }
    if (repeat && yesterday.isNotEmpty()) Confirm("Repeat $slot?", "$slot already has entries. Add ${yesterday.size} more (${data.energyOf(yesterday)})?", { repeat = false }, ::repeatMeal)
}

@Composable private fun DiaryNote(app: App, dismiss: () -> Unit) {
    val data = app.data
    val date = app.date.toString()
    var note by rememberSaveable(date) { mutableStateOf(data.notes[date].orEmpty()) }
    AlertDialog(dismiss, title = { Heading("Day note") }, text = {
        OutlinedTextField(note, { note = it }, minLines = 3, maxLines = 8, label = { Text("Note") })
    }, dismissButton = { TextButton(dismiss) { Text("Cancel") } }, confirmButton = {
        TextButton({
            val notes = if (note.isBlank()) data.notes - date else data.notes + (date to note.trim())
            app.save(data.copy(notes = notes, complete = data.complete - date), "Note saved", done = dismiss)
        }, enabled = note != data.notes[date].orEmpty() && !app.busy) { Text("Save") }
    })
}

@Composable private fun Bulk(app: App, rows: List<Entry>, dismiss: () -> Unit) {
    val data = app.data
    var ids by rememberSaveable { mutableStateOf(rows.map { it.id }) }
    val chosen = rows.filter { it.id in ids }
    var action by rememberSaveable { mutableStateOf("Copy") }
    var destination by rememberSaveable { mutableStateOf(app.date.plusDays(1)) }
    var slot by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf(rows.first().meal) }
    val mode = TransferMode.entries.find { it.name == action }
    val aggregate = chosen.any { it.food.kind == "aggregate" }
    val transfer = if (mode != null && chosen.isNotEmpty() && !aggregate) transferEntries(chosen, mode, destination, LocalDate.now(), slot) else null
    val valid = when {
        chosen.isEmpty() -> false
        action == "Delete" -> true
        aggregate -> false
        action == "Save meal" -> name.isNotBlank()
        else -> transfer != null && transfer.rows != chosen && transfer.rows.all { it.meal in data.meals }
    }
    AlertDialog(dismiss, shape = shape, title = { Heading("${chosen.size} selected") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            rows.forEach { entry ->
                val selected = entry.id in ids
                Row(Modifier.fillMaxWidth().toggleable(selected, role = Role.Checkbox) { ids = if (it) ids + entry.id else ids - entry.id }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(selected, null)
                    Column(Modifier.padding(start = 10.dp)) {
                        Text(entry.food.name)
                        Hint("${entry.meal} · ${entry.amount.fmt(3)} × ${entry.food.serving}" + if (entry.planned) " · Planned" else "")
                    }
                }
            }
            Choices(TransferMode.entries.map { it.name } + listOf("Save meal", "Delete"), action) { action = it }
            when {
                aggregate && action != "Delete" -> Hint("Imported totals can only be deleted. Select individual foods to continue.")
                mode != null -> {
                    DateButton(destination) { destination = it }
                    Choices(listOf("Keep original") + data.meals, slot ?: "Keep original") { slot = it.takeUnless { label -> label == "Keep original" } }
                    if (transfer != null) {
                        val plans = transfer.rows.count { it.planned }
                        Text("${transfer.rows.map { it.meal }.distinct().joinToString()} · ${data.energyOf(chosen)}")
                        Hint("$plans planned · ${chosen.size - plans} eaten")
                        if (!valid) Hint("Choose a different date or an active meal.")
                        if (transfer.hasDuplicates(data)) Text("Matching food already at destination.")
                    }
                }
                action == "Save meal" -> Field("Meal name", name) { name = it }
                else -> Text("Remove selected entries from ${app.date.format(shortDate)}?")
            }
        }
    }, dismissButton = { TextButton(dismiss) { Text("Cancel") } }, confirmButton = {
        TextButton({
            val next = when (action) {
                "Delete" -> data.copy(entries = data.entries.filterNot { it.id in ids })
                "Save meal" -> data.saveMeal(name, chosen)
                else -> requireNotNull(transfer).applyTo(data)
            }
            app.save(next, if (action == "Save meal") "Meal saved" else "Diary updated") {
                dismiss()
                if (transfer != null) app.date = destination
            }
        }, enabled = valid && !app.busy) { Text(action) }
    })
}

@Composable fun DiaryScreen(app: App) {
    val data = app.data
    val date = app.date.toString()
    val dashboard = app.route.title == "Today"
    val days = remember(data.entries) { data.entries.groupBy { it.date } }
    if (app.route.title == "Streak") {
        val count = streak(data)
        Page {
            Heading(if (count == 1) "1 day" else "$count consecutive days")
            Hint("Days with food logged through today. Plans do not count.")
            Week(app, days)
            Action("View diary") { app.open("Diary") }
        }
        return
    }
    if (app.route.arg == "planner") { PlannerScreen(app); return }
    val entries = days[date].orEmpty()
    val yesterday = days[app.date.minusDays(1).toString()].orEmpty().filterNot { it.planned || it.food.kind == "aggregate" }
    val goals = data.targets(date)
    var note by rememberSaveable(date) { mutableStateOf(false) }
    var bulk by rememberSaveable(date) { mutableStateOf(listOf<String>()) }
    Page {
        if (data.example) Item("Example diary", "Clear examples to start your own diary") { app.open("Privacy") }
        DayPicker(app)
        if (dashboard) {
            Week(app, days)
            if (data.pref("summary") != "false") Summary(app, entries.filterNot { it.planned }, goals)
        } else {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton({ app.open("Diary", "planner") }) { Text("Plan week") }
                if (entries.isNotEmpty()) TextButton({ bulk = entries.map { it.id } }) { Text("Select entries") }
                TextButton({ note = true }) { Text("Day note") }
            }
            data.notes[date]?.let { Hint(it) }
        }
        Plans(app, entries, dashboard)
        if (!dashboard || data.pref("mealPreviews") != "false") {
            if (dashboard) Item("Meals", value = "View diary") { app.open("Diary") }
            val slots = (data.meals + entries.map { it.meal }).distinct()
            Group {
                slots.forEachIndexed { index, slot ->
                    if (index > 0) HorizontalDivider()
                    val rows = entries.filter { it.meal == slot }
                    val target = data.goal(date).meals[slot]?.let { ratio -> goals["kcal"]?.times(ratio) }
                    Meal(app, slot, rows, yesterday.filter { it.meal == slot }, dashboard, target) { bulk = rows.map { it.id } }
                }
            }
        }
        if (dashboard) {
            val pins = shortcuts.filterKeys { data.pref("pin:$it") == "true" }
            if (pins.isNotEmpty()) Group {
                val readings = data.readings.filter { it.date == date }.groupBy { it.kind }
                pins.forEach { (kind, label) ->
                    val records = readings[kind].orEmpty()
                    val latest = records.maxWithOrNull(readingOrder)
                    val value = when {
                        kind == "fast" && app.date == LocalDate.now() && data.pref("fastStart").isNotEmpty() -> "In progress"
                        latest == null -> "Not logged"
                        kind == "exercise" || kind == "water" -> data.amountText(latest.copy(value = records.sumOf { it.value }))
                        else -> data.amountText(latest)
                    }
                    Item(label, value = value) { app.open(if (kind == "weight") "Weight" else "Track", kind) }
                }
            }
            Item("Customise Today") { app.open("Today & shortcuts") }
        } else if (app.date <= LocalDate.now() && entries.any { !it.planned }) {
            val complete = date in data.complete
            Action(if (complete) "Reopen completed day" else "Complete day") {
                app.save(data.copy(complete = if (complete) data.complete - date else data.complete + date), "Day updated")
            }
        }
    }
    if (note) DiaryNote(app) { note = false }
    val chosen = entries.filter { it.id in bulk }
    if (chosen.isNotEmpty()) Bulk(app, chosen) { bulk = emptyList() }
}
