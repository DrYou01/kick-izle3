package com.dryou.kickizle

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.LayoutInflater
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import kotlin.math.max

data class QualityOpt(val label: String, val groupIndex: Int, val trackIndex: Int)

private fun fmtSec(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val m = s / 60
    return if (m > 0) "${m}dk ${s % 60}sn" else "${s}sn"
}

@Composable
fun PlayerScreen(slug: String, name: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val activity = context as? Activity
    val view = LocalView.current

    var url by remember { mutableStateOf<String?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    var fullscreen by remember { mutableStateOf(false) }
    var lowLatency by remember { mutableStateOf(true) }

    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    var liveOffsetMs by remember { mutableLongStateOf(-1L) }
    var posMs by remember { mutableLongStateOf(0L) }
    var durMs by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(true) }
    var speed by remember { mutableFloatStateOf(1f) }
    var qualities by remember { mutableStateOf<List<QualityOpt>>(emptyList()) }
    var selectedQuality by remember { mutableStateOf<String?>(null) }
    var qualityMenu by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }

    val player = remember {
        ExoPlayer.Builder(context)
            .setLoadControl(DefaultLoadControl.Builder().setBackBuffer(10 * 60_000, true).build())
            .build()
    }

    fun exitFullscreen() {
        fullscreen = false
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        activity?.window?.let { w ->
            WindowCompat.getInsetsController(w, view).show(WindowInsetsCompat.Type.systemBars())
        }
    }

    DisposableEffect(Unit) {
        val listener = object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                val list = ArrayList<QualityOpt>()
                tracks.groups.forEachIndexed { gi, g ->
                    if (g.type == C.TRACK_TYPE_VIDEO) {
                        for (ti in 0 until g.length) {
                            val f = g.getTrackFormat(ti)
                            if (f.height > 0) {
                                val fps = if (f.frameRate > 0) " ${f.frameRate.toInt()}fps" else ""
                                list += QualityOpt("${f.height}p$fps", gi, ti)
                            }
                        }
                    }
                }
                qualities = list.sortedByDescending { it.label.substringBefore("p").toIntOrNull() ?: 0 }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
            exitFullscreen()
        }
    }

    LaunchedEffect(slug) {
        try {
            url = KickApi.playbackUrl(slug)
                ?: throw Exception("Yayın adresi bulunamadı (kanal çevrimdışı olabilir).")
        } catch (e: Exception) {
            err = e.message ?: e.toString()
        }
    }

    LaunchedEffect(url, lowLatency) {
        val u = url ?: return@LaunchedEffect
        val live = MediaItem.LiveConfiguration.Builder()
            .setTargetOffsetMs(if (lowLatency) 2500 else 10_000)
            .setMinOffsetMs(if (lowLatency) 1500 else 5_000)
            .setMaxOffsetMs(if (lowLatency) 6_000 else 30_000)
            .setMinPlaybackSpeed(0.95f)
            .setMaxPlaybackSpeed(if (lowLatency) 1.08f else 1.03f)
            .build()
        player.setMediaItem(MediaItem.Builder().setUri(u).setLiveConfiguration(live).build())
        player.prepare()
        player.playWhenReady = true
        selectedQuality = null
    }

    // Gecikme ve konum bilgisini periyodik güncelle
    LaunchedEffect(Unit) {
        while (true) {
            val lo = player.currentLiveOffset
            liveOffsetMs = if (lo == C.TIME_UNSET) -1L else lo
            posMs = player.currentPosition
            durMs = player.duration.let { if (it == C.TIME_UNSET) 0L else it }
            speed = player.playbackParameters.speed
            delay(500)
        }
    }

    BackHandler {
        if (fullscreen) exitFullscreen() else onBack()
    }

    fun toggleFullscreen() {
        if (fullscreen) {
            exitFullscreen()
        } else {
            fullscreen = true
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            activity?.window?.let { w ->
                val c = WindowCompat.getInsetsController(w, view)
                c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                c.hide(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    fun clampOffset(o: Offset, s: Float): Offset {
        val maxX = boxSize.width * (s - 1f) / 2f
        val maxY = boxSize.height * (s - 1f) / 2f
        return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
    }

    val videoBox: @Composable (Modifier) -> Unit = { mod ->
        Box(
            mod
                .background0()
                .clipToBounds()
                .onSizeChanged { boxSize = it }
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val ns = (scale * zoom).coerceIn(1f, 6f)
                        scale = ns
                        offset = if (ns <= 1f) Offset.Zero else clampOffset(offset + pan, ns)
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = { scale = 1f; offset = Offset.Zero })
                }
        ) {
            AndroidView(
                factory = { c ->
                    (LayoutInflater.from(c).inflate(R.layout.player_view, null) as PlayerView).apply {
                        this.player = player
                        keepScreenOn = true
                    }
                },
                modifier = Modifier.fillMaxSize().graphicsLayer(
                    scaleX = scale, scaleY = scale,
                    translationX = offset.x, translationY = offset.y,
                ),
            )
            err?.let {
                Text("Hata: $it", color = Color(0xFFFF6B6B), modifier = Modifier.align(Alignment.Center).padding(16.dp))
            }
        }
    }

    val controls: @Composable () -> Unit = {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // Gecikme bilgisi
            val latText = if (liveOffsetMs >= 0) "Gecikme: ${"%.1f".format(liveOffsetMs / 1000f)} sn" else "Gecikme: -"
            Text(
                "$latText   ·   Hız: ${"%.2f".format(speed)}x   ·   Zoom: ${"%.1f".format(scale)}x",
                style = MaterialTheme.typography.labelLarge, color = KickGreen,
            )

            // Geri sarma çubuğu
            if (durMs > 0) {
                val shown = if (dragging) dragValue else posMs.toFloat().coerceIn(0f, durMs.toFloat())
                Slider(
                    value = shown,
                    onValueChange = { dragging = true; dragValue = it },
                    onValueChangeFinished = { player.seekTo(dragValue.toLong()); dragging = false },
                    valueRange = 0f..max(durMs.toFloat(), 1f),
                )
                Text(
                    "Geri sarılabilir pencere: ${fmtSec(durMs)}  ·  Canlı uca uzaklık: ${fmtSec(durMs - shown.toLong())}",
                    style = MaterialTheme.typography.labelSmall, color = Color.Gray,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { player.seekTo(max(0, player.currentPosition - 30_000)) },
                    contentPadding = PaddingValues(horizontal = 8.dp)) { Text("-30") }
                OutlinedButton(onClick = { player.seekTo(max(0, player.currentPosition - 10_000)) },
                    contentPadding = PaddingValues(horizontal = 8.dp)) { Text("-10") }
                Button(onClick = { if (player.isPlaying) player.pause() else player.play() },
                    contentPadding = PaddingValues(horizontal = 12.dp)) { Text(if (playing) "Duraklat" else "Oynat") }
                OutlinedButton(onClick = { player.seekTo(player.currentPosition + 10_000) },
                    contentPadding = PaddingValues(horizontal = 8.dp)) { Text("+10") }
                Button(onClick = { player.seekToDefaultPosition(); player.play() },
                    contentPadding = PaddingValues(horizontal = 12.dp)) { Text("Canlı") }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(
                    selected = lowLatency, onClick = { lowLatency = !lowLatency },
                    label = { Text(if (lowLatency) "Düşük gecikme: AÇIK" else "Düşük gecikme: kapalı") },
                )
                Box {
                    OutlinedButton(onClick = { qualityMenu = true }) { Text("Kalite: ${selectedQuality ?: "Otomatik"}") }
                    DropdownMenu(expanded = qualityMenu, onDismissRequest = { qualityMenu = false }) {
                        DropdownMenuItem(text = { Text("Otomatik") }, onClick = {
                            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                .clearOverridesOfType(C.TRACK_TYPE_VIDEO).build()
                            selectedQuality = null; qualityMenu = false
                        })
                        qualities.forEach { q ->
                            DropdownMenuItem(text = { Text(q.label) }, onClick = {
                                val group = player.currentTracks.groups[q.groupIndex]
                                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                    .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                                    .addOverride(TrackSelectionOverride(group.mediaTrackGroup, listOf(q.trackIndex)))
                                    .build()
                                selectedQuality = q.label; qualityMenu = false
                            })
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { scale = 1f; offset = Offset.Zero }) { Text("Zoom sıfırla") }
                OutlinedButton(onClick = { toggleFullscreen() }) {
                    Text(if (fullscreen) "Tam ekrandan çık" else "Tam ekran")
                }
            }
        }
    }

    if (fullscreen) {
        var showCtl by remember { mutableStateOf(true) }
        Box(Modifier.fillMaxSize().background0()) {
            videoBox(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures(onTap = { showCtl = !showCtl }) })
            if (showCtl) {
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .heightIn(max = 220.dp)
                    .background(Color(0xCC000000))) { controls() }
            }
        }
    } else {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack) { Text("← Geri") }
                Text(name, style = MaterialTheme.typography.titleMedium, color = KickGreen)
            }
            videoBox(Modifier.fillMaxWidth().aspectRatio(16f / 9f))
            Column(Modifier.verticalScroll(rememberScrollState())) { controls() }
        }
    }
}

private fun Modifier.background0(): Modifier = this.then(Modifier.background(Color.Black))
