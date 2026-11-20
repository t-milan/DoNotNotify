package com.donotnotify.donotnotify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class RuleModesTest {

    private val utc = TimeZone.getTimeZone("UTC")

    /** Amsterdam: clocks went forward at 02:00 on 29 March 2026 and back at 03:00 on 25 October 2026. */
    private val amsterdam = TimeZone.getTimeZone("Europe/Amsterdam")

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int = 0, zone: TimeZone = utc): Long =
        Calendar.getInstance(zone).apply {
            clear()
            set(year, month - 1, day, hour, minute)
        }.timeInMillis

    // 20 November 2026 is a Friday.
    private val weekend = ModeSchedule(days = setOf(Weekday.SATURDAY, Weekday.SUNDAY), allDay = true)
    private val officeHours = ModeSchedule(days = Weekday.WORKDAYS, startHour = 9, endHour = 17)
    private val nights = ModeSchedule(days = setOf(Weekday.FRIDAY), startHour = 22, endHour = 7)

    // ---- switched on by hand -----------------------------------------------------

    @Test
    fun `a mode switched on by hand is on until its end time, then off`() {
        val states = mapOf("Day off" to ModeState(onUntil = 1_000L), "Focus" to ModeState(onUntil = RuleModes.FOREVER))
        assertEquals(setOf("Day off", "Focus"), RuleModes.activeAt(states, 999L, utc))
        assertEquals(setOf("Focus"), RuleModes.activeAt(states, 1_000L, utc))
        assertEquals(setOf("Focus"), RuleModes.activeAt(states, Long.MAX_VALUE - 1, utc))
    }

    @Test
    fun `no stored modes means none are on`() {
        assertEquals(emptySet<String>(), RuleModes.activeAt(emptyMap(), 0L, utc))
    }

    @Test
    fun `tidying forgets unused modes, passed end times and empty states, but keeps schedules`() {
        val now = 1_000L
        val states = mapOf(
            "Ended" to ModeState(onUntil = 500L),
            "Running" to ModeState(onUntil = 2_000L),
            "Scheduled" to ModeState(onUntil = 500L, pausedUntil = 900L, schedule = weekend),
            "Deleted" to ModeState(onUntil = RuleModes.FOREVER)
        )
        assertEquals(
            mapOf("Running" to ModeState(onUntil = 2_000L), "Scheduled" to ModeState(schedule = weekend)),
            RuleModes.tidy(states, modesInUse = listOf("Ended", "Running", "Scheduled"), now = now)
        )
    }

    // ---- schedules ------------------------------------------------------------------

    @Test
    fun `an all-day schedule covers its days from midnight to midnight`() {
        assertFalse(RuleModes.isScheduledAt(weekend, at(2026, 11, 20, 23, 59), utc))
        assertTrue(RuleModes.isScheduledAt(weekend, at(2026, 11, 21, 0), utc))
        assertTrue(RuleModes.isScheduledAt(weekend, at(2026, 11, 22, 23, 59), utc))
        assertFalse(RuleModes.isScheduledAt(weekend, at(2026, 11, 23, 0), utc))
    }

    @Test
    fun `a schedule's end time is exclusive`() {
        assertFalse(RuleModes.isScheduledAt(officeHours, at(2026, 11, 20, 8, 59), utc))
        assertTrue(RuleModes.isScheduledAt(officeHours, at(2026, 11, 20, 9), utc))
        assertTrue(RuleModes.isScheduledAt(officeHours, at(2026, 11, 20, 16, 59), utc))
        assertFalse(RuleModes.isScheduledAt(officeHours, at(2026, 11, 20, 17), utc))
        assertFalse(RuleModes.isScheduledAt(officeHours, at(2026, 11, 21, 12), utc))
    }

    @Test
    fun `overnight hours belong to the day they start`() {
        // Friday 22:00 to Saturday 07:00, and nothing on Friday morning.
        assertTrue(RuleModes.isScheduledAt(nights, at(2026, 11, 20, 23), utc))
        assertTrue(RuleModes.isScheduledAt(nights, at(2026, 11, 21, 6, 59), utc))
        assertFalse(RuleModes.isScheduledAt(nights, at(2026, 11, 21, 7), utc))
        assertFalse(RuleModes.isScheduledAt(nights, at(2026, 11, 20, 3), utc))
    }

    @Test
    fun `hours ending at midnight stay on the same day`() {
        val evenings = ModeSchedule(days = setOf(Weekday.FRIDAY), startHour = 18, endHour = 0)
        assertTrue(RuleModes.isScheduledAt(evenings, at(2026, 11, 20, 23, 59), utc))
        assertFalse(RuleModes.isScheduledAt(evenings, at(2026, 11, 21, 0), utc))
    }

    @Test
    fun `a schedule with no days never turns the mode on`() {
        assertFalse(RuleModes.isScheduledAt(weekend.copy(days = emptySet()), at(2026, 11, 21, 12), utc))
    }

    @Test
    fun `a mode is on while scheduled or switched on by hand`() {
        val scheduled = ModeState(schedule = weekend)
        assertFalse(RuleModes.isOn(scheduled, at(2026, 11, 20, 12), utc))
        assertTrue(RuleModes.isOn(scheduled, at(2026, 11, 21, 12), utc))
        // A surprise day off on Friday, on top of the weekend schedule.
        val dayOff = RuleModes.afterTurnOn(scheduled, until = at(2026, 11, 21, 0))
        assertTrue(RuleModes.isOn(dayOff, at(2026, 11, 20, 12), utc))
    }

    @Test
    fun `turning a mode off during scheduled time pauses it until that stretch ends`() {
        val saturday = at(2026, 11, 21, 12)
        val paused = RuleModes.afterTurnOff(ModeState(schedule = weekend), saturday, utc)
        assertEquals(at(2026, 11, 23, 0), paused.pausedUntil)
        assertFalse(RuleModes.isOn(paused, saturday, utc))
        assertFalse(RuleModes.isOn(paused, at(2026, 11, 22, 18), utc))
        // Back on by itself the next weekend.
        assertTrue(RuleModes.isOn(paused, at(2026, 11, 28, 0), utc))
    }

    @Test
    fun `turning a mode off outside scheduled time leaves the schedule alone`() {
        val friday = at(2026, 11, 20, 12)
        val off = RuleModes.afterTurnOff(ModeState(onUntil = RuleModes.FOREVER, schedule = weekend), friday, utc)
        assertEquals(ModeState(schedule = weekend), off)
        assertTrue(RuleModes.isOn(off, at(2026, 11, 21, 0), utc))
    }

    @Test
    fun `turning a mode on lifts a pause`() {
        val saturday = at(2026, 11, 21, 12)
        val paused = RuleModes.afterTurnOff(ModeState(schedule = weekend), saturday, utc)
        val on = RuleModes.afterTurnOn(paused, until = saturday + 60_000L)
        assertNull(on.pausedUntil)
        // When the hand-set hour is up, the schedule is back in charge.
        assertTrue(RuleModes.isOn(on, saturday + 2 * 60_000L, utc))
    }

    @Test
    fun `a new schedule drops a pause set against the old one`() {
        val paused = ModeState(pausedUntil = RuleModes.FOREVER, schedule = weekend)
        assertEquals(ModeState(schedule = officeHours), RuleModes.withSchedule(paused, officeHours))
        assertEquals(ModeState(), RuleModes.withSchedule(paused, null))
    }

    // ---- next change -------------------------------------------------------------------

    @Test
    fun `next change is the end of a hand-set time, or none for until turned off`() {
        val now = at(2026, 11, 20, 12)
        assertEquals(at(2026, 11, 20, 13), RuleModes.nextChange(ModeState(onUntil = at(2026, 11, 20, 13)), now, utc))
        assertNull(RuleModes.nextChange(ModeState(onUntil = RuleModes.FOREVER), now, utc))
        assertNull(RuleModes.nextChange(ModeState(), now, utc))
    }

    @Test
    fun `next change follows the schedule`() {
        val state = ModeState(schedule = weekend)
        assertEquals(at(2026, 11, 21, 0), RuleModes.nextChange(state, at(2026, 11, 20, 12), utc))
        assertEquals(at(2026, 11, 23, 0), RuleModes.nextChange(state, at(2026, 11, 21, 12), utc))
        val office = ModeState(schedule = officeHours)
        assertEquals(at(2026, 11, 20, 17), RuleModes.nextChange(office, at(2026, 11, 20, 12), utc))
        // Friday evening: the next start is Monday morning.
        assertEquals(at(2026, 11, 23, 9), RuleModes.nextChange(office, at(2026, 11, 20, 18), utc))
    }

    @Test
    fun `next change runs on past a hand-set end that the schedule covers`() {
        // Switched on Friday until midnight, then the weekend schedule takes over until Monday.
        val state = ModeState(onUntil = at(2026, 11, 21, 0), schedule = weekend)
        assertEquals(at(2026, 11, 23, 0), RuleModes.nextChange(state, at(2026, 11, 20, 12), utc))
    }

    @Test
    fun `a paused mode next changes when the schedule next starts`() {
        val paused = RuleModes.afterTurnOff(ModeState(schedule = weekend), at(2026, 11, 21, 12), utc)
        assertEquals(at(2026, 11, 28, 0), RuleModes.nextChange(paused, at(2026, 11, 21, 12), utc))
    }

    @Test
    fun `a schedule covering the whole week never changes`() {
        val always = ModeState(schedule = ModeSchedule(days = Weekday.entries.toSet(), allDay = true))
        assertNull(RuleModes.nextChange(always, at(2026, 11, 20, 12), utc))
        // So switching it off pauses it until it's switched back on.
        assertEquals(RuleModes.FOREVER, RuleModes.afterTurnOff(always, at(2026, 11, 20, 12), utc).pausedUntil)
    }

    @Test
    fun `the schedule editor's rule config round-trips`() {
        for (schedule in listOf(weekend, officeHours, nights)) {
            assertEquals(schedule, ModeSchedule.fromRuleConfig(schedule.toRuleConfig(), schedule.allDay))
        }
    }

    // ---- end times -----------------------------------------------------------------

    @Test
    fun `one hour ends an hour from now, even across midnight`() {
        val now = at(2026, 11, 20, 23, 30)
        assertEquals(at(2026, 11, 21, 0, 30), RuleModes.endTimeFor(ModeDuration.ONE_HOUR, now, utc))
    }

    @Test
    fun `rest of today ends at the next midnight`() {
        assertEquals(at(2026, 11, 21, 0), RuleModes.endTimeFor(ModeDuration.REST_OF_TODAY, at(2026, 11, 20, 9, 15), utc))
        // At midnight itself the day has just begun, so it runs to the following midnight.
        assertEquals(at(2026, 11, 21, 0), RuleModes.nextMidnight(at(2026, 11, 20, 0), utc))
    }

    @Test
    fun `until turned off never ends`() {
        assertEquals(RuleModes.FOREVER, RuleModes.endTimeFor(ModeDuration.UNTIL_TURNED_OFF, at(2026, 11, 20, 9), utc))
    }

    @Test
    fun `a clock time still ahead today ends today`() {
        assertEquals(at(2026, 11, 20, 18, 30), RuleModes.nextOccurrence(at(2026, 11, 20, 9), 18, 30, utc))
    }

    @Test
    fun `a clock time already passed today ends tomorrow`() {
        // Picking 08:00 on the evening before a day off means tomorrow morning.
        assertEquals(at(2026, 11, 21, 8), RuleModes.nextOccurrence(at(2026, 11, 20, 21), 8, 0, utc))
    }

    @Test
    fun `the current clock time means the same time tomorrow`() {
        assertEquals(at(2026, 11, 21, 9), RuleModes.nextOccurrence(at(2026, 11, 20, 9), 9, 0, utc))
    }

    @Test
    fun `clock times follow the wall clock across a daylight saving change`() {
        // The night the clocks go back is 25 hours long; 08:00 is still 08:00 local time.
        val evening = at(2026, 10, 24, 22, zone = amsterdam)
        assertEquals(at(2026, 10, 25, 8, zone = amsterdam), RuleModes.nextOccurrence(evening, 8, 0, amsterdam))
        assertEquals(at(2026, 10, 25, 0, zone = amsterdam), RuleModes.nextMidnight(evening, amsterdam))
    }

    // ---- describing an end time ----------------------------------------------------

    @Test
    fun `day offset says today, tomorrow or later`() {
        val now = at(2026, 11, 20, 21)
        assertEquals(0, RuleModes.dayOffset(now, at(2026, 11, 20, 23, 59), utc))
        assertEquals(1, RuleModes.dayOffset(now, at(2026, 11, 21, 0), utc))
        assertEquals(1, RuleModes.dayOffset(now, at(2026, 11, 21, 8), utc))
        assertEquals(2, RuleModes.dayOffset(now, at(2026, 11, 22, 8), utc))
    }

    @Test
    fun `day offset counts calendar days on a short spring night`() {
        // 29 March 2026 is 23 hours long in Amsterdam.
        val now = at(2026, 3, 28, 23, zone = amsterdam)
        assertEquals(1, RuleModes.dayOffset(now, at(2026, 3, 29, 23, 30, zone = amsterdam), amsterdam))
        assertEquals(2, RuleModes.dayOffset(now, at(2026, 3, 30, 0, 30, zone = amsterdam), amsterdam))
    }

    // ---- names -----------------------------------------------------------------------

    @Test
    fun `names are trimmed, inner whitespace collapsed and blank means none`() {
        assertEquals("Day off", RuleModes.normalizeName("  Day \t  off "))
        assertNull(RuleModes.normalizeName("   "))
        assertNull(RuleModes.normalizeName(""))
        assertNull(RuleModes.normalizeName(null))
    }

    @Test
    fun `long names are cut to the maximum length`() {
        val name = RuleModes.normalizeName("x".repeat(100))
        assertEquals(RuleModes.MAX_NAME_LENGTH, name?.length)
    }

    @Test
    fun `modes of rules are distinct, in first-seen order, ignoring rules without one`() {
        val rules = listOf(
            BlockerRule(packageName = "a", advancedConfig = AdvancedRuleConfig(mode = "Work")),
            BlockerRule(packageName = "b"),
            BlockerRule(packageName = "c", advancedConfig = AdvancedRuleConfig(mode = "Day off")),
            BlockerRule(packageName = "d", advancedConfig = AdvancedRuleConfig(mode = "Work")),
            BlockerRule(packageName = "e", advancedConfig = AdvancedRuleConfig(mode = " "))
        )
        assertEquals(listOf("Work", "Day off"), RuleModes.modesOf(rules))
    }
}
