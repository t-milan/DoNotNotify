package com.donotnotify.donotnotify.ui.components

import android.app.TimePickerDialog
import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.donotnotify.donotnotify.ModeDuration
import com.donotnotify.donotnotify.ModeSchedule
import com.donotnotify.donotnotify.ModeState
import com.donotnotify.donotnotify.R
import com.donotnotify.donotnotify.RuleModes
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * The Rules tab's modes, one row per mode in use: its name, whether it's on and until when,
 * and its schedule if it has one. The switch turns it on (asking how long, [ModeDurationDialog])
 * or off; tapping the name opens its schedule ([ModeScheduleDialog]). [states] and [now] come
 * from the caller, which also dims the rules of modes that are off.
 */
@Composable
fun ModeSwitches(
    modes: List<String>,
    states: Map<String, ModeState>,
    now: Long,
    onTurnOn: (mode: String, until: Long) -> Unit,
    onTurnOff: (mode: String) -> Unit,
    onScheduleChange: (mode: String, schedule: ModeSchedule?) -> Unit
) {
    if (modes.isEmpty()) return
    var askingDurationFor by remember { mutableStateOf<String?>(null) }
    var editingScheduleOf by remember { mutableStateOf<String?>(null) }
    askingDurationFor?.let { mode ->
        ModeDurationDialog(
            mode = mode,
            onChosen = { until ->
                askingDurationFor = null
                onTurnOn(mode, until)
            },
            onDismiss = { askingDurationFor = null }
        )
    }
    editingScheduleOf?.let { mode ->
        ModeScheduleDialog(
            mode = mode,
            initialSchedule = states[mode]?.schedule,
            onSave = { schedule ->
                editingScheduleOf = null
                onScheduleChange(mode, schedule)
            },
            onDismiss = { editingScheduleOf = null }
        )
    }

    Column(modifier = Modifier.padding(top = 12.dp)) {
        Text(
            text = stringResource(R.string.modes_header),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold
        )
        modes.forEach { mode ->
            val state = states[mode] ?: ModeState()
            val on = RuleModes.isOn(state, now)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { editingScheduleOf = mode }
                        .padding(vertical = 6.dp)
                ) {
                    Text(mode, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        modeStateText(state, on, now),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        state.schedule?.let { scheduleSummary(it) } ?: stringResource(R.string.mode_schedule_none),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = on,
                    onCheckedChange = { turnOn -> if (turnOn) askingDurationFor = mode else onTurnOff(mode) }
                )
            }
        }
    }
}

/** "Off", "On until 18:30", "Off until Sat 22 Nov, 00:00", "On until you turn it off", … */
@Composable
private fun modeStateText(state: ModeState, on: Boolean, now: Long): String {
    val change = RuleModes.nextChange(state, now)
    return when {
        change == null && on -> stringResource(R.string.mode_state_on_forever)
        change == null -> stringResource(R.string.mode_state_off)
        on -> stringResource(R.string.mode_state_on_until, untilPhrase(change, now))
        else -> stringResource(R.string.mode_state_off_until, untilPhrase(change, now))
    }
}

/** When [until] is, said as it reads after "until": "midnight", "18:30", "tomorrow, 08:00", "Sat 22 Nov, 08:00". */
@Composable
private fun untilPhrase(until: Long, now: Long): String {
    val context = LocalContext.current
    if (until == RuleModes.nextMidnight(now)) return stringResource(R.string.until_midnight)
    val time = DateFormat.getTimeFormat(context).format(Date(until))
    return when (RuleModes.dayOffset(now, until)) {
        0 -> stringResource(R.string.until_today, time)
        1 -> stringResource(R.string.until_tomorrow, time)
        else -> {
            val pattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEdMMM")
            stringResource(R.string.until_later, DateFormat.format(pattern, until).toString(), time)
        }
    }
}

/** "Sat, Sun · all day" or "Mon – Fri · 09:00 – 17:00", with the rule editor's own summaries. */
@Composable
private fun scheduleSummary(schedule: ModeSchedule): String {
    val config = schedule.toRuleConfig()
    val hours = if (schedule.allDay) stringResource(R.string.mode_schedule_all_day) else TimeWindowOption.summary(config)
    return "${DaysOfWeekOption.summary(config)} · $hours"
}

/**
 * A mode's schedule: when on, the mode turns itself on during the chosen days and hours. The
 * day and time editors are the rule editor's own, so a schedule reads like a rule's conditions.
 * Nothing is applied until Save; saving with the schedule switched off clears it.
 */
@Composable
private fun ModeScheduleDialog(
    mode: String,
    initialSchedule: ModeSchedule?,
    onSave: (ModeSchedule?) -> Unit,
    onDismiss: () -> Unit
) {
    var enabled by remember { mutableStateOf(initialSchedule != null) }
    var schedule by remember { mutableStateOf(initialSchedule ?: ModeSchedule()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(mode) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                SwitchRow(
                    title = stringResource(R.string.mode_schedule),
                    description = stringResource(R.string.mode_schedule_desc),
                    checked = enabled,
                    onCheckedChange = { enabled = it }
                )
                if (enabled) {
                    Spacer(modifier = Modifier.height(12.dp))
                    DaysOfWeekOption.Editor(schedule.toRuleConfig()) {
                        schedule = ModeSchedule.fromRuleConfig(it, schedule.allDay)
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    SwitchRow(
                        title = stringResource(R.string.mode_schedule_all_day),
                        checked = schedule.allDay,
                        onCheckedChange = { schedule = schedule.copy(allDay = it) }
                    )
                    if (!schedule.allDay) {
                        Spacer(modifier = Modifier.height(8.dp))
                        TimeWindowOption.Editor(schedule.toRuleConfig()) {
                            schedule = ModeSchedule.fromRuleConfig(it, allDay = false)
                        }
                        Text(
                            stringResource(R.string.mode_schedule_end_help),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp, start = 4.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(if (enabled) schedule else null) }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

@Composable
private fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    description: String? = null
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (description != null) {
                Text(
                    description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** How long to switch [mode] on for: a fixed length, until a clock time, or until turned off. */
@Composable
private fun ModeDurationDialog(
    mode: String,
    onChosen: (until: Long) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    fun choose(duration: ModeDuration) = onChosen(RuleModes.endTimeFor(duration, System.currentTimeMillis()))
    fun pickTime() {
        // Starts on the next full hour, the likeliest end; the mode ends at the next time
        // the clock shows the time picked, which is tomorrow if it has passed today.
        val start = Calendar.getInstance().apply { add(Calendar.HOUR_OF_DAY, 1) }
        TimePickerDialog(
            context,
            { _, hour, minute -> onChosen(RuleModes.nextOccurrence(System.currentTimeMillis(), hour, minute)) },
            start.get(Calendar.HOUR_OF_DAY),
            0,
            DateFormat.is24HourFormat(context)
        ).show()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.mode_turn_on_title, mode)) },
        text = {
            Column {
                DurationChoice(stringResource(R.string.mode_duration_one_hour)) { choose(ModeDuration.ONE_HOUR) }
                DurationChoice(stringResource(R.string.mode_duration_rest_of_today)) { choose(ModeDuration.REST_OF_TODAY) }
                DurationChoice(stringResource(R.string.mode_duration_until_time)) { pickTime() }
                DurationChoice(stringResource(R.string.mode_duration_until_off)) { choose(ModeDuration.UNTIL_TURNED_OFF) }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

@Composable
private fun DurationChoice(label: String, onClick: () -> Unit) {
    Text(
        text = label,
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 14.dp)
    )
}
