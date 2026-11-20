package com.donotnotify.donotnotify

import android.content.Context
import java.util.Calendar
import java.util.TimeZone

/**
 * Modes: named sets of rules switched on together for a while, e.g. "Day off" until tomorrow.
 * A rule joins a mode through [AdvancedRuleConfig.mode]; such a rule applies only while its mode
 * is on (`RuleConditions`). A mode exists for as long as some rule names it, and its state is
 * an end time per name: on while that time is in the future, [FOREVER] for "until turned off".
 * An expired entry is simply off, so a mode ends on time with no alarm, even across a restart.
 *
 * The time helpers are pure and take the time zone, so they are JVM-testable.
 */
object RuleModes {
    private const val PREFS = "rule_modes"

    /** End time of a mode that stays on until the user turns it off. */
    const val FOREVER = Long.MAX_VALUE

    /** Longest mode name the editor and importer keep. */
    const val MAX_NAME_LENGTH = 40

    private const val HOUR_MILLIS = 60 * 60 * 1000L

    /** Every stored mode with its end time, including expired ones. */
    fun endTimes(context: Context): Map<String, Long> =
        prefs(context).all.mapNotNull { (name, value) -> (value as? Long)?.let { name to it } }.toMap()

    /** The modes that are on at [now]. */
    fun activeModes(context: Context, now: Long = System.currentTimeMillis()): Set<String> =
        activeAt(endTimes(context), now)

    /**
     * Switches [mode] on until [until]. Also forgets modes that have ended or that no rule uses
     * any more ([modesInUse]), so a deleted mode left on "until turned off" can't come back on
     * when a rule later reuses its name.
     */
    fun turnOn(
        context: Context,
        mode: String,
        until: Long,
        modesInUse: Collection<String>,
        now: Long = System.currentTimeMillis()
    ) {
        val editor = prefs(context).edit()
        stale(endTimes(context), modesInUse, now).forEach { editor.remove(it) }
        editor.putLong(mode, until).apply()
    }

    fun turnOff(context: Context, mode: String) {
        prefs(context).edit().remove(mode).apply()
    }

    /** The names in [endTimes] whose end time is still ahead of [now]. */
    fun activeAt(endTimes: Map<String, Long>, now: Long): Set<String> =
        endTimes.filterValues { it > now }.keys

    /** Stored modes that are safe to forget: ended, or not used by any rule. */
    fun stale(endTimes: Map<String, Long>, modesInUse: Collection<String>, now: Long): Set<String> =
        endTimes.filter { (name, until) -> until <= now || name !in modesInUse }.keys

    /** When a mode switched on at [now] for [choice] ends; [FOREVER] for one with no end. */
    fun endTimeFor(choice: ModeDuration, now: Long, timeZone: TimeZone = TimeZone.getDefault()): Long =
        when (choice) {
            ModeDuration.ONE_HOUR -> now + HOUR_MILLIS
            ModeDuration.REST_OF_TODAY -> nextMidnight(now, timeZone)
            ModeDuration.UNTIL_TURNED_OFF -> FOREVER
        }

    /** The start of the day after the one [now] falls on. */
    fun nextMidnight(now: Long, timeZone: TimeZone = TimeZone.getDefault()): Long =
        Calendar.getInstance(timeZone).apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            add(Calendar.DAY_OF_MONTH, 1)
        }.timeInMillis

    /**
     * The next time the clock reads [hour]:[minute] after [now]: later today, or tomorrow when
     * that time has passed or is now. "Until 08:00" picked in the evening means tomorrow morning.
     */
    fun nextOccurrence(now: Long, hour: Int, minute: Int, timeZone: TimeZone = TimeZone.getDefault()): Long {
        val calendar = Calendar.getInstance(timeZone).apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (calendar.timeInMillis <= now) calendar.add(Calendar.DAY_OF_MONTH, 1)
        return calendar.timeInMillis
    }

    /**
     * Which day [until] falls on, seen from [now]: 0 today, 1 tomorrow, 2 any later day. By
     * calendar days, not 24-hour steps, so a daylight-saving change can't shift it.
     */
    fun dayOffset(now: Long, until: Long, timeZone: TimeZone = TimeZone.getDefault()): Int {
        val tomorrow = nextMidnight(now, timeZone)
        return when {
            until < tomorrow -> 0
            until < nextMidnight(tomorrow, timeZone) -> 1
            else -> 2
        }
    }

    /**
     * A mode name as stored: trimmed, inner runs of whitespace collapsed and capped at
     * [MAX_NAME_LENGTH], or null when nothing is left.
     */
    fun normalizeName(name: String?): String? =
        name?.trim()?.replace(Regex("\\s+"), " ")?.take(MAX_NAME_LENGTH)?.trim()?.takeIf { it.isNotEmpty() }

    /** The modes [rules] belong to, in the order they first appear. */
    fun modesOf(rules: List<BlockerRule>): List<String> =
        rules.mapNotNull { it.advancedConfig?.mode?.takeIf { m -> m.isNotBlank() } }.distinct()

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** The fixed lengths offered when switching a mode on; a chosen clock time is the other choice. */
enum class ModeDuration {
    ONE_HOUR,
    REST_OF_TODAY,
    UNTIL_TURNED_OFF
}
