package com.seamless.home.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.seamless.home.HomeViewModel
import com.seamless.home.media.NowPlayingMonitor
import com.seamless.home.ui.theme.SurfaceHigh
import com.seamless.home.ui.theme.TextMuted

@Composable
fun NowPlayingCard(vm: HomeViewModel) {
    val np by vm.nowPlaying.state.collectAsState()
    val context = LocalContext.current

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Music", style = MaterialTheme.typography.titleLarge)
            when {
                !np.hasAccess -> {
                    Text(
                        "Allow notification access so Home can show and control what's playing.",
                        color = TextMuted,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Button(
                        onClick = {
                            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Enable access") }
                }

                !np.active -> {
                    Text("Nothing playing", color = TextMuted, style = MaterialTheme.typography.bodyMedium)
                    FilledTonalButton(
                        onClick = { NowPlayingMonitor.openAppleMusic(context) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Open Apple Music") }
                }

                else -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val art = np.art
                        if (art != null) {
                            Image(
                                bitmap = art.asImageBitmap(),
                                contentDescription = "Album art",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(88.dp).clip(RoundedCornerShape(16.dp)),
                            )
                        } else {
                            Box(
                                Modifier.size(88.dp).clip(RoundedCornerShape(16.dp)).background(SurfaceHigh),
                                contentAlignment = Alignment.Center,
                            ) { Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = TextMuted) }
                        }
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                np.title.ifBlank { "Unknown track" },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (np.artist.isNotBlank()) {
                                Text(
                                    np.artist,
                                    color = TextMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(np.appName, color = TextMuted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilledTonalIconButton(onClick = vm.nowPlaying::previous, modifier = Modifier.size(52.dp)) {
                            Icon(Icons.Rounded.SkipPrevious, contentDescription = "Previous")
                        }
                        FilledIconButton(onClick = vm.nowPlaying::playPause, modifier = Modifier.size(64.dp)) {
                            Icon(
                                if (np.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (np.playing) "Pause" else "Play",
                                modifier = Modifier.size(34.dp),
                            )
                        }
                        FilledTonalIconButton(onClick = vm.nowPlaying::next, modifier = Modifier.size(52.dp)) {
                            Icon(Icons.Rounded.SkipNext, contentDescription = "Next")
                        }
                    }
                }
            }
        }
    }
}
