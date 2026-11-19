package com.seamless.home.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seamless.home.HomeViewModel
import com.seamless.home.data.LightState
import com.seamless.home.data.Preset
import com.seamless.home.data.Rgb
import com.seamless.home.data.Scene
import com.seamless.home.data.VacuumState
import com.seamless.home.ui.theme.Bad
import com.seamless.home.ui.theme.Ok
import com.seamless.home.ui.theme.SurfaceHigh
import com.seamless.home.ui.theme.TextMuted
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs

private val SWATCHES = listOf(
    Rgb(255, 180, 107), // warm white
    Rgb(255, 244, 229), // white
    Rgb(255, 64, 64),
    Rgb(255, 140, 40),
    Rgb(60, 220, 120),
    Rgb(70, 130, 255),
    Rgb(170, 100, 255),
    Rgb(255, 100, 180),
)

private fun Rgb.toColor() = Color(red = r, green = g, blue = b)

private fun Rgb.near(o: Rgb) = abs(r - o.r) + abs(g - o.g) + abs(b - o.b) < 24

@Composable
fun HomeScreen(vm: HomeViewModel) {
    val dock by vm.dock.collectAsState()
    Box(Modifier.fillMaxSize()) {
        Dashboard(vm)
        if (dock) DockScreen(vm, onWake = vm::wake)
    }
}

@Composable
private fun Dashboard(vm: HomeViewModel) {
    val ui by vm.ui.collectAsState()
    val dock by vm.dock.collectAsState()
    val idleMinutes by vm.idleMinutes.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    var showSettings by remember { mutableStateOf(false) }

    // The settings dialog floats above the dock screen, so close it when dock mode starts.
    LaunchedEffect(dock) { if (dock) showSettings = false }

    LaunchedEffect(ui.notice) {
        ui.notice?.let {
            snackbar.showSnackbar(it)
            vm.clearNotice()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        BoxWithConstraints(Modifier.padding(pad).fillMaxSize()) {
            val wide = maxWidth >= 720.dp
            Column(
                Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                Header(ui.connected, ui.error, onDock = vm::enterDockNow) { showSettings = true }
                val home = ui.home
                when {
                    home == null -> Text(
                        if (ui.error != null) "Can't reach the home bridge at ${ui.baseUrl}" else "Connecting…",
                        color = TextMuted,
                        style = MaterialTheme.typography.titleMedium,
                    )

                    wide -> {
                        ScenesRow(home.scenes, vm::runScene)
                        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                            Column(
                                Modifier.weight(1.5f).fillMaxHeight().verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                            ) { Lights(home.lights, vm) }
                            Column(
                                Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                VacuumCard(home.vacuum, home.presets, vm)
                                NowPlayingCard(vm)
                            }
                        }
                    }

                    else -> Column(
                        Modifier.weight(1f).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        ScenesRow(home.scenes, vm::runScene)
                        VacuumCard(home.vacuum, home.presets, vm)
                        NowPlayingCard(vm)
                        Lights(home.lights, vm)
                    }
                }
            }
        }
    }

    VacuumDetailDialog(vm)

    if (showSettings) SettingsDialog(ui.baseUrl, idleMinutes, { showSettings = false }) { url, idle ->
        vm.setBaseUrl(url)
        vm.setIdleMinutes(idle)
        showSettings = false
    }
}

@Composable
private fun Header(connected: Boolean, error: String?, onDock: () -> Unit, onSettings: () -> Unit) {
    val now by produceState(LocalDateTime.now()) {
        while (true) {
            value = LocalDateTime.now()
            delay(1_000)
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                now.format(DateTimeFormatter.ofPattern("h:mm")),
                fontSize = 64.sp,
                fontWeight = FontWeight.Light,
            )
            Text(
                now.format(DateTimeFormatter.ofPattern("EEEE, MMMM d")),
                color = TextMuted,
                style = MaterialTheme.typography.titleMedium,
            )
        }
        Box(Modifier.size(10.dp).clip(CircleShape).background(if (connected) Ok else Bad))
        Spacer(Modifier.width(8.dp))
        Text(
            if (connected) "Connected" else (error ?: "Offline"),
            color = TextMuted,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            modifier = Modifier.width(if (connected) 90.dp else 220.dp),
        )
        TextButton(onClick = onDock) { Text("Dock mode") }
        TextButton(onClick = onSettings) { Text("Settings") }
    }
}

@Composable
private fun ScenesRow(scenes: List<Scene>, onRun: (String) -> Unit) {
    if (scenes.isEmpty()) return
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        scenes.forEach { s ->
            FilledTonalButton(onClick = { onRun(s.id) }, modifier = Modifier.height(56.dp)) {
                Text("${s.icon}  ${s.name}".trim(), fontSize = 16.sp)
            }
        }
    }
}

@Composable
private fun Lights(lights: List<LightState>, vm: HomeViewModel) {
    Text("Lights", style = MaterialTheme.typography.titleLarge)
    if (lights.isEmpty()) Text("No lights configured", color = TextMuted)
    lights.forEach { LightCard(it, vm) }
}

