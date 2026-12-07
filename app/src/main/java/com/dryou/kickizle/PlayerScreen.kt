package com.dryou.kickizle

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.view.LayoutInflater
import android.view.WindowManager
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.max

data class QualityOpt(val label: String, val height: Int, val groupIndex: Int, val trackIndex: Int)

/** Gecikme modları: hedef, alt sınır, üst sınır (ms) ve hız ayarı aralığı. */
enum class LatencyMode(val label: String, val target: Long, val min: Long, val maxOff: Long, val minSpeed: Float, val maxSpeed: Float) {
    LOW("Düşük ~5sn", 5_000, 4_000, 9_000, 0.97f, 1.04f),
    NORMAL("Normal ~8sn", 8_000, 6_000, 14_000, 0.97f, 1.03f),
    STABLE("Kararlı ~13sn", 13_000, 10_000, 25_000, 0.98f, 1.02f),
}

private fun fmtSec(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val m = s / 60
    return if (m > 0) "${m}dk ${s % 60}sn" else "${s}sn"
}

private val Overlay = Color(0x99000000)

@Composable
fun PlayerScreen(slug: String, name: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val activity = context as? Activity
    val view = LocalView.current
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    var url by remember { mutableStateOf<String?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    var fullscreenBtn by remember { mutableStateOf(false) }
    val full = landscape || fullscreenBtn
    var mode by remember { mutableStateOf(LatencyMode.NORMAL) }

    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    var showCtl by remember { mutableStateOf(true) }
    var lastTouch by remember { mutableLongStateOf(System.currentTimeMillis()) }

    var liveOffsetMs by remember { mutableLongStateOf(-1L) }
    var posMs by remember { mutableLongStateOf(0L) }
    var durMs by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(true) }
    var speed by remember { mutableFloatStateOf(1f) }
    var stalls by remember { mutableIntStateOf(0) }
    var qualities by remember { mutableStateOf<List<QualityOpt>>(emptyList()) }
    var selectedQuality by remember { mutableStateOf<String?>(null) }
    var qualityMenu by remember { mutableStateOf(false) }
    var modeMenu by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }

    var chatroomId by remember { mutableStateOf<Long?>(null) }
    val messages = remember { mutableStateListOf<ChatMsg>() }
    var chatStatus by remember { mutableStateOf("") }
    var chatOpen by remember { mutableStateOf(false) }
    var portraitTab by remember { mutableIntStateOf(0) }

    val player = remember {
        ExoPlayer.Builder(context)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(15_000, 50_000, 1_500, 3_000)
                    .setBackBuffer(10 * 60_000, true)
                    .build()
            )
            .build()
    }

    fun poke() { showCtl = true; lastTouch = System.currentTimeMillis() }

    // Sistem çubuklarını tam ekran / yatay modda gizle.
    // Dönüşten sonra Android çubukları geri getirebildiği için birkaç kez tekrar uygulanır.
    fun applyBars(hide: Boolean) {
        val w = activity?.window ?: return
        val c = WindowCompat.getInsetsController(w, w.decorView)
        if (hide) {
            WindowCompat.setDecorFitsSystemWindows(w, false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                w.attributes = w.attributes.apply {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            @Suppress("DEPRECATION")
            w.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            @Suppress("DEPRECATION")
            w.decorView.systemUiVisibility = (android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                or android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            @Suppress("DEPRECATION")
            w.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            @Suppress("DEPRECATION")
            w.decorView.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_VISIBLE
            WindowCompat.setDecorFitsSystemWindows(w, true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                w.attributes = w.attributes.apply {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                }
            }
            c.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    LaunchedEffect(full, landscape) {
        applyBars(full)
        if (full) {
            // Dönüş animasyonu bitince tekrar uygula
            for (d in listOf(150L, 400L, 900L)) { delay(d); applyBars(true) }
        }
    }

    // Kullanıcı kenardan kaydırıp çubukları açarsa, kontroller gizlenince tekrar sakla
    LaunchedEffect(showCtl) {
        if (full && !showCtl) applyBars(true)
    }

    fun enterFullscreen() {
        fullscreenBtn = true
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    fun exitFullscreen() {
        fullscreenBtn = false
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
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
                                list += QualityOpt("${f.height}p$fps", f.height, gi, ti)
                            }
                        }
                    }
                }
                qualities = list.distinctBy { it.label }.sortedByDescending { it.height }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_BUFFERING && player.currentPosition > 0) stalls++
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            applyBars(false)
        }
    }

    LaunchedEffect(slug) {
        try {
            val info = KickApi.channelInfo(slug)
            chatroomId = info.chatroomId
            url = info.playbackUrl
                ?: throw Exception("Yayın adresi bulunamadı (kanal çevrimdışı olabilir).")
        } catch (e: Exception) {
            err = e.message ?: e.toString()
        }
    }

    DisposableEffect(chatroomId) {
        val id = chatroomId
        if (id == null) {
            onDispose { }
        } else {
            val chat = KickChat(
                onMessage = { m ->
                    messages.add(m)
                    while (messages.size > 300) messages.removeAt(0)
                },
                onStatus = { chatStatus = it },
            )
            chat.connect(id)
            onDispose { chat.close() }
        }
    }

    val sendMsg: suspend (String) -> String? = { t ->
        val id = chatroomId
        if (id == null) "Sohbet odası bulunamadı" else KickApi.sendChat(id, t)
    }

    LaunchedEffect(url, mode) {
        val u = url ?: return@LaunchedEffect
        val live = MediaItem.LiveConfiguration.Builder()
            .setTargetOffsetMs(mode.target)
            .setMinOffsetMs(mode.min)
            .setMaxOffsetMs(mode.maxOff)
            .setMinPlaybackSpeed(mode.minSpeed)
            .setMaxPlaybackSpeed(mode.maxSpeed)
            .build()
        player.setMediaItem(MediaItem.Builder().setUri(u).setLiveConfiguration(live).build())
        player.prepare()
        player.playWhenReady = true
        stalls = 0
        selectedQuality = null
    }

    LaunchedEffect(Unit) {
        while (true) {
            val lo = player.currentLiveOffset
            liveOffsetMs = if (lo == C.TIME_UNSET) -1L else lo
            posMs = player.currentPosition
            durMs = player.duration.let { if (it == C.TIME_UNSET) 0L else it }
            speed = player.playbackParameters.speed
            // Kontroller 4 sn dokunulmazsa gizlenir (menü açıkken / sürüklerken değil)
            if (showCtl && playing && !qualityMenu && !modeMenu && !dragging &&
                System.currentTimeMillis() - lastTouch > 4_000) showCtl = false
            delay(400)
        }
    }

    BackHandler { if (full) exitFullscreen() else onBack() }

    fun clampOffset(o: Offset, s: Float): Offset {
        val maxX = boxSize.width * (s - 1f) / 2f
        val maxY = boxSize.height * (s - 1f) / 2f
        return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
    }

    val latText = if (liveOffsetMs >= 0) "${"%.1f".format(liveOffsetMs / 1000f)} sn" else "-"

    @Composable
    fun QualityButton() {
        Box {
            TextButton(onClick = { poke(); qualityMenu = true }) {
                Text(selectedQuality ?: "Otomatik", color = Color.White)
            }
            DropdownMenu(expanded = qualityMenu, onDismissRequest = { qualityMenu = false; poke() }) {
                DropdownMenuItem(text = { Text("Otomatik") }, onClick = {
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_VIDEO).build()
                    selectedQuality = null; qualityMenu = false; poke()
                })
                qualities.forEach { q ->
                    DropdownMenuItem(text = { Text(q.label) }, onClick = {
                        val group = player.currentTracks.groups.getOrNull(q.groupIndex)
                        if (group != null) {
                            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                                .addOverride(TrackSelectionOverride(group.mediaTrackGroup, listOf(q.trackIndex)))
                                .build()
                            selectedQuality = q.label
                        }
                        qualityMenu = false; poke()
                    })
                }
            }
        }
    }

    @Composable
    fun ModeButton() {
        Box {
            TextButton(onClick = { poke(); modeMenu = true }) { Text(mode.label, color = Color.White) }
            DropdownMenu(expanded = modeMenu, onDismissRequest = { modeMenu = false; poke() }) {
                LatencyMode.entries.forEach { m ->
                    DropdownMenuItem(text = { Text(m.label) }, onClick = { mode = m; modeMenu = false; poke() })
                }
            }
        }
    }

    // ---------------- Video + üstüne binen kontroller ----------------
    @Composable
    fun VideoArea(mod: Modifier) {
        Box(mod.background(Color.Black).clipToBounds().onSizeChanged { boxSize = it }) {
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
            // Dokunma katmanı: tek dokunuş = kontrolleri aç/kapat, çift dokunuş = zoom sıfırla, iki parmak = zoom
            Box(
                Modifier.fillMaxSize()
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val ns = (scale * zoom).coerceIn(1f, 6f)
                            scale = ns
                            offset = if (ns <= 1f) Offset.Zero else clampOffset(offset + pan, ns)
                        }
                    }
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = {
                                if (showCtl) showCtl = false else poke()
                            },
                            onDoubleTap = { scale = 1f; offset = Offset.Zero; poke() },
                        )
                    }
            )

            err?.let {
                Text("Hata: $it", color = Color(0xFFFF6B6B),
                    modifier = Modifier.align(Alignment.Center).padding(16.dp))
            }

            if (showCtl) {
                // Üst şerit
                Row(
                    Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Overlay)
                        .then(if (full) Modifier.padding(horizontal = 24.dp) else Modifier)
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = { if (full) exitFullscreen() else onBack() }) {
                        Text("←", color = Color.White, style = MaterialTheme.typography.titleLarge)
                    }
                    Text(name, color = KickGreen, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Text("Gecikme $latText", color = Color.White, style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.width(8.dp))
                }

                // Orta: geri / oynat / ileri
                Row(
                    Modifier.align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilledTonalButton(onClick = { player.seekTo(max(0, player.currentPosition - 10_000)); poke() }) {
                        Text("-10")
                    }
                    Button(onClick = { if (player.isPlaying) player.pause() else player.play(); poke() }) {
                        Text(if (playing) "❚❚" else "▶", style = MaterialTheme.typography.titleLarge)
                    }
                    FilledTonalButton(onClick = { player.seekTo(player.currentPosition + 10_000); poke() }) {
                        Text("+10")
                    }
                }

                // Alt şerit
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Overlay)
                        .then(if (full) Modifier.padding(horizontal = 24.dp) else Modifier)
                        .padding(horizontal = 8.dp),
                ) {
                    if (durMs > 0) {
                        val shown = if (dragging) dragValue else posMs.toFloat().coerceIn(0f, durMs.toFloat())
                        Slider(
                            value = shown,
                            onValueChange = { dragging = true; dragValue = it; poke() },
                            onValueChangeFinished = { player.seekTo(dragValue.toLong()); dragging = false; poke() },
                            valueRange = 0f..max(durMs.toFloat(), 1f),
                            modifier = Modifier.height(28.dp),
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val behind = if (liveOffsetMs > mode.maxOff + 3_000) "  (canlının ${fmtSec(liveOffsetMs)} gerisinde)" else ""
                        TextButton(onClick = { player.seekToDefaultPosition(); player.play(); poke() }) {
                            Text("● CANLI", color = if (behind.isEmpty()) Color.Red else Color.Gray,
                                fontWeight = FontWeight.Bold)
                        }
                        Text(behind, color = Color.LightGray, style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.weight(1f))
                        if (full) {
                            TextButton(onClick = { chatOpen = !chatOpen; poke() }) {
                                Text(if (chatOpen) "Sohbeti gizle" else "Sohbet", color = Color.White)
                            }
                            ModeButton()
                        }
                        QualityButton()
                        TextButton(onClick = { if (full) exitFullscreen() else enterFullscreen(); poke() }) {
                            Text(if (full) "Küçült" else "Tam ekran", color = Color.White)
                        }
                    }
                }
            }
        }
    }

    if (full) {
        Row(Modifier.fillMaxSize().background(Color.Black)) {
            VideoArea(Modifier.weight(1f).fillMaxHeight())
            if (chatOpen) {
                ChatPanel(Modifier.width(320.dp).fillMaxHeight(), messages, chatStatus, sendMsg)
            }
        }
    } else {
        Column(Modifier.fillMaxSize()) {
            VideoArea(Modifier.fillMaxWidth().aspectRatio(16f / 9f))
            TabRow(selectedTabIndex = portraitTab) {
                Tab(selected = portraitTab == 0, onClick = { portraitTab = 0 }, text = { Text("Sohbet") })
                Tab(selected = portraitTab == 1, onClick = { portraitTab = 1 }, text = { Text("Ayarlar") })
            }
            if (portraitTab == 0) {
                ChatPanel(Modifier.weight(1f).fillMaxWidth(), messages, chatStatus, sendMsg)
            } else {
                Column(
                    Modifier.verticalScroll(rememberScrollState()).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "Gecikme: $latText   ·   Hız: ${"%.2f".format(speed)}x   ·   Takılma: $stalls",
                        color = KickGreen, style = MaterialTheme.typography.labelLarge,
                    )
                    if (durMs > 0) Text("Geri sarılabilir pencere: ${fmtSec(durMs)}",
                        color = Color.Gray, style = MaterialTheme.typography.labelSmall)

                    Text("Gecikme modu", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        LatencyMode.entries.forEach { m ->
                            FilterChip(selected = mode == m, onClick = { mode = m }, label = { Text(m.label) })
                        }
                    }
                    Text("Takılma artıyorsa bir üst moda geç. Düşük mod internetine ve yayına göre takılabilir.",
                        color = Color.Gray, style = MaterialTheme.typography.labelSmall)

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { player.seekTo(max(0, player.currentPosition - 30_000)) }) { Text("-30 sn") }
                        OutlinedButton(onClick = { scale = 1f; offset = Offset.Zero }) {
                            Text("Zoom sıfırla (${"%.1f".format(scale)}x)")
                        }
                    }
                }
            }
        }
    }
}
