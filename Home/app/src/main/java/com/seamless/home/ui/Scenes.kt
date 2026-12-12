package com.seamless.home.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.seamless.home.HomeViewModel
import com.seamless.home.SceneEditorUi
import com.seamless.home.data.LightState
import com.seamless.home.data.Preset
import com.seamless.home.data.Rgb
import com.seamless.home.data.SceneFull
import com.seamless.home.data.SceneStep
import com.seamless.home.ui.theme.Accent
import com.seamless.home.ui.theme.Bad
import com.seamless.home.ui.theme.TextMuted

/** How one light should end up when the scene runs. Exactly one of [color] and [kelvin] is set, or neither. */
private data class LightSetting(val on: Boolean, val brightness: Int, val color: Rgb?, val kelvin: Int?)

private val ICONS = listOf("🌇", "🎬", "☀️", "🚪", "🌙", "🎉", "📖", "🍽️", "💡", "🧹", "✨", "❤️", "🌿", "🎮")

private val WHITES = listOf(2700 to "Warm white", 4000 to "Neutral", 6500 to "Cool white")

// Vacuum choices for a scene: API value (null = leave it alone) -> label.
private val VACUUM_CHOICES = listOf(
    null to "No change", "start" to "Start cleaning", "dock" to "Dock", "pause" to "Pause", "find" to "Find",
)

@Composable
private fun chipColors() = FilterChipDefaults.filterChipColors(
    selectedContainerColor = Accent.copy(alpha = 0.30f),
    selectedLabelColor = MaterialTheme.colorScheme.onSurface,
)

/**
 * A full-screen panel like "Rooms & modes": title, optional buttons on the right, a Close button, and a
 * scrolling body. It is its own window, so it also tells the idle timer about touches (or dock mode would
 * start while you're using it).
 */
@Composable
internal fun FullScreenPanel(
    title: String,
    vm: HomeViewModel,
    onClose: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp)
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
            Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                    actions()
                    IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, contentDescription = "Close") }
                }
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    content = content,
                )
            }
        }
    }
}

