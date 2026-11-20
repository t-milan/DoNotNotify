package com.donotnotify.donotnotify

import android.content.Context
import android.util.Log
import androidx.annotation.Keep
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.util.Calendar
import java.util.TimeZone

/**
 * When a mode turns itself on: on [days], all day or from the start time to the end time. The
 * end time is exclusive, as in Do Not Disturb schedules (09:00 – 17:00 is off at 17:00), and
 * hours that cross midnight belong to the day they start, as in a rule's own conditions.
 * Stored with Gson, so never rename the fields.
 */
@Keep
data class ModeSchedule(
    val days: Set<Weekday> = Weekday.WORKDAYS,
    val allDay: Boolean = false,
    val startHour: Int = 9,
    val startMinute: Int = 0,
    val endHour: Int = 17,
    val endMinute: Int = 0
) {
    /**
     * The schedule in a rule's terms, so the rule editor's day and time editors and summaries
     * work on it unchanged. Holds the hours as the user set them; [RuleModes.isScheduledAt]
     * makes the end exclusive.
     */
    fun toRuleConfig() = AdvancedRuleConfig(
        isTimeLimitEnabled = !allDay,
        startTimeHour = startHour,
        startTimeMinute = startMinute,
        endTimeHour = endHour,
        endTimeMinute = endMinute,
        daysOfWeek = days
    )

    companion object {
        fun fromRuleConfig(config: AdvancedRuleConfig, allDay: Boolean) = ModeSchedule(
            days = config.daysOfWeek?.takeIf { it.isNotEmpty() } ?: Weekday.WORKDAYS,
            allDay = allDay,
            startHour = config.startTimeHour,
            startMinute = config.startTimeMinute,
            endHour = config.endTimeHour,
            endMinute = config.endTimeMinute
        )
    }
}

/**
 * One mode's state. The mode is on while [onUntil] is ahead (switched on by hand), or while its
 * [schedule] says so, unless [pausedUntil] is ahead (switched off by hand during scheduled time,
 * until that stretch ends). Stored with Gson, so never rename the fields.
 */
@Keep
data class ModeState(
    val onUntil: Long? = null,
    val pausedUntil: Long? = null,
    val schedule: ModeSchedule? = null
)

/**
 * Modes: named sets of rules switched on together, by hand for a while or on a schedule. A rule
 * joins a mode through [AdvancedRuleConfig.mode]; such a rule applies only while its mode is on
 * (`RuleConditions`). A mode exists for as long as some rule names it.
 *
 * Every state change is an end time compared with the clock, never an alarm, so a mode turns
 * on and off on time even across a restart. The logic is pure and takes the time zone, so it is
 * JVM-testable; only [states] and the turn/schedule writers touch storage.
 */
object RuleModes {
    private const val TAG = "RuleModes"
    private const val PREFS = "modes"
    private const val KEY_STATES = "states"

    /** End time of a mode that stays on (or paused) until the user changes it. */
    const val FOREVER = Long.MAX_VALUE

    /** Longest mode name the editor and importer keep. */
    const val MAX_NAME_LENGTH = 40

    private const val MINUTE_MILLIS = 60 * 1000L
    private const val HOUR_MILLIS = 60 * MINUTE_MILLIS

    /** How far ahead [nextChange] looks: a week covers every weekly schedule, plus a day for a pause. */
    private const val LOOKAHEAD_DAYS = 8

    private val gson = Gson()
    private val statesType = object : TypeToken<Map<String, ModeState>>() {}.type

    // ---- storage -----------------------------------------------------------------------

    /** Every stored mode's state. A corrupt store reads as empty rather than failing the listener. */
    fun states(context: Context): Map<String, ModeState> {
        val json = prefs(context).getString(KEY_STATES, null) ?: return emptyMap()
        return try {
            gson.fromJson<Map<String, ModeState>>(json, statesType).orEmpty()
                .mapNotNull { (name, state) -> sanitize(state)?.let { name to it } }
                .toMap()
        } catch (e: Exception) {
            Log.e(TAG, "Unreadable mode states, ignoring them", e)
            emptyMap()
        }
    }

    /** The modes that are on at [now]. */
    fun activeModes(context: Context, now: Long = System.currentTimeMillis()): Set<String> =
        activeAt(states(context), now)

    /** Switches [mode] on by hand until [until]. */
    fun turnOn(context: Context, mode: String, until: Long, modesInUse: Collection<String>, now: Long = System.currentTimeMillis()) =
        update(context, mode, modesInUse, now) { afterTurnOn(it, until) }

