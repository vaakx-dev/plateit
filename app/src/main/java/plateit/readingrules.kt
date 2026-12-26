package plateit

import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

val tracking = mapOf(
    "weight" to "kg", "waist" to "cm", "hips" to "cm", "neck" to "cm", "other" to "cm",
    "water" to "mL", "steps" to "steps", "exercise" to "kcal", "routine" to "kcal",
    "sleep" to "hours", "glucose" to "mmol/L", "fast" to "hours"
)

internal fun readingError(kind: String, value: Double?, name: String, minutes: Int?): String? {
    val workout = kind == "exercise" || kind == "routine"
    return when {
        (workout || kind == "other") && name.isBlank() -> "Enter a name."
        workout && (minutes == null || minutes <= 0) -> "Enter a whole number of minutes above zero."
        value == null || !value.isFinite() || value < 0 -> "Enter a valid amount."
        kind == "steps" && value % 1 != 0.0 -> "Enter a whole number of steps."
        value == 0.0 && !workout && kind != "steps" -> "Enter an amount above zero."
        kind == "sleep" && value > 24 -> "Enter up to 24 hours."
        else -> null
    }
}

internal fun Diary.conflictsWith(row: Reading): List<Reading> {
    if (row.kind != "steps" && row.kind != "weight" && tracking[row.kind] != "cm") return emptyList()
    return readings.filter {
        it.id != row.id && it.date == row.date && it.kind == row.kind &&
            (row.kind != "other" || it.name.trim().equals(row.name.trim(), ignoreCase = true))
    }
}

internal fun Diary.saveReading(row: Reading, replacements: List<Reading>): Diary {
    val removed = replacements.mapTo(mutableSetOf(row.id)) { it.id }
    return copy(readings = readings.filterNot { it.id in removed } + row)
}

internal fun Diary.endFast(end: Instant, zone: ZoneId): Diary? {
    val start = pref("fastStart").toLongOrNull() ?: return null
    val elapsed = end.toEpochMilli() - start
    if (elapsed <= 0) return null
    val local = end.atZone(zone)
    val fast = Reading(
        kind = "fast", value = elapsed / 3_600_000.0, unit = "hours", source = "Timer",
        date = local.toLocalDate().toString(), time = local.toLocalTime().truncatedTo(ChronoUnit.MINUTES).toString()
    )
    return copy(prefs = prefs - "fastStart", readings = readings + fast)
}
