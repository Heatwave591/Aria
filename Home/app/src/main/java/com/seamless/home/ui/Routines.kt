package com.seamless.home.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.seamless.home.HomeViewModel
import com.seamless.home.data.Routine
import com.seamless.home.data.Scene
import com.seamless.home.ui.theme.Accent
import com.seamless.home.ui.theme.Bad
import com.seamless.home.ui.theme.TextMuted

private val DAY_LABELS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

/** "07:30" -> "7:30 AM". */
private fun clock12(time: String): String {
    val (h, m) = time.split(":").map { it.toInt() }
    return "${if (h % 12 == 0) 12 else h % 12}:${"%02d".format(m)} ${if (h < 12) "AM" else "PM"}"
}

private fun daysLabel(days: List<Int>): String = when (days.sorted()) {
    listOf(0, 1, 2, 3, 4, 5, 6) -> "Every day"
    listOf(0, 1, 2, 3, 4) -> "Weekdays"
    listOf(5, 6) -> "Weekends"
    else -> days.sorted().joinToString(", ") { DAY_LABELS[it] }
}

/** The "Routines" list (switch, Edit, Delete, New routine) and the routine editor on top of it. */
@Composable
fun RoutinesDialog(vm: HomeViewModel) {
    val r by vm.routinesUi.collectAsState()
    val ui by vm.ui.collectAsState()
    val scenes = ui.home?.scenes.orEmpty()
    var deleting by remember { mutableStateOf<Routine?>(null) }

    if (r.open) {
        FullScreenPanel(
            title = "Routines",
            vm = vm,
            onClose = vm::closeRoutines,
            actions = {
                Button(onClick = { vm.editRoutine(null) }, enabled = scenes.isNotEmpty()) { Text("New routine") }
                Spacer(Modifier.width(8.dp))
            },
        ) {
            Text(
                "A routine runs a scene at a set time on the days you pick, even when the tablet is off. " +
                    "Times are the home's local time.",
                color = TextMuted,
                style = MaterialTheme.typography.bodyMedium,
            )
            r.error?.let { Text(it, color = Bad) }
            if (r.loading && r.routines.isEmpty()) Text("Loading…", color = TextMuted)
            if (!r.loading && r.routines.isEmpty() && r.error == null) {
                Text("No routines yet. Tap New routine to add one.", color = TextMuted)
            }
            r.routines.forEach { rt ->
                val sceneName = scenes.firstOrNull { it.id == rt.scene }?.name
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Switch(checked = rt.enabled, onCheckedChange = { vm.setRoutineEnabled(rt, it) })
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(rt.name, style = MaterialTheme.typography.titleMedium)
                            Text(
                                "${clock12(rt.time)}${rt.end?.let { " to ${clock12(it)}" } ?: ""}  ·  " +
                                    "${daysLabel(rt.days)}  ·  ${sceneName ?: "scene deleted"}",
                                color = if (sceneName == null) Bad else TextMuted,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        TextButton(onClick = { vm.editRoutine(rt) }) { Text("Edit") }
                        IconButton(onClick = { deleting = rt }) {
                            Icon(Icons.Rounded.Delete, contentDescription = "Delete ${rt.name}")
                        }
                    }
                }
            }
        }
    }

    deleting?.let { d ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete ${d.name}?") },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteRoutine(d.id)
                    deleting = null
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Keep it") } },
        )
    }

    r.editing?.let { RoutineEditDialog(it, scenes, r.editorError, vm::closeRoutineEditor, vm::saveRoutine) }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun RoutineEditDialog(
    routine: Routine,
    scenes: List<Scene>,
    error: String?,
    onDismiss: () -> Unit,
    onSave: (Routine) -> Unit,
) {
    val (h0, m0) = routine.time.split(":").map { it.toInt() }
    val timeState = rememberTimePickerState(initialHour = h0, initialMinute = m0, is24Hour = false)
    var name by remember(routine) { mutableStateOf(routine.name) }
    var days by remember(routine) { mutableStateOf(routine.days.toSet()) }
    var scene by remember(routine) { mutableStateOf(routine.scene.ifBlank { scenes.firstOrNull()?.id ?: "" }) }
    val time = "%02d:%02d".format(timeState.hour, timeState.minute)
    var endOn by remember(routine) { mutableStateOf(routine.end != null) }
    val (eh, em) = (routine.end ?: "23:00").split(":").map { it.toInt() }
    val endState = rememberTimePickerState(initialHour = eh, initialMinute = em, is24Hour = false)
    val end = if (endOn) "%02d:%02d".format(endState.hour, endState.minute) else null
    val sameAsStart = end == time
    val chip = FilterChipDefaults.filterChipColors(
        selectedContainerColor = Accent.copy(alpha = 0.30f),
        selectedLabelColor = MaterialTheme.colorScheme.onSurface,
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (routine.id.isBlank()) "New routine" else "Edit routine") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    name, { name = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Name (optional)") },
                )
                Text("Starts at", style = MaterialTheme.typography.titleSmall)
                TimePicker(state = timeState)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Turn off at a set time", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Turns off the lights this scene turned on" +
                                " (and sends the vacuum home if the scene started it).",
                            color = TextMuted,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    Switch(checked = endOn, onCheckedChange = { endOn = it })
                }
                if (endOn) {
                    TimePicker(state = endState)
                    if (sameAsStart) Text("The end time has to be different from the start.", color = Bad)
                    else if (end != null && end < time) {
                        Text("That is the next day.", color = TextMuted, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Text("Days", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DAY_LABELS.forEachIndexed { i, label ->
                        FilterChip(
                            selected = i in days,
                            onClick = { days = if (i in days) days - i else days + i },
                            colors = chip,
                            label = { Text(label) },
                        )
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AssistChip(onClick = { days = (0..6).toSet() }, label = { Text("Every day") })
                    AssistChip(onClick = { days = (0..4).toSet() }, label = { Text("Weekdays") })
                    AssistChip(onClick = { days = setOf(5, 6) }, label = { Text("Weekends") })
                }
                Text("Scene to run", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    scenes.forEach { s ->
                        FilterChip(
                            selected = scene == s.id,
                            onClick = { scene = s.id },
                            colors = chip,
                            label = { Text("${s.icon}  ${s.name}".trim()) },
                        )
                    }
                }
                error?.let { Text(it, color = Bad) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = days.isNotEmpty() && scene.isNotBlank() && !sameAsStart,
                onClick = {
                    val sceneName = scenes.firstOrNull { it.id == scene }?.name ?: "Routine"
                    onSave(
                        routine.copy(
                            name = name.trim().ifBlank { "$sceneName at ${clock12(time)}" },
                            time = time,
                            days = days.sorted(),
                            scene = scene,
                            end = end,
                        ),
                    )
                },
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
