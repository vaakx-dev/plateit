package plateit

import com.google.gson.GsonBuilder
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.Reader
import java.lang.reflect.Modifier
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.abs

val json = GsonBuilder().setStrictness(Strictness.STRICT).create()

private val fields = listOf(Diary::class.java, Food::class.java, Entry::class.java, Portion::class.java, Goal::class.java, Reading::class.java).associateWith { model ->
    model.declaredFields.filterNot { Modifier.isStatic(it.modifiers) || Modifier.isTransient(it.modifiers) }.associate { it.name to it.genericType }
}

private fun JsonReader.validate(type: Type, depth: Int = 0) {
    require(depth <= 12)
    when {
        type == String::class.java -> { require(peek() == JsonToken.STRING); skipValue() }
        type == Boolean::class.java -> nextBoolean()
        type == Int::class.java -> { require(peek() == JsonToken.NUMBER); nextString().toInt() }
        type == Long::class.java -> { require(peek() == JsonToken.NUMBER); nextString().toLong() }
        type == Double::class.java || type == Double::class.javaObjectType -> {
            require(peek() == JsonToken.NUMBER && nextDouble().isFinite())
        }
        type is ParameterizedType && type.rawType != Map::class.java -> {
            beginArray()
            val element = type.actualTypeArguments.single()
            if (type.rawType == Set::class.java) {
                val dates = mutableSetOf<String>()
                while (hasNext()) require(peek() == JsonToken.STRING && dates.add(nextString()))
            } else while (hasNext()) validate(element, depth + 1)
            endArray()
        }
        else -> {
            val schema = fields[type]
            val value = (type as? ParameterizedType)?.actualTypeArguments?.last()
            val seen = mutableSetOf<String>()
            beginObject()
            while (hasNext()) {
                val key = nextName()
                require(seen.add(key))
                val field = schema?.get(key)
                if (field == Double::class.javaObjectType && peek() == JsonToken.NULL) nextNull()
                else validate(value ?: requireNotNull(field), depth + 1)
            }
            endObject()
            schema?.forEach { (name, field) -> require(name in seen || field == Double::class.javaObjectType) }
        }
    }
}

internal fun decodeDiary(open: () -> Reader): Diary {
    JsonReader(open()).use {
        it.strictness = Strictness.STRICT
        it.validate(Diary::class.java)
        require(it.peek() == JsonToken.END_DOCUMENT)
    }
    return open().use { json.fromJson(it, Diary::class.java) }.checked()
}

private fun String.checkDate() {
    require(length == 10 && LocalDate.parse(this).year in 1..9999)
}

private fun Nutrients.checkValues(scale: Double = 1.0) = forEach { (key, value) ->
    require(key.isNotBlank() && value >= 0 && (value * scale).isFinite())
}

private fun Food.checkFood(scale: Double = 1.0) {
    require(id.isNotBlank() && name.isNotBlank() && serving.isNotBlank() && source.isNotBlank())
    require(kind == "food" || kind == "recipe" || kind == "meal" || kind == "aggregate")
    require(servings > 0 && servings.isFinite())
    listOfNotNull(grams, ml, cookedGrams).forEach { require(it > 0 && it.isFinite()) }
    nutrients.checkValues(scale)
    ingredients.forEach {
        require(it.amount > 0 && it.amount.isFinite() && it.food.ingredients.isEmpty())
        it.food.checkFood(it.amount)
    }
}

fun Diary.checked(): Diary {
    require(version == 1 && meals.isNotEmpty() && meals.distinct().size == meals.size && meals.none { it.isBlank() })
    require(foods.mapTo(hashSetOf()) { it.id }.size == foods.size)
    require(entries.mapTo(hashSetOf()) { it.id }.size == entries.size)
    require(readings.mapTo(hashSetOf()) { it.id }.size == readings.size)
    require(goals.mapTo(hashSetOf()) { it.date to it.weekday }.size == goals.size)
    foods.forEach { it.checkFood() }
    val zones = mutableSetOf<String>()
    entries.forEach {
        it.date.checkDate()
        require(it.id.isNotBlank() && it.meal.isNotBlank() && it.amount > 0 && it.amount.isFinite())
        if (zones.add(it.zone)) ZoneId.of(it.zone)
        it.food.checkFood(it.amount)
    }
    readings.forEach {
        it.date.checkDate()
        if (it.time.isNotEmpty()) LocalTime.parse(it.time)
        val unit = tracking.getValue(it.kind)
        require(it.id.isNotBlank() && it.value.isFinite() && it.value >= 0 && it.minutes >= 0)
        require(it.unit.isEmpty() || it.unit == unit || it.kind == "glucose" && it.unit == "mg/dL")
        if (it.kind != "exercise" && it.kind != "routine" && it.kind != "steps") require(it.value > 0)
    }
    goals.forEach {
        it.date.checkDate()
        require(it.weekday in 0..7)
        it.nutrients.checkValues()
        it.meals.checkValues()
        require(it.meals.isEmpty() || abs(it.meals.values.sum() - 1) < 0.000001)
    }
    notes.keys.forEach { it.checkDate() }
    complete.forEach { it.checkDate() }
    return this
}
