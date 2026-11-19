package com.seamless.home.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.seamless.home.HomeViewModel
import com.seamless.home.data.Preset
import com.seamless.home.data.Room
import com.seamless.home.data.VacuumSettings
import com.seamless.home.ui.theme.Accent
import com.seamless.home.ui.theme.SurfaceHigh
import com.seamless.home.ui.theme.TextMuted

/** Selected chips get a visible accent tint; the default is nearly the same as unselected on a dark theme. */
@Composable
private fun chipColors() = FilterChipDefaults.filterChipColors(
    selectedContainerColor = Accent.copy(alpha = 0.30f),
    selectedLabelColor = MaterialTheme.colorScheme.onSurface,
)

// API value -> label, in display order.
private val SUCTION = listOf(
    "quiet" to "Quiet", "balanced" to "Balanced", "turbo" to "Turbo", "max" to "Max", "max_plus" to "Max+",
)
private val WATER = listOf("low" to "Low", "medium" to "Medium", "high" to "High")
private val MODES = listOf("vacuum" to "Vacuum", "vac_and_mop" to "Vacuum + mop", "mop" to "Mop")

/** Full-screen "Rooms & modes": the map, room picker, suction/water/mode, and presets. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VacuumDetailDialog(vm: HomeViewModel) {
    val v by vm.vacuumUi.collectAsState()
    val ui by vm.ui.collectAsState()
    if (!v.open) return
    val home = ui.home ?: return
    val vac = home.vacuum
    var savingPreset by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = vm::closeVacuumScreen,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp)
                // This dialog is its own window, so the activity never sees these touches; tell the
                // idle timer, or dock mode would start while you're using this screen.
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent(PointerEventPass.Initial)
                            vm.onUserActivity()
                        }
                    }
                },
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.background,
        ) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val wide = maxWidth >= 720.dp
                Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Rooms & modes", style = MaterialTheme.typography.headlineSmall)
                            Text(
                                "${vac.name}: ${statusLabel(vac.status)}  ·  ${vac.battery}%",
                                color = TextMuted,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        IconButton(onClick = vm::closeVacuumScreen) {
                            Icon(Icons.Rounded.Close, contentDescription = "Close")
                        }
                    }

                    val mapPanel: @Composable (Modifier) -> Unit = { mod ->
                        MapTiles(v.layout, v.loading, v.error, v.selected, vm::toggleRoom, mod)
                    }
                    val controls: @Composable () -> Unit = {
                        Controls(vm, v.rooms, v.selected, vac.settings, vac.online, home.presets) { savingPreset = true }
                    }

                    if (wide) {
                        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                            mapPanel(Modifier.weight(1.4f).fillMaxHeight())
                            Column(
                                Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(18.dp),
                            ) { controls() }
                        }
                    } else {
                        Column(
                            Modifier.weight(1f).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(18.dp),
                        ) {
                            mapPanel(Modifier.fillMaxWidth().height(260.dp))
                            controls()
                        }
                    }
                }
            }
        }
    }

    if (savingPreset) NamePresetDialog(
        onDismiss = { savingPreset = false },
        onSave = {
            vm.savePreset(it)
            savingPreset = false
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Controls(
    vm: HomeViewModel,
    rooms: List<Room>,
    selected: Set<Int>,
    settings: VacuumSettings,
    online: Boolean,
    presets: List<Preset>,
    onSavePreset: () -> Unit,
) {
    Section("Rooms") {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = vm::selectAllRooms, enabled = rooms.isNotEmpty()) { Text("Select all") }
            TextButton(onClick = vm::clearRooms, enabled = selected.isNotEmpty()) { Text("Clear") }
        }
        if (rooms.isEmpty()) Text("No rooms loaded yet", color = TextMuted)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            rooms.forEach { r ->
                FilterChip(
                    selected = r.id in selected,
                    onClick = { vm.toggleRoom(r.id) },
                    colors = chipColors(),
                    label = { Text(r.name) },
                )
            }
        }
    }

    Section("Suction") {
        Choices(SUCTION, settings.suction, online) { vm.setVacuumSettings(VacuumSettings(suction = it)) }
    }
    Section("Water") {
        Choices(WATER, settings.water, online) { vm.setVacuumSettings(VacuumSettings(water = it)) }
    }
    Section("Mode") {
        Choices(MODES, settings.mode, online) { vm.setVacuumSettings(VacuumSettings(mode = it)) }
    }

    Button(
        onClick = vm::cleanSelected,
        enabled = online && selected.isNotEmpty(),
        modifier = Modifier.fillMaxWidth().height(56.dp),
    ) {
        Text(
            when (selected.size) {
                0 -> "Pick rooms to clean"
                1 -> "Clean 1 room"
                else -> "Clean ${selected.size} rooms"
            },
        )
    }

    Section("Presets") {
        if (presets.isEmpty()) {
            Text("Pick rooms and settings, then save them as a preset.", color = TextMuted)
        }
        presets.forEach { p -> PresetRow(p, rooms, online, onRun = { vm.runPreset(p.id) }, onDelete = { vm.deletePreset(p.id) }) }
        FilledTonalButton(
            onClick = onSavePreset,
            enabled = selected.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) { Text(if (selected.isEmpty()) "Pick rooms to save a preset" else "Save current as preset") }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        content()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Choices(
    options: List<Pair<String, String>>,
    current: String?,
    enabled: Boolean,
    onPick: (String) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        options.forEach { (value, label) ->
            FilterChip(
                selected = value == current,
                onClick = { onPick(value) },
                enabled = enabled,
                colors = chipColors(),
                label = { Text(label) },
            )
        }
    }
}

@Composable
private fun PresetRow(p: Preset, rooms: List<Room>, online: Boolean, onRun: () -> Unit, onDelete: () -> Unit) {
    val names = p.rooms.joinToString(", ") { id -> rooms.firstOrNull { it.id == id }?.name ?: "Room $id" }
    val modes = listOfNotNull(
        SUCTION.firstOrNull { it.first == p.settings.suction }?.second,
        WATER.firstOrNull { it.first == p.settings.water }?.second?.let { "water $it" },
        MODES.firstOrNull { it.first == p.settings.mode }?.second,
    ).joinToString(" · ")
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(SurfaceHigh).padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(p.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOf(names, modes).filter { it.isNotBlank() }.joinToString("  |  "),
                color = TextMuted,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        FilledTonalButton(onClick = onRun, enabled = online) { Text("Run") }
        IconButton(onClick = onDelete, modifier = Modifier.size(44.dp)) {
            Icon(Icons.Rounded.Delete, contentDescription = "Delete ${p.name}", tint = TextMuted)
        }
    }
}

@Composable
private fun NamePresetDialog(onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Save preset") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { if (it.length <= 40) name = it },
                singleLine = true,
                label = { Text("Name, e.g. Kitchen quick") },
            )
        },
        confirmButton = { TextButton(onClick = { onSave(name) }, enabled = name.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