/** The "Scenes" list (Run, Edit, Delete, New scene) and the scene editor on top of it. */
@Composable
fun ScenesDialog(vm: HomeViewModel) {
    val s by vm.scenesUi.collectAsState()
    val ui by vm.ui.collectAsState()
    val home = ui.home
    var deleting by remember { mutableStateOf<SceneFull?>(null) }

    if (s.open) {
        FullScreenPanel(
            title = "Scenes",
            vm = vm,
            onClose = vm::closeScenes,
            actions = {
                Button(onClick = vm::newScene, enabled = !s.preparing) {
                    Text(if (s.preparing) "Starting…" else "New scene")
                }
                Spacer(Modifier.width(8.dp))
            },
        ) {
            Text(
                "A scene sets any lights and the vacuum in one tap. Run it here, from the dashboard, or from a routine.",
                color = TextMuted,
                style = MaterialTheme.typography.bodyMedium,
            )
            s.error?.let { Text(it, color = Bad) }
            if (s.loading && s.scenes.isEmpty()) Text("Loading…", color = TextMuted)
            s.scenes.forEach { sc ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${sc.icon}  ${sc.name}".trim(), style = MaterialTheme.typography.titleMedium)
                            Text(sceneSummary(sc), color = TextMuted, style = MaterialTheme.typography.bodyMedium)
                        }
                        FilledTonalButton(onClick = { vm.runScene(sc.id) }) { Text("Run") }
                        Spacer(Modifier.width(8.dp))
                        TextButton(onClick = { vm.editScene(sc) }) { Text("Edit") }
                        IconButton(onClick = { deleting = sc }) {
                            Icon(Icons.Rounded.Delete, contentDescription = "Delete ${sc.name}")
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
            text = { Text("It can't be undone. A routine that uses it has to be changed or deleted first.") },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteScene(d.id)
                    deleting = null
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Keep it") } },
        )
    }

    val ed = s.editor
    if (ed != null && home != null) SceneEditorDialog(vm, ed, home.lights, home.presets, s.editorError)
}

private fun sceneSummary(sc: SceneFull): String {
    val parts = mutableListOf<String>()
    val lightSteps = sc.steps.filter { it.light != null }
    if (lightSteps.any { it.light == "all" }) parts += "all lights"
    else if (lightSteps.isNotEmpty()) parts += "${lightSteps.size} light${if (lightSteps.size == 1) "" else "s"}"
    sc.steps.firstOrNull { it.vacuum != null }?.let { parts += "vacuum: ${it.vacuum}" }
    if (sc.steps.any { it.preset != null }) parts += "clean preset"
    return parts.joinToString("  ·  ").ifBlank { "Does nothing yet" }
}

// --- the editor ---------------------------------------------------------------------------------

private fun defaultFor(light: LightState) = LightSetting(
    on = true,
    brightness = light.brightness.coerceIn(1, 100),
    color = if (light.kelvin > 0) null else light.color,
    kelvin = light.kelvin.takeIf { it > 0 },
)

/** The lights a scene sets, from its steps ("all" is spread over every light; later steps win). */
private fun initialSettings(steps: List<SceneStep>, lights: List<LightState>): Map<String, LightSetting> {
    val map = linkedMapOf<String, LightSetting>()
    steps.forEach { st ->
        val ids = when (st.light) {
            null -> emptyList()
            "all" -> lights.map { it.id }
            else -> listOf(st.light)
        }
        ids.forEach { id ->
            val l = lights.firstOrNull { it.id == id } ?: return@forEach
            val prev = map[id]
            map[id] = LightSetting(
                on = st.on ?: prev?.on ?: true,
                brightness = st.brightness ?: prev?.brightness ?: l.brightness.coerceIn(1, 100),
                color = st.color ?: (if (st.kelvin != null) null else prev?.color),
                kelvin = st.kelvin ?: (if (st.color != null) null else prev?.kelvin),
            )
        }
    }
    return map
}

private fun initialVacuum(steps: List<SceneStep>): String? =
    steps.firstNotNullOfOrNull { it.vacuum ?: it.preset?.let { p -> "preset:$p" } }

private fun toSteps(settings: Map<String, LightSetting>, lights: List<LightState>, vacuum: String?): List<SceneStep> {
    val out = mutableListOf<SceneStep>()
    lights.forEach { l ->
        val s = settings[l.id] ?: return@forEach
        out += if (s.on) {
            SceneStep(light = l.id, on = true, brightness = s.brightness, color = s.color, kelvin = if (s.color == null) s.kelvin else null)
        } else {
            SceneStep(light = l.id, on = false)
        }
    }
    when {
        vacuum == null -> {}
        vacuum.startsWith("preset:") -> out += SceneStep(preset = vacuum.removePrefix("preset:"))
        else -> out += SceneStep(vacuum = vacuum)
    }
    return out
}

private fun settingSummary(s: LightSetting?): String = when {
    s == null -> "Not part of this scene"
    !s.on -> "Turns off"
    else -> {
        val look = when {
            s.kelvin != null -> WHITES.firstOrNull { it.first == s.kelvin }?.second ?: "${s.kelvin}K"
            s.color != null -> "colour"
            else -> null
        }
        listOfNotNull("On", "${s.brightness}%", look).joinToString("  ·  ")
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SceneEditorDialog(
    vm: HomeViewModel,
    ed: SceneEditorUi,
    lights: List<LightState>,
    presets: List<Preset>,
    error: String?,
) {
    var name by remember(ed) { mutableStateOf(ed.name) }
    var icon by remember(ed) { mutableStateOf(ed.icon) }
    var settings by remember(ed) { mutableStateOf(initialSettings(ed.steps, lights)) }
    var vacuum by remember(ed) { mutableStateOf(initialVacuum(ed.steps)) }
    var open by remember(ed) { mutableStateOf<String?>(null) } // the light whose controls are showing
    val steps = toSteps(settings, lights, vacuum)
    val groups = lights.map { it.group }.filter { it.isNotBlank() }.distinct()

    FullScreenPanel(
        title = if (ed.id == null) "New scene" else "Edit scene",
        vm = vm,
        onClose = vm::closeSceneEditor,
        actions = {
            TextButton(onClick = vm::closeSceneEditor) { Text("Cancel") }
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = { vm.saveScene(ed.id, name, icon, steps) },
                enabled = name.isNotBlank() && steps.isNotEmpty(),
            ) { Text("Save") }
            Spacer(Modifier.width(8.dp))
        },
    ) {
        if (ed.id == null) {
            Text(
                "This starts from your lights as they are right now. Untick any you don't want, or tap one to change it.",
                color = TextMuted,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        OutlinedTextField(
            name, { name = it }, singleLine = true, label = { Text("Scene name") }, modifier = Modifier.fillMaxWidth(),
        )
        Text("Icon", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ICONS.forEach { i ->
                FilterChip(
                    selected = icon == i,
                    onClick = { icon = if (icon == i) "" else i },
                    colors = chipColors(),
                    label = { Text(i, fontSize = 20.sp) },
                )
            }
        }

        Text("Lights", style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AssistChip(
                onClick = { settings = lights.associate { it.id to (settings[it.id] ?: defaultFor(it)) } },
                label = { Text("All lights") },
            )
            AssistChip(onClick = { settings = emptyMap() }, label = { Text("None") })
            groups.forEach { g ->
                AssistChip(
                    onClick = {
                        val members = lights.filter { it.group == g }
                        settings = if (members.all { it.id in settings }) {
                            settings - members.map { it.id }.toSet()
                        } else {
                            settings + members.filter { it.id !in settings }.associate { it.id to defaultFor(it) }
                        }
                    },
                    label = { Text(g) },
                )
            }
        }
        lights.forEach { l ->
            LightStepCard(
                light = l,
                setting = settings[l.id],
                expanded = open == l.id,
                onInclude = { on ->
                    settings = if (on) settings + (l.id to defaultFor(l)) else settings - l.id
                    open = if (on) l.id else null
                },
                onExpand = { open = if (open == l.id) null else l.id },
                onChange = { settings = settings + (l.id to it) },
            )
        }

        Text("Vacuum", style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            (VACUUM_CHOICES + presets.map { "preset:${it.id}" to "Clean: ${it.name}" }).forEach { (key, label) ->
                FilterChip(selected = vacuum == key, onClick = { vacuum = key }, colors = chipColors(), label = { Text(label) })
            }
        }
        error?.let { Text(it, color = Bad) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LightStepCard(
    light: LightState,
    setting: LightSetting?,
    expanded: Boolean,
    onInclude: (Boolean) -> Unit,
    onExpand: () -> Unit,
    onChange: (LightSetting) -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable(enabled = setting != null, onClick = onExpand),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = setting != null, onCheckedChange = onInclude)
                Column(Modifier.weight(1f)) {
                    Text(
                        if (light.group.isBlank()) light.name else "${light.name}  ·  ${light.group}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(settingSummary(setting), color = TextMuted, style = MaterialTheme.typography.bodyMedium)
                }
                if (setting != null) Text(if (expanded) "Done" else "Change", color = Accent, modifier = Modifier.padding(end = 8.dp))
            }
            if (setting != null && expanded) {
                Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("On", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        Switch(checked = setting.on, onCheckedChange = { onChange(setting.copy(on = it)) })
                    }
                    if (setting.on) {
                        var dragging by remember(setting.brightness) { mutableFloatStateOf(setting.brightness.toFloat()) }
                        Text("Brightness  ${dragging.toInt()}%", color = TextMuted, style = MaterialTheme.typography.bodyMedium)
                        Slider(
                            value = dragging,
                            onValueChange = { dragging = it },
                            onValueChangeFinished = { onChange(setting.copy(brightness = dragging.toInt())) },
                            valueRange = 1f..100f,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            WHITES.forEach { (k, label) ->
                                FilterChip(
                                    selected = setting.kelvin == k,
                                    onClick = { onChange(setting.copy(kelvin = k, color = null)) },
                                    colors = chipColors(),
                                    label = { Text(label) },
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            SWATCHES.forEach { c ->
                                val selected = setting.color?.near(c) == true
                                Box(
                                    Modifier.size(38.dp).clip(CircleShape).background(c.toColor())
                                        .border(
                                            if (selected) BorderStroke(3.dp, Color.White) else BorderStroke(0.dp, Color.Transparent),
                                            CircleShape,
                                        )
                                        .clickable { onChange(setting.copy(color = c, kelvin = null)) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
