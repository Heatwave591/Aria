package com.seamless.home.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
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

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            // onPress fires on touch-down, so the dock screen wakes immediately and the touch
            // doesn't fall through onto a button underneath.
            .pointerInput(Unit) { detectTapGestures(onPress = { onWake() }) },
        contentAlignment = Alignment.Center,
    ) {
        // The clock scales to whatever screen this is: about 0.27 of the width keeps "12:34" inside it
        // (portrait phone), and 0.42 of the height leaves room for the lines below (landscape phone).
        // On the tablet both limits are above the original 210, so it looks the same as before.
        val clock = minOf(210f, maxWidth.value * 0.27f, maxHeight.value * 0.42f)
        val small = clock < 150f
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                now.format(DateTimeFormatter.ofPattern("h:mm")),
                color = CLOCK_COLOR,
                fontSize = clock.sp,
                fontWeight = FontWeight.Thin,
                maxLines = 1,
            )
            Text(
                now.format(DateTimeFormatter.ofPattern("EEEE, MMMM d")),
                color = TextMuted,
                fontSize = if (small) 20.sp else 30.sp,
                fontWeight = FontWeight.Light,
            )
            vacuumLine?.let { DockLine(it, small) }
            musicLine?.let { DockLine("♪  $it", small) }
        }
    }
}

private val ACTIVE_VACUUM = setOf("cleaning", "paused", "returning")

@Composable
private fun DockLine(text: String, small: Boolean) {
    Text(
        text,
        color = TextMuted,
        fontSize = if (small) 16.sp else 22.sp,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = if (small) 10.dp else 18.dp, start = 24.dp, end = 24.dp),
    )
}