@Composable
private fun panelColors() = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)

@Composable
private fun LightCard(light: LightState, vm: HomeViewModel) {
    var dragging by remember(light.brightness) { mutableFloatStateOf(light.brightness.toFloat()) }
    Card(colors = panelColors(), shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(16.dp).clip(CircleShape)
                        .background(if (light.on && light.online) light.color.toColor() else SurfaceHigh),
                )
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(light.name, style = MaterialTheme.typography.titleMedium)
                    Text(
                        when {
                            !light.online -> "Offline"
                            light.on -> "${light.brightness}%"
                            else -> "Off"
                        },
                        color = if (light.online) TextMuted else Bad,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Switch(checked = light.on, enabled = light.online, onCheckedChange = { vm.setLight(light.id, on = it) })
            }
            if (light.on && light.online) {
                Slider(
                    value = dragging,
                    onValueChange = { dragging = it },
                    onValueChangeFinished = { vm.setLight(light.id, brightness = dragging.toInt()) },
                    valueRange = 1f..100f,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    SWATCHES.forEach { c ->
                        val selected = light.color.near(c)
                        Box(
                            Modifier.size(38.dp).clip(CircleShape).background(c.toColor())
                                .border(
                                    if (selected) BorderStroke(3.dp, Color.White) else BorderStroke(0.dp, Color.Transparent),
                                    CircleShape,
                                )
                                .clickable { vm.setLight(light.id, color = c) },
                        )
                    }
                }
            }
        }
    }
}

internal fun statusLabel(s: String) = when (s) {
    "docked" -> "Docked"
    "cleaning" -> "Cleaning"
    "paused" -> "Paused"
    "returning" -> "Returning to dock"
    "idle" -> "Idle"
    else -> "Unavailable"
}

@Composable
private fun VacuumCard(v: VacuumState, presets: List<Preset>, vm: HomeViewModel) {
    val cleaning = v.status == "cleaning"
    Card(colors = panelColors(), shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(v.name, style = MaterialTheme.typography.titleLarge)
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    statusLabel(v.status),
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Light,
                    color = if (v.online) MaterialTheme.colorScheme.onSurface else Bad,
                    modifier = Modifier.weight(1f),
                )
                if (v.online && v.charging) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 5.dp)) {
                        Icon(
                            Icons.Rounded.Bolt,
                            contentDescription = null,
                            tint = TextMuted,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(2.dp))
                        Text("Charging", color = TextMuted, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            if (v.online) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LinearProgressIndicator(
                        progress = { v.battery / 100f },
                        modifier = Modifier.weight(1f).height(8.dp).clip(CircleShape),
                    )
                    Spacer(Modifier.width(12.dp))
                    Text("${v.battery}%", color = TextMuted)
                }
            }
            v.error?.let { Text(it, color = Bad, style = MaterialTheme.typography.bodyMedium) }
            Button(
                onClick = { vm.vacuum(if (cleaning) "pause" else "start") },
                enabled = v.online,
                modifier = Modifier.fillMaxWidth().height(56.dp),
            ) { Text(if (cleaning) "Pause" else "Start cleaning", fontSize = 16.sp) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                FilledTonalButton(
                    onClick = { vm.vacuum("dock") },
                    enabled = v.online,
                    modifier = Modifier.weight(1f).height(52.dp),
                ) { Text("Dock") }
                FilledTonalButton(
                    onClick = { vm.vacuum("find") },
                    enabled = v.online,
                    modifier = Modifier.weight(1f).height(52.dp),
                ) { Text("Find") }
            }
            FilledTonalButton(
                onClick = vm::openVacuumScreen,
                enabled = v.online,
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text("Rooms & modes") }
            if (presets.isNotEmpty()) {
                Text("Presets", color = TextMuted, style = MaterialTheme.typography.bodySmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    presets.forEach { p ->
                        AssistChip(onClick = { vm.runPreset(p.id) }, enabled = v.online, label = { Text(p.name) })
                    }
                }
            }
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun SettingsDialog(
    current: String,
    currentIdle: Int,
    onDismiss: () -> Unit,
    onSave: (url: String, idleMinutes: Int) -> Unit,
) {
    var text by remember { mutableStateOf(current) }
    var idle by remember { mutableStateOf(currentIdle) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Settings") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(text, { text = it }, singleLine = true, label = { Text("Home bridge address") })
                Text("e.g. http://192.168.1.50:8000", color = TextMuted, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                Text("Dock mode after", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "Off", 1 to "1 min", 2 to "2 min", 5 to "5 min", 10 to "10 min").forEach { (minutes, label) ->
                        FilterChip(selected = idle == minutes, onClick = { idle = minutes }, label = { Text(label) })
                    }
                }
                Text(
                    "A big dimmed clock after this long without a touch. Touch it to wake.",
                    color = TextMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSave(text, idle) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
