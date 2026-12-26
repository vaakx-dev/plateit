package plateit

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class RemindersTest {
    private val sydney = ZoneId.of("Australia/Sydney")
    private val monday = ReminderRule("meal1", "Breakfast", "meal", "Breakfast", 8, 15, listOf(1))
    private val water = ReminderRule("water1", "Water", "measurement", "water", 12, 30, listOf(1, 3, 5))
    private fun millis(instant: String) = Instant.parse(instant).toEpochMilli()
    private fun next(rule: ReminderRule, now: String, start: String = "00:00", end: String = "00:00") =
        nextTriggerAt(rule, millis(now), sydney, LocalTime.parse(start), LocalTime.parse(end))

    @Test fun weekdaysUseLocalDatesAndOnlyFutureOccurrences() {
        val due = "2025-07-06T22:15:00Z"
        assertEquals(millis(due), next(monday, "2025-07-05T23:00:00Z"))
        assertEquals(millis("2025-07-13T22:15:00Z"), next(monday, due))
        assertEquals(millis("2025-07-09T02:30:00Z"), next(water, "2025-07-07T02:31:00Z"))
        assertNull(next(monday.copy(enabled = false), due))
        assertNull(next(monday.copy(weekdays = emptyList()), due))
    }

    @Test fun overnightQuietWindowIncludesStartButNotEndAndSurvivesMidnightReschedule() {
        val quiet = QuietHours(Diary())
        assertTrue(quiet.contains(LocalTime.of(22, 0)))
        assertTrue(quiet.contains(LocalTime.MIDNIGHT))
        assertFalse(quiet.contains(LocalTime.of(7, 0)))
        val evening = monday.copy(hour = 23)
        val morning = millis("2025-07-07T21:00:00Z")
        assertEquals(morning, quiet.next(evening, millis("2025-07-07T09:00:00Z"), sydney))
        assertEquals(morning, quiet.next(evening, millis("2025-07-07T16:00:00Z"), sydney))
        assertEquals(millis("2025-07-14T21:00:00Z"), quiet.next(evening, morning, sydney))
    }

    @Test fun daytimeQuietWindowShiftsOnlyInsideAndCanBeDisabled() {
        val now = "2025-07-07T01:00:00Z"
        assertEquals(millis("2025-07-07T04:00:00Z"), next(water, now, "12:00", "14:00"))
        assertEquals(millis("2025-07-07T02:30:00Z"), next(water, now, "09:00", "12:30"))
        val off = QuietHours(Diary(prefs = mapOf("quietEnabled" to "false")))
        assertEquals(millis("2025-07-07T13:15:00Z"), off.next(monday.copy(hour = 23), millis(now), sydney))
    }

    @Test fun sydneySpringGapMovesMissingTimeForwardThenReturnsToWallTime() {
        val sunday = water.copy(hour = 2, weekdays = listOf(7))
        val gap = "2025-10-04T16:30:00Z"
        assertEquals(millis(gap), next(sunday, "2025-10-04T15:59:00Z"))
        assertEquals(millis("2025-10-11T15:30:00Z"), next(sunday, gap))
    }

    @Test fun sydneyAutumnOverlapNeverFiresTwice() {
        val sunday = water.copy(hour = 2, weekdays = listOf(7))
        assertEquals(millis("2025-04-05T15:30:00Z"), next(sunday, "2025-04-05T14:59:00Z"))
        assertEquals(millis("2025-04-12T16:30:00Z"), next(sunday, "2025-04-05T16:00:00Z"))
    }

    @Test fun plannedFoodOtherTargetsAndYesterdayDoNotCountAsLogged() {
        val today = "2025-07-07"
        val yesterday = "2025-07-06"
        val meal = Entry(date = today, meal = "Breakfast")
        val reading = Reading(date = today, kind = "water", value = 300.0)
        val diary = Diary(
            entries = listOf(meal.copy(planned = true), meal.copy(date = yesterday), meal.copy(meal = "Lunch")),
            readings = listOf(reading.copy(date = yesterday), reading.copy(kind = "steps"))
        )
        assertFalse(isTargetLoggedToday(monday, diary, today))
        assertFalse(isTargetLoggedToday(water, diary, today))
        val updated = diary.copy(entries = diary.entries + meal, readings = diary.readings + reading)
        assertTrue(isTargetLoggedToday(monday, updated, today))
        assertTrue(isTargetLoggedToday(water, updated, today))
    }

    @Test fun deliveryRechecksCurrentLogAndSnoozeDoesNotBypassQuietHours() {
        val quiet = QuietHours(Diary())
        val diary = Diary(entries = listOf(Entry(date = "2025-07-07", meal = "Breakfast")))
        val due = millis("2025-07-06T22:15:00Z")
        val snooze = millis("2025-07-06T22:45:00Z")
        assertTrue(quiet.canDeliver(monday, Diary(), due, due, sydney, false))
        assertFalse(quiet.canDeliver(monday, diary, due, due, sydney, false))
        assertFalse(quiet.canDeliver(monday, diary, snooze, snooze, sydney, true))
        val always = monday.copy(skipIfLogged = false)
        assertTrue(quiet.canDeliver(always, diary, snooze, snooze, sydney, true))
        val night = millis("2025-07-07T12:15:00Z")
        assertFalse(quiet.canDeliver(always, diary, night, night, sydney, true))
    }

    @Test fun staleAlarmsCannotDeliverAfterTravelEditsOrClockJumps() {
        val quiet = QuietHours(Diary())
        val due = millis("2025-07-06T22:15:00Z")
        assertFalse(quiet.canDeliver(monday, Diary(), due, due, ZoneId.of("Pacific/Auckland"), false))
        assertFalse(quiet.canDeliver(monday.copy(hour = 10), Diary(), due, due, sydney, false))
        assertFalse(quiet.canDeliver(monday, Diary(), millis("2025-07-07T02:00:00Z"), due, sydney, false))
        assertFalse(quiet.canDeliver(monday.copy(enabled = false), Diary(), due, due, sydney, true))
    }

    @Test fun diaryRoundTripPreservesTargetsDaysAndOptionsAndIgnoresInvalidSchedules() {
        val rules = listOf(monday.copy(title = "Tea & toast"), water.copy(enabled = false, skipIfLogged = false))
        val diary = Diary(prefs = mapOf("reminders" to encodeReminders(rules)))
        val archive = json.toJson(diary)
        assertEquals(rules, parseReminders(decodeDiary { archive.reader() }))
        val invalid = encodeReminders(listOf(monday.copy(hour = 25), water))
        assertEquals(listOf(water), parseReminders(Diary(prefs = mapOf("reminders" to invalid))))
        assertTrue(parseReminders(Diary(prefs = mapOf("reminders" to "["))).isEmpty())
    }
}
