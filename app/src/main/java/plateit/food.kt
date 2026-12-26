package plateit

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.saveable.Saver
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.LocalDate

val units = (macros + listOf("saturated", "trans", "polyunsaturated", "monounsaturated", "sugar", "added sugar", "fibre")).associateWith { "g" } +
    listOf("cholesterol", "sodium", "potassium", "iron", "calcium", "magnesium", "zinc", "vitamin C").associateWith { "mg" } +
    listOf("vitamin A", "vitamin B12", "vitamin D", "folate").associateWith { "µg" }
fun Diary.value(key: String, amount: Double?) = when { amount == null -> "Unknown"; key == "kcal" -> energy(amount); else -> "${amount.fmt(2)} ${units[key].orEmpty()}" }
fun Diary.factor() = if (pref("energy") == "kJ") 4.184 else 1.0

internal data class Selection(val food: Food, val quantity: Quantity = Quantity("1")) {
    fun portion() = quantity.portion(food)
}

private val selectionSaver = Saver<List<Selection>, String>(
    save = { json.toJson(it) }, restore = { json.fromJson(it, Array<Selection>::class.java).toList() }
)

internal class FoodSession {
    var multi by mutableStateOf(false)
    var basket by mutableStateOf(emptyList<Selection>())
    var draft: Food? = null
}

internal class FoodSessions : ViewModel() {
    private var owner = ""
    private var current = FoodSession()

    fun forRoute(key: String): FoodSession {
        if (owner != key) {
            owner = key
            current = FoodSession()
        }
        return current
    }
}

@Composable internal fun foodSession(app: App): FoodSession {
    val activity = LocalActivity.current as ComponentActivity
    val key = app.stack.lastOrNull { it.title == "Log food" || it.title == "Library" }?.key ?: app.route.key
    return remember(activity, key) { ViewModelProvider(activity)[FoodSessions::class.java].forRoute(key) }
}

@Composable fun FoodScreen(app: App) {
    val data = app.data
    val library = remember(data, app.catalogue) { FoodLibrary(data, app.catalogue) }
    val route = app.route
    when (route.title) {
        "Log food", "Library" -> Search(app, library)
        "Portion" -> {
            val existing = data.entries.find { it.id == route.arg }
            val food = existing?.food ?: library.foods[route.arg]
            if (food == null) Item("Entry unavailable") { app.back() }
            else PortionEditor(app, food, existing, existing?.amount ?: library.amount(food))
        }
        else -> {
            val scanned = app.stack.dropLast(1).lastOrNull()?.title == "Barcode"
            val draft = if (scanned) foodSession(app).draft else null
            Column {
                if (route.title == "Food") LabelReference()
                FoodEditor(app, draft ?: library.foods[route.arg], library, scanned)
            }
        }
    }
}

internal fun App.addPortions(portions: List<Portion>) {
    val today = LocalDate.now()
    val status = if (date > today) "planned for" else "added to"
    save(data.withPortions(portions, date, meal, today), "${portions.size} $status $meal") { back() }
}

