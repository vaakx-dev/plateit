package plateit

internal fun profileMeasurements(height: String, birth: String, currentYear: Int): Map<String, String>? {
    val centimetres = height.goalNumber()
    val year = birth.trim()
    if (height.isNotBlank() && (centimetres == null || centimetres <= 0)) return null
    if (year.isNotEmpty() && year.toIntOrNull() !in 1900..currentYear) return null
    return mapOf("height" to centimetres?.input().orEmpty(), "birth" to year)
}

internal fun Diary.restoreFood(id: String) = copy(foods = foods.map { if (it.id == id) it.copy(archived = false) else it })
