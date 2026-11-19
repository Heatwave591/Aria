package com.seamless.home.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seamless.home.HomeViewModel
import com.seamless.home.ui.theme.TextMuted
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

// Soft rather than pure white: this is meant to be glanced at in a dark room.
private val CLOCK_COLOR = Color(0xFFB4BCC8)

/**
 * The idle screen: a big dim clock on black. It also says what the vacuum is doing, and what's
 * playing, but only when there is something to say. Touching anywhere goes back to the dashboard.
 */
@Composable
fun DockScreen(vm: HomeViewModel, onWake: () -> Unit) {
    val ui by vm.ui.collectAsState()
    val music by vm.nowPlaying.state.collectAsState()
    val now by produceState(LocalDateTime.now()) {
        while (true) {
            value = LocalDateTime.now()
            delay(1_000)
        }
    }

    val vacuum = ui.home?.vacuum
    val vacuumLine = vacuum
        ?.takeIf { it.online && it.status in ACTIVE_VACUUM }
        ?.let { "${it.name}  ·  ${statusLabel(it.status)}  ·  ${it.battery}%" }
    val musicLine = music
        .takeIf { it.active && it.playing && it.title.isNotBlank() }
        ?.let { listOf(it.title, it.artist).filter { s -> s.isNotBlank() }.joinToString("  ·  ") }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            // onPress fires on touch-down, so the dock screen wakes immediately and the touch
            // doesn't fall through onto a button underneath.
            .pointerInput(Unit) { detectTapGestures(onPress = { onWake() }) },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                now.format(DateTimeFormatter.ofPattern("h:mm")),
                color = CLOCK_COLOR,
                fontSize = 210.sp,
                fontWeight = FontWeight.Thin,
            )
            Text(
                now.format(DateTimeFormatter.ofPattern("EEEE, MMMM d")),
                color = TextMuted,
                fontSize = 30.sp,
                fontWeight = FontWeight.Light,
            )
            vacuumLine?.let { DockLine(it) }
            musicLine?.let { DockLine("♪  $it") }
        }
    }
}

private val ACTIVE_VACUUM = setOf("cleaning", "paused", "returning")

@Composable
private fun DockLine(text: String) {
    Text(
        text,
        color = TextMuted,
        fontSize = 22.sp,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = 18.dp, start = 48.dp, end = 48.dp),
    )
}