@Composable private fun Search(app: App, library: FoodLibrary) {
    var query by rememberSaveable { mutableStateOf("") }
    val tabs = listOf("Foods", "My meals", "My recipes", "My foods")
    var tab by rememberSaveable { mutableStateOf(app.route.arg.takeIf { it in tabs } ?: tabs.first()) }
    val session = foodSession(app)
    var multi by session::multi
    var review by rememberSaveable { mutableStateOf(false) }
    var basket by session::basket
    var favourites by rememberSaveable { mutableStateOf(false) }
    var limit by rememberSaveable { mutableIntStateOf(20) }
    val data = app.data
    val matches = remember(library, query, tab, favourites) { library.search(query, tab, favourites) }
    val create = when (tab) { "My meals" -> "Meal"; "My recipes" -> "Recipe"; else -> "Food" }
    Page {
        Choices(data.meals, app.meal) { app.meal = it }
        Field("Food name or barcode", query) { query = it; limit = 20 }
        CaptureActions(app) { query = it; limit = 20 }
        Choices(tabs, tab) { tab = it; limit = 20 }
        if (!multi) Choices(listOf("Create ${create.lowercase()}", "Quick add"), "") {
            if (it == "Quick add") app.open(it) else app.open(create, query.trim())
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(favourites, { favourites = !favourites }, { Text("Favourites") }, shape = shape)
            FilterChip(multi, { if (basket.isEmpty()) multi = !multi else review = true }, { Text("Multi-add") }, shape = shape)
        }
        if (basket.isNotEmpty()) Action("Review selections (${basket.size})") { review = true }
        if (matches.isEmpty()) {
            if (favourites) Item("Show all results") { favourites = false }
            else if (multi) Hint("No matches. Try another name or barcode.")
            else Hint("No matches. Create a private ${create.lowercase()} above.")
        } else Group {
            matches.take(limit).forEachIndexed { index, food ->
                val amount = library.amount(food)
                val selected = basket.any { it.food.id == food.id }
                val energy = data.value("kcal", food.nutrients["kcal"]?.times(amount))
                val serving = if (amount == 1.0) food.serving else "${amount.fmt(4)} × ${food.serving}"
                if (index > 0) HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        Item(food.name, "$energy · $serving · ${food.source}") {
                            if (multi) {
                                if (!selected) basket = basket + Selection(food, Quantity(amount.input()))
                                review = true
                            } else app.open("Portion", food.id)
                        }
                    }
                    IconButton({
                        if (!multi) app.addPortions(listOf(Portion(food, amount)))
                        else if (selected) basket = basket.filterNot { it.food.id == food.id }
                        else basket = basket + Selection(food, Quantity(amount.input()))
                    }) {
                        if (multi && selected) Icon(Icons.Outlined.Check, "Deselect ${food.name}")
                        else Icon(Icons.Outlined.Add, "Add ${food.name}")
                    }
                }
            }
        }
        if (matches.size > limit) Action("Show more") { limit += 20 }
    }
    if (review && basket.isNotEmpty()) {
        val portions = basket.mapNotNull { it.portion() }
        val valid = portions.size == basket.size
        AlertDialog(onDismissRequest = { review = false }, shape = shape,
            title = { Heading("${app.meal} · ${app.date}") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SelectionEditor(basket) { basket = it; if (it.isEmpty()) review = false }
                    if (valid) Heading(data.value("kcal", portions.batch()["kcal"]))
                    TextButton({ basket = emptyList(); review = false; multi = false }) { Text("Clear selections") }
                }
            },
            dismissButton = { TextButton({ review = false }) { Text("Keep selecting") } },
            confirmButton = { TextButton({ app.addPortions(portions) }, enabled = valid) {
                Text(if (app.date > LocalDate.now()) "Plan portions" else "Add to diary")
            } }
        )
    }
}

@Composable private fun SelectionEditor(items: List<Selection>, change: (List<Selection>) -> Unit) {
    items.forEachIndexed { index, item ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text(item.food.name); Hint(item.food.serving) }
            IconButton({ change(items.toMutableList().apply { removeAt(index) }) }) {
                Icon(Icons.Outlined.Delete, "Remove ${item.food.name}")
            }
        }
        AmountInput(item.food, item.quantity) { quantity ->
            change(items.toMutableList().apply { set(index, item.copy(quantity = quantity)) })
        }
    }
}

@Composable internal fun AmountInput(food: Food, quantity: Quantity, change: (Quantity) -> Unit) {
    val options = listOf("Servings", "g", "mL").filter { it == quantity.unit || food.perUnit(it) != null }
    if (options.size > 1) Choices(options, quantity.unit) { unit ->
        if (unit != quantity.unit) {
            val amount = quantity.portion(food)?.amount?.times(food.perUnit(unit)!!)
            change(Quantity(amount?.takeIf { it.isFinite() }?.input().orEmpty(), unit))
        }
    }
    Field("Amount · ${quantity.unit}", quantity.text, true) { change(quantity.copy(text = it)) }
    if (food.perUnit(quantity.unit) == null) Hint("Enter the batch weight or choose servings.")
    else if (quantity.portion(food) == null) Hint("Enter a positive amount.")
}

