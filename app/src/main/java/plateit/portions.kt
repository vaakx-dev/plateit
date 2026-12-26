package plateit

import java.time.LocalDate

fun String.positive() = goalNumber()?.takeIf { it > 0 }

private val barcodeDigits = Regex("[0-9]{6,14}")
internal fun barcodeSeed(seed: String) = seed.takeIf(barcodeDigits::matches)

internal fun normalizeBarcode(text: String) = barcodeSeed(text.filterNot { it.isWhitespace() })

// Product numbers can be shared with Open Food Facts. Code 128 labels can also carry private stock codes.
internal fun localBarcode(text: String) = normalizeBarcode(text) ?: text.takeIf { code ->
    code.length in 1..80 && code.all { it in ' '..'~' } && code.any { it.isLetter() }
}

// The same UPC-A can be returned by an EAN-13 reader with one extra zero.
internal fun String.barcodeKey() = if (length == 13 && startsWith('0') && all(Char::isDigit)) drop(1) else this

fun List<Portion>.batch(): Nutrients {
    val known = firstOrNull()?.food?.nutrients?.keys ?: return emptyMap()
    return known.filter { key -> all { key in it.food.nutrients } }
        .associateWith { key -> sumOf { it.food.nutrients.getValue(key) * it.amount } }
}

fun Food.perUnit(unit: String): Double? = when (unit) {
    "Servings" -> 1.0
    "g" -> cookedGrams?.div(servings) ?: grams
    "mL" -> ml
    else -> null
}?.takeIf { it.isFinite() && it > 0 }

internal data class Quantity(val text: String, val unit: String = "Servings") {
    fun portion(food: Food): Portion? {
        val amount = (text.positive() ?: return null) / (food.perUnit(unit) ?: return null)
        if (amount <= 0 || !amount.isFinite() || food.nutrients.values.any { !(it * amount).isFinite() }) return null
        return Portion(food, amount)
    }
}

internal fun Double.input() = toBigDecimal().stripTrailingZeros().toPlainString()

internal class FoodLibrary(private val diary: Diary, catalogue: List<Food>) {
    private val latest = mutableMapOf<String, Entry>()
    private val frequency = mutableMapOf<String, Int>()
    private val personal = diary.foods.mapTo(hashSetOf()) { it.id }
    val foods: Map<String, Food>
    private val barcodes = mutableMapOf<String, Food>()

    init {
        for (entry in diary.entries) {
            val id = entry.food.id
            if (entry.timestamp >= (latest[id]?.timestamp ?: Long.MIN_VALUE)) latest[id] = entry
            frequency[id] = (frequency[id] ?: 0) + 1
        }
        foods = (diary.foods.asSequence() + catalogue + latest.values.asSequence().map { it.food })
            .distinctBy { it.id }.filterNot { it.archived || it.kind == "aggregate" }.associateBy { it.id }
        for (food in foods.values) {
            if (food.barcode.isNotEmpty()) barcodes.putIfAbsent(food.barcode.barcodeKey(), food)
        }
    }

    fun byBarcode(code: String): Food? = barcodes[code.barcodeKey()]

    fun amount(food: Food) = if (diary.pref("portion") == "One") 1.0 else latest[food.id]?.amount ?: 1.0

    fun search(text: String, tab: String = "Foods", favourites: Boolean = false): List<Food> {
        val query = text.trim()
        val product = byBarcode(normalizeBarcode(query) ?: query)
        val words = query.split(Regex("\\s+"))
        val results = foods.values.filter { food ->
            val matches = when (tab) {
                "My foods" -> food.id in personal && food.kind == "food" && !food.id.startsWith("afcd3:")
                "My meals" -> food.kind == "meal"
                "My recipes" -> food.kind == "recipe"
                "Ingredients" -> food.kind == "food" && food.ingredients.isEmpty()
                else -> true
            }
            matches && (!favourites || food.favourite) && (query.isEmpty() || food === product || words.all { food.name.contains(it, true) })
        }
        val sort = diary.pref("sort", "Recent")
        val order = compareByDescending<Food> { query.isNotEmpty() && (it === product || it.name.equals(query, true)) }
            .thenByDescending { it.favourite }
            .thenByDescending { if (sort == "Frequent") frequency[it.id] ?: 0 else 0 }
            .thenByDescending { if (sort == "Name") 0L else latest[it.id]?.timestamp ?: Long.MIN_VALUE }
            .thenByDescending { it.name.startsWith(query, true) }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
        return results.sortedWith(order)
    }
}

internal fun Diary.withPortions(portions: List<Portion>, date: LocalDate, meal: String, today: LocalDate): Diary {
    val rows = portions.map { Entry(date = date.toString(), meal = meal, food = it.food, amount = it.amount, planned = date > today) }
    return copy(entries = entries + rows)
}