    /** Switches [mode] off by hand; during scheduled time it stays off until that stretch ends. */
    fun turnOff(context: Context, mode: String, modesInUse: Collection<String>, now: Long = System.currentTimeMillis()) =
        update(context, mode, modesInUse, now) { afterTurnOff(it, now) }

    /** Sets or clears (null) [mode]'s schedule. */
    fun setSchedule(context: Context, mode: String, schedule: ModeSchedule?, modesInUse: Collection<String>, now: Long = System.currentTimeMillis()) =
        update(context, mode, modesInUse, now) { withSchedule(it, schedule) }

    /** Applies [change] to [mode]'s state and tidies the rest ([tidy]) in the same write. */
    private fun update(
        context: Context,
        mode: String,
        modesInUse: Collection<String>,
        now: Long,
        change: (ModeState) -> ModeState
    ) {
        val states = states(context).toMutableMap()
        states[mode] = change(states[mode] ?: ModeState())
        prefs(context).edit().putString(KEY_STATES, gson.toJson(tidy(states, modesInUse, now))).apply()
    }

    // ---- state changes (pure) --------------------------------------------------------

    fun afterTurnOn(state: ModeState, until: Long) = state.copy(onUntil = until, pausedUntil = null)

    /**
     * Off by hand: the hand-set end time goes, and if the schedule has the mode on right now,
     * a pause holds it off until the scheduled stretch ends, so it comes back next time.
     */
    fun afterTurnOff(state: ModeState, now: Long, timeZone: TimeZone = TimeZone.getDefault()): ModeState {
        val schedule = state.schedule
        val pausedUntil = if (schedule != null && isScheduledAt(schedule, now, timeZone)) {
            nextChange(ModeState(schedule = schedule), now, timeZone) ?: FOREVER
        } else {
            null
        }
        return state.copy(onUntil = null, pausedUntil = pausedUntil)
    }

    /** A new schedule starts fresh: a pause set against the old one no longer applies. */
    fun withSchedule(state: ModeState, schedule: ModeSchedule?) = state.copy(schedule = schedule, pausedUntil = null)

    /**
     * [states] without what can be forgotten: modes no rule uses any more ([modesInUse]), so a
     * deleted mode can't come back on when a rule reuses its name; end times that have passed;
     * and modes left with nothing set.
     */
    fun tidy(states: Map<String, ModeState>, modesInUse: Collection<String>, now: Long): Map<String, ModeState> =
        states.filterKeys { it in modesInUse }
            .mapValues { (_, s) ->
                s.copy(
                    onUntil = s.onUntil?.takeIf { it > now },
                    pausedUntil = s.pausedUntil?.takeIf { it > now }
                )
            }
            .filterValues { it != ModeState() }

    // ---- evaluation (pure) -----------------------------------------------------------

    /** The names in [states] that are on at [now]. */
    fun activeAt(states: Map<String, ModeState>, now: Long, timeZone: TimeZone = TimeZone.getDefault()): Set<String> =
        states.filterValues { isOn(it, now, timeZone) }.keys

    fun isOn(state: ModeState, now: Long, timeZone: TimeZone = TimeZone.getDefault()): Boolean {
        if (state.onUntil != null && state.onUntil > now) return true
        val schedule = state.schedule ?: return false
        if (state.pausedUntil != null && state.pausedUntil > now) return false
        return isScheduledAt(schedule, now, timeZone)
    }

    /**
     * Whether [schedule] has the mode on at [time]. Evaluated as a rule's time window and days
     * ([RuleConditions]), with the end made exclusive by ending the window a minute early.
     */
    fun isScheduledAt(schedule: ModeSchedule, time: Long, timeZone: TimeZone = TimeZone.getDefault()): Boolean {
        if (schedule.days.isEmpty()) return false
        val lastMinute = Math.floorMod(schedule.endHour * 60 + schedule.endMinute - 1, 24 * 60)
        val conditions = schedule.toRuleConfig().copy(endTimeHour = lastMinute / 60, endTimeMinute = lastMinute % 60)
        val calendar = Calendar.getInstance(timeZone).apply { timeInMillis = time }
        val context = MatchContext(
            minuteOfDay = calendar.get(Calendar.HOUR_OF_DAY) * 60 + calendar.get(Calendar.MINUTE),
            dayOfWeek = Weekday.fromCalendarDay(calendar.get(Calendar.DAY_OF_WEEK))
        )
        return RuleConditions.isActive(conditions, context)
    }