@Composable private fun PortionEditor(app: App, food: Food, existing: Entry?, initialAmount: Double) {
    val data = app.data
    var amount by rememberSaveable { mutableStateOf(initialAmount.input()) }
    var unit by rememberSaveable { mutableStateOf("Servings") }
    var meal by rememberSaveable { mutableStateOf(existing?.meal ?: app.meal) }
    var day by rememberSaveable { mutableStateOf(existing?.date ?: app.date.toString()) }
    var plan by rememberSaveable { mutableStateOf(existing?.planned ?: false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var grams by rememberSaveable { mutableStateOf(food.cookedGrams?.input().orEmpty()) }
    val recipe = food.kind == "recipe"
    val batch = if (recipe) food.copy(cookedGrams = grams.positive()) else food
    val validWeight = grams.isBlank() || grams.positive() != null
    val quantity = Quantity(amount, unit)
    val portion = quantity.portion(batch)?.takeIf { validWeight }
    val date = LocalDate.parse(day)
    val future = date > LocalDate.now()
    val aggregate = food.kind == "aggregate"
    Page {
        Heading(food.name)
        Hint(listOf(food.serving, food.source, food.barcode).filter { it.isNotBlank() }.joinToString(" · "))
        if (!aggregate) {
            DateButton(date) { day = it.toString() }
            Choices((data.meals + meal).distinct(), meal) { meal = it }
            if (!future) Toggle("Planned, not eaten", plan) { plan = it } else Hint("Future portions are planned only.")
            if (recipe) {
                Field("Cooked batch weight (g)", grams, true) { grams = it }
                if (!validWeight) Hint("Enter a positive weight or leave it blank.")
                else Hint("${food.servings.fmt(3)} servings · ${data.value("kcal", food.nutrients["kcal"]?.times(food.servings))} per batch")
            }
            val bases = listOfNotNull(batch.perUnit("g")?.let { "${it.fmt(4)} g" }, batch.ml?.let { "${it.fmt(4)} mL" })
            if (bases.isNotEmpty() && food.serving !in bases) Hint("1 serving = " + bases.joinToString(" = "))
            AmountInput(batch, quantity) { amount = it.text; unit = it.unit }
        } else Hint("Imported meal total. Individual portions are unavailable.")
        if (portion != null) {
            val facts = batch.nutrients.scaled(portion.amount)
            val goals = data.targets(day)
            Group {
                Item(if (expanded) "Hide nutrition facts" else "Nutrition facts") { expanded = !expanded }
                val keys = listOf("kcal") + if (expanded) units.keys else macros
                keys.forEach { key ->
                    val goal = goals[key]
                    val value = facts[key]
                    val detail = if (goal != null && goal > 0 && value != null) "${(100 * value / goal).fmt()}% of goal" else ""
                    Item(if (key == "kcal") "Energy" else nutrientName(key), detail, data.value(key, value))
                }
            }
        }
        if (!aggregate) {
            val label = when {
                existing != null -> "Save changes"
                plan || future -> "Plan portion"
                else -> "Log portion"
            }
            Action(label, portion != null) {
                val row = (existing ?: Entry()).copy(date = day, meal = meal, food = batch, amount = portion!!.amount, planned = plan || future)
                val rows = if (existing == null) data.entries + row else data.entries.map { if (it.id == row.id) row else it }
                app.save(data.copy(entries = rows), "Portion saved") {
                    if (meal in data.meals) app.meal = meal
                    app.date = date
                    app.back()
                    if (app.route.title == "Log food") app.back()
                }
            }
        }
        if (food.ingredients.isNotEmpty()) {
            Heading("Ingredients per serving")
            food.ingredients.forEach { Hint("${it.food.name} · ${(it.amount / food.servings).fmt(4)} × ${it.food.serving}") }
            if (food.directions.isNotBlank()) Text(food.directions)
        }
        if (existing != null) TextButton({ deleting = true }) { Text(if (existing.planned) "Skip plan" else "Delete entry") }
        else {
            val published = food.id.startsWith("afcd3:")
            val saved = data.foods.filterNot { it.id == food.id }
            Toggle("Favourite", food.favourite) { favourite ->
                val foods = if (published && !favourite) saved else saved + food.copy(favourite = favourite)
                app.save(data.copy(foods = foods), if (favourite) "Favourite saved" else "Favourite removed")
            }
            Item(if (published) "Edit private copy" else "Edit ${food.kind}") { app.open(food.kind.replaceFirstChar { it.uppercase() }, food.id) }
            if (!published && food in data.foods) Item("Archive") {
                app.save(data.copy(foods = saved + food.copy(archived = true)), "Archived") { app.back() }
            }
        }
    }
    if (deleting && existing != null) Confirm("Remove portion?", food.name, { deleting = false }) {
        app.save(data.copy(entries = data.entries - existing), "Removed") { app.back() }
    }
}

@Composable private fun Ingredients(library: FoodLibrary, parts: List<Selection>, change: (List<Selection>) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var limit by rememberSaveable { mutableIntStateOf(8) }
    Heading("Ingredients")
    SelectionEditor(parts, change)
    Field("Find ingredient", query) { query = it; limit = 8 }
    if (query.isBlank()) return
    val results = remember(library, query) { library.search(query, "Ingredients") }
    if (results.isEmpty()) Hint("No matches. Save the ingredient as a food first.")
    results.take(limit).forEach { food ->
        Item(food.name, "${food.serving} · ${food.source}") { change(parts + Selection(food)); query = "" }
    }
    if (results.size > limit) Action("Show more") { limit += 8 }
}

@Composable private fun FoodEditor(app: App, original: Food?, library: FoodLibrary, scanned: Boolean) {
    val kind = app.route.title.lowercase()
    val quick = kind == "quick add"
    val recipe = kind == "recipe"
    val composite = recipe || kind == "meal"
    val data = app.data
    val seed = if (original == null) app.route.arg else ""
    val code = !composite && barcodeSeed(seed) != null
    val published = original?.id?.startsWith("afcd3:") == true
    var name by rememberSaveable { mutableStateOf(original?.name ?: when { quick -> "Quick add"; code -> ""; else -> seed }) }
    var barcode by rememberSaveable { mutableStateOf(original?.barcode ?: if (code) seed else "") }
    var source by rememberSaveable { mutableStateOf(when {
        published -> "Personal adaptation of ${original.source}"
        quick -> "Quick add"
        else -> original?.source ?: "Personal"
    }) }
    var serving by rememberSaveable { mutableStateOf(original?.serving ?: if (quick) "1 entry" else "serving") }
    var grams by rememberSaveable { mutableStateOf((original?.cookedGrams ?: original?.grams)?.input().orEmpty()) }
    var ml by rememberSaveable { mutableStateOf(original?.ml?.input().orEmpty()) }
    var servings by rememberSaveable { mutableStateOf((original?.servings ?: 1.0).input()) }
    var directions by rememberSaveable { mutableStateOf(original?.directions.orEmpty()) }
    var parts by rememberSaveable(stateSaver = selectionSaver) {
        mutableStateOf(original?.ingredients.orEmpty().map { Selection(it.food, Quantity(it.amount.input())) })
    }
    var fields by rememberSaveable { mutableStateOf(original?.nutrients.orEmpty().mapValues { (key, value) ->
        (value * if (key == "kcal") data.factor() else 1.0).input()
    }) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val count = servings.positive()
    val ingredients = parts.mapNotNull { it.portion() }
    val batch = ingredients.batch()
    val nutrients = if (composite) batch.mapValues { it.value / (count ?: 1.0) } else fields.mapNotNull { (key, text) ->
        val value = text.goalNumber() ?: return@mapNotNull null
        key to value / if (key == "kcal") data.factor() else 1.0
    }.toMap()
    val error = when {
        name.isBlank() -> "Enter a name."
        serving.isBlank() -> "Enter a serving definition."
        source.isBlank() -> "Enter a food source."
        count == null -> "Enter a positive serving count."
        listOf(grams, ml).any { it.isNotBlank() && it.positive() == null } -> "Enter positive weights and volumes or leave them blank."
        composite && parts.isEmpty() -> "Add an ingredient."
        ingredients.size != parts.size -> "Check the ingredient amounts."
        barcode.isNotBlank() && localBarcode(barcode) == null -> "Enter 6 to 14 digits or a Code 128 stock code."
        barcode.isNotBlank() && library.byBarcode(barcode)?.let { it.id != original?.id } == true -> "This barcode is already saved."
        !composite && fields.any { (key, text) -> text.isNotBlank() && key !in nutrients } -> "Enter non-negative nutrient values."
        "kcal" !in nutrients -> "Enter the energy per serving."
        quick && nutrients["kcal"] == 0.0 -> "Enter a positive energy value."
        nutrients.values.any { !it.isFinite() } -> "Check the portion sizes."
        else -> null
    }
    Page {
        if (scanned && original?.nutrients?.isNotEmpty() == true) Hint("Check the serving and nutrients against the pack before saving.")
        Field("Name", name) { name = it }
        if (composite) {
            if (recipe) {
                Field("Servings", servings, true) { servings = it }
                Field("Final cooked weight (g)", grams, true) { grams = it }
            }
            OutlinedTextField(directions, { directions = it }, Modifier.fillMaxWidth(), label = { Text("Directions") }, shape = shape)
            Ingredients(library, parts) { parts = it }
            if (ingredients.isNotEmpty() && ingredients.size == parts.size && count != null) Group {
                if (recipe) {
                    Item("Batch", value = data.value("kcal", batch["kcal"]))
                    MacroText(batch, false)
                }
                Item("Per serving", value = data.value("kcal", nutrients["kcal"]))
                MacroText(nutrients, false)
            }
        } else {
            if (!quick) {
                Field("Serving definition", serving) { serving = it }
                Field("Grams per serving", grams, true) { grams = it }
                Field("mL per serving", ml, true) { ml = it }
                Field("Source", source) { source = it }
                Field("Barcode", barcode) { barcode = normalizeBarcode(it) ?: it.trim() }
            }
            Hint(if (quick) "Unspecified nutrients stay unknown." else "Per serving. Leave unknown values blank.")
            val keys = listOf("kcal") + when { quick -> emptyList(); expanded -> units.keys.toList(); else -> macros }
            keys.forEach { key ->
                val label = if (key == "kcal") "Energy (${data.pref("energy", "kcal")})" else "${nutrientName(key)} (${units[key]})"
                Field(label, fields[key].orEmpty(), true) { fields = fields + (key to it) }
            }
            if (!quick) Toggle("Additional nutrients", expanded) { expanded = it }
        }
        if (error != null) Hint(error)
        val action = if (!quick) "Save $kind" else if (app.date > LocalDate.now()) "Plan for ${app.meal}" else "Add to ${app.meal}"
        Action(action, error == null) {
            val food = Food(
                id = original?.id?.takeUnless { published || scanned } ?: id(), name = name.trim(), kind = if (quick) "food" else kind,
                nutrients = nutrients, serving = serving.trim(), grams = if (composite) null else grams.positive(), ml = ml.positive(),
                source = source.trim(), barcode = barcode, ingredients = ingredients, servings = count!!,
                cookedGrams = if (recipe) grams.positive() else null, directions = directions.trim(), favourite = original?.favourite ?: false
            )
            val next = if (quick) data.withPortions(listOf(Portion(food)), app.date, app.meal, LocalDate.now())
                else data.copy(foods = data.foods.filterNot { it.id == food.id } + food)
            app.save(next, if (quick) "Portion saved" else "Saved to library") {
                app.back()
                if (app.route.title == "Portion" || quick && app.route.title == "Log food") app.back()
                if (!quick && !scanned) app.open("Portion", food.id)
            }
        }
    }
}
