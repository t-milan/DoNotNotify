package com.donotnotify.donotnotify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    // ---- which modes are on ------------------------------------------------------

    @Test
    fun `a mode is on until its end time, then off`() {
        val endTimes = mapOf("Day off" to 1_000L, "Focus" to RuleModes.FOREVER)
        assertEquals(setOf("Day off", "Focus"), RuleModes.activeAt(endTimes, 999L))
        assertEquals(setOf("Focus"), RuleModes.activeAt(endTimes, 1_000L))
        assertEquals(setOf("Focus"), RuleModes.activeAt(endTimes, Long.MAX_VALUE - 1))
    }

    @Test
    fun `no stored modes means none are on`() {
        assertEquals(emptySet<String>(), RuleModes.activeAt(emptyMap(), 0L))
    }

    @Test
    fun `ended modes and modes no rule uses are stale`() {
        val endTimes = mapOf("Ended" to 500L, "Running" to 2_000L, "Deleted" to RuleModes.FOREVER)
        assertEquals(
            setOf("Ended", "Deleted"),
            RuleModes.stale(endTimes, modesInUse = listOf("Ended", "Running"), now = 1_000L)
        )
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