    /**
     * The next time after [now] the mode turns on or off by itself, or null if it never does
     * (on until turned off, or scheduled every minute of the week). A mode's state only changes
     * when a hand-set end time passes or the clock reaches a schedule's start, end or midnight,
     * so checking just those moments finds the change exactly.
     */
    fun nextChange(state: ModeState, now: Long, timeZone: TimeZone = TimeZone.getDefault()): Long? {
        val candidates = sortedSetOf<Long>()
        state.onUntil?.takeIf { it > now && it != FOREVER }?.let { candidates += it }
        state.pausedUntil?.takeIf { it > now && it != FOREVER }?.let { candidates += it }
        state.schedule?.let { schedule ->
            for (day in 0..LOOKAHEAD_DAYS) {
                candidates += clockTime(now, day, 0, 0, timeZone)
                candidates += clockTime(now, day, schedule.startHour, schedule.startMinute, timeZone)
                candidates += clockTime(now, day, schedule.endHour, schedule.endMinute, timeZone)
            }
        }
        val current = isOn(state, now, timeZone)
        return candidates.firstOrNull { it > now && isOn(state, it, timeZone) != current }
    }

    // ---- time helpers (pure) ---------------------------------------------------------

    /** When a mode switched on at [now] for [choice] ends; [FOREVER] for one with no end. */
    fun endTimeFor(choice: ModeDuration, now: Long, timeZone: TimeZone = TimeZone.getDefault()): Long =
        when (choice) {
            ModeDuration.ONE_HOUR -> now + HOUR_MILLIS
            ModeDuration.REST_OF_TODAY -> nextMidnight(now, timeZone)
            ModeDuration.UNTIL_TURNED_OFF -> FOREVER
        }

    /** The start of the day after the one [now] falls on. */
    fun nextMidnight(now: Long, timeZone: TimeZone = TimeZone.getDefault()): Long =
        clockTime(now, 1, 0, 0, timeZone)

    /**
     * The next time the clock reads [hour]:[minute] after [now]: later today, or tomorrow when
     * that time has passed or is now. "Until 08:00" picked in the evening means tomorrow morning.
     */
    fun nextOccurrence(now: Long, hour: Int, minute: Int, timeZone: TimeZone = TimeZone.getDefault()): Long {
        val today = clockTime(now, 0, hour, minute, timeZone)
        return if (today > now) today else clockTime(now, 1, hour, minute, timeZone)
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

    /** [hour]:[minute] on the day [daysAhead] calendar days after the one [now] falls on. */
    private fun clockTime(now: Long, daysAhead: Int, hour: Int, minute: Int, timeZone: TimeZone): Long =
        Calendar.getInstance(timeZone).apply {
            timeInMillis = now
            add(Calendar.DAY_OF_MONTH, daysAhead)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    // ---- names -----------------------------------------------------------------------

    /**
     * A mode name as stored: trimmed, inner runs of whitespace collapsed and capped at
     * [MAX_NAME_LENGTH], or null when nothing is left.
     */
    fun normalizeName(name: String?): String? =
        name?.trim()?.replace(Regex("\\s+"), " ")?.take(MAX_NAME_LENGTH)?.trim()?.takeIf { it.isNotEmpty() }

    /** The modes [rules] belong to, in the order they first appear. */
    fun modesOf(rules: List<BlockerRule>): List<String> =
        rules.mapNotNull { it.advancedConfig?.mode?.takeIf { m -> m.isNotBlank() } }.distinct()

    /**
     * Gson builds objects without running constructors, so a missing or unknown value arrives as
     * null even in a non-null field: unknown day names are dropped, and a schedule left with no
     * days is cleared, as a schedule for no days would never turn the mode on.
     */
    @Suppress("USELESS_CAST", "SENSELESS_COMPARISON")
    private fun sanitize(state: ModeState?): ModeState? {
        if (state == null) return null
        val schedule = state.schedule?.let { s ->
            val days = (s.days as Set<Weekday?>?).orEmpty().filterNotNull().toSet()
            if (days.isEmpty()) null else s.copy(days = days)
        }
        return state.copy(schedule = schedule)
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** The fixed lengths offered when switching a mode on; a chosen clock time is the other choice. */
enum class ModeDuration {
    ONE_HOUR,
    REST_OF_TODAY,
    UNTIL_TURNED_OFF
}
