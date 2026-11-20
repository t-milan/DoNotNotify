package com.donotnotify.donotnotify.ui.components

import android.app.TimePickerDialog
import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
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
import com.donotnotify.donotnotify.R
import com.donotnotify.donotnotify.RuleModes
import java.util.Calendar
import java.util.Date

/**
 * The Rules tab's mode switches, one per mode in use. Turning one on asks how long for
 * ([ModeDurationDialog]); turning it off is immediate. [endTimes] and [now] come from the
 * caller, which also dims the rules of modes that are off.
 */
@Composable
fun ModeSwitches(
    modes: List<String>,
    endTimes: Map<String, Long>,
    now: Long,
    onTurnOn: (mode: String, until: Long) -> Unit,
    onTurnOff: (mode: String) -> Unit
) {
    if (modes.isEmpty()) return
    var askingFor by remember { mutableStateOf<String?>(null) }
    askingFor?.let { mode ->
        ModeDurationDialog(
            mode = mode,
            onChosen = { until ->
                askingFor = null
                onTurnOn(mode, until)
            },
            onDismiss = { askingFor = null }
        )
    }

    Column(modifier = Modifier.padding(top = 12.dp)) {
        Text(
            text = stringResource(R.string.modes_header),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold
        )
        modes.forEach { mode ->
            val until = endTimes[mode]?.takeIf { it > now }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .toggleable(
                        value = until != null,
                        role = Role.Switch,
                        onValueChange = { on -> if (on) askingFor = mode else onTurnOff(mode) }
                    )
                    .padding(vertical = 6.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(mode, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        modeState(until, now),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (until != null) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = until != null, onCheckedChange = null)
            }
        }
    }
}

/** "Off", "On until 18:30", "On until tomorrow, 08:00", "On until you turn it off", … */
@Composable
private fun modeState(until: Long?, now: Long): String {
    val context = LocalContext.current
    return when {
        until == null -> stringResource(R.string.mode_state_off)
        until == RuleModes.FOREVER -> stringResource(R.string.mode_state_on_forever)
        until == RuleModes.nextMidnight(now) -> stringResource(R.string.mode_state_on_until_midnight)
        else -> {
            val time = DateFormat.getTimeFormat(context).format(Date(until))
            when (RuleModes.dayOffset(now, until)) {
                0 -> stringResource(R.string.mode_state_on_until_today, time)
                1 -> stringResource(R.string.mode_state_on_until_tomorrow, time)
                else -> stringResource(
                    R.string.mode_state_on_until_date,
                    DateFormat.getMediumDateFormat(context).format(Date(until)),
                    time
                )
            }
        }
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
