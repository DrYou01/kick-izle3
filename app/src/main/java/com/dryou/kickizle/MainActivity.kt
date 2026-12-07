package com.dryou.kickizle

import android.os.Bundle
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

val KickGreen = Color(0xFF53FC18)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        KickWeb.init(applicationContext)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = KickGreen, onPrimary = Color.Black,
                    background = Color(0xFF0B0E0F), surface = Color(0xFF0B0E0F),
                    surfaceVariant = Color(0xFF161B1D),
                )
            ) {
                Surface(Modifier.fillMaxSize()) { App() }
            }
        }
    }
}

sealed class Screen {
    object Home : Screen()
    object Login : Screen()
    data class Player(val slug: String, val name: String) : Screen()
}

class MainVM : ViewModel() {
    var loggedIn by mutableStateOf(KickWeb.isLoggedIn())
    var tab by mutableIntStateOf(if (KickWeb.isLoggedIn()) 0 else 1)
    var lang by mutableStateOf("tr")
    var followed by mutableStateOf<List<Stream>>(emptyList())
    var all by mutableStateOf<List<Stream>>(emptyList())
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    private var job: Job? = null

    fun refreshAuth() {
        loggedIn = KickWeb.isLoggedIn()
        if (loggedIn) tab = 0
        load()
    }

    fun load() {
        if (tab == 0) {
            if (!loggedIn) return
            fetch({ followed = it }) { KickApi.followed() }
        } else {
            val l = lang
            fetch({ all = it }) { KickApi.live(l) }
        }
    }

    private fun fetch(set: (List<Stream>) -> Unit, block: suspend () -> List<Stream>) {
        job?.cancel()
        job = viewModelScope.launch {
            loading = true
            error = null
            try {
                set(block())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: e.toString()
            }
            loading = false
        }
    }
}

@Composable
fun App(vm: MainVM = viewModel()) {
    var screen by remember { mutableStateOf<Screen>(Screen.Home) }
    when (val s = screen) {
        Screen.Home -> HomeScreen(
            vm,
            onOpen = { slug, name -> screen = Screen.Player(slug, name) },
            onLogin = { screen = Screen.Login },
        )
        Screen.Login -> LoginScreen(onDone = { vm.refreshAuth(); screen = Screen.Home })
        is Screen.Player -> PlayerScreen(s.slug, s.name, onBack = { screen = Screen.Home })
    }
}

@Composable
fun HomeScreen(vm: MainVM, onOpen: (String, String) -> Unit, onLogin: () -> Unit) {
    LaunchedEffect(vm.tab, vm.lang, vm.loggedIn) { vm.load() }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Kick İzle", style = MaterialTheme.typography.headlineSmall, color = KickGreen,
                fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = { vm.load() }) { Text("Yenile") }
            TextButton(onClick = {
                if (vm.loggedIn) {
                    KickWeb.logout(); vm.loggedIn = false; vm.followed = emptyList(); vm.tab = 1
                } else onLogin()
            }) { Text(if (vm.loggedIn) "Çıkış" else "Giriş yap") }
        }
        TabRow(selectedTabIndex = vm.tab) {
            Tab(selected = vm.tab == 0, onClick = { vm.tab = 0 }, text = { Text("Takip ettiklerim") })
            Tab(selected = vm.tab == 1, onClick = { vm.tab = 1 }, text = { Text("Tüm yayınlar") })
        }
        if (vm.tab == 1) {
            LazyRow(contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(KickApi.languages) { (code, name) ->
                    FilterChip(selected = vm.lang == code, onClick = { vm.lang = code }, label = { Text(name) })
                }
            }
        }
        if (vm.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (!vm.loading && vm.error == null && vm.tab == 1 && vm.all.isEmpty()) {
            Text("Liste boş. Tanı: ${KickApi.diag}", color = Color.Gray,
                style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(12.dp))
        }
        vm.error?.let {
            Text("Hata: $it", color = Color(0xFFFF6B6B), modifier = Modifier.padding(12.dp))
        }
        if (vm.tab == 0 && !vm.loggedIn) {
            Column(
                Modifier.fillMaxSize().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text("Takip ettiğin kanalları görmek için Kick hesabınla giriş yap.")
                Spacer(Modifier.height(12.dp))
                Button(onClick = onLogin) { Text("Giriş yap") }
            }
        } else {
            val list = if (vm.tab == 0) vm.followed else vm.all
            LazyColumn(
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(list, key = { it.slug }) { s ->
                    StreamCard(s) { if (s.live) onOpen(s.slug, s.streamer) }
                }
            }
        }
    }
}

@Composable
fun StreamCard(s: Stream, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(enabled = s.live, onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        if (s.thumb != null) {
            AsyncImage(
                model = s.thumb, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
            )
        }
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (s.avatar != null) {
                AsyncImage(
                    model = s.avatar, contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.size(40.dp).clip(RoundedCornerShape(50)),
                )
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(s.streamer, fontWeight = FontWeight.Bold)
                if (s.title.isNotBlank())
                    Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall)
                val extra = listOfNotNull(s.category, s.language.takeIf { it.isNotBlank() }?.uppercase())
                    .joinToString(" · ")
                if (extra.isNotBlank())
                    Text(extra, style = MaterialTheme.typography.labelSmall, color = Color.Gray)
            }
            if (s.live) {
                Text("● ${s.viewers}", color = KickGreen, fontWeight = FontWeight.Bold)
            } else {
                Text("Çevrimdışı", color = Color.Gray, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
fun LoginScreen(onDone: () -> Unit) {
    BackHandler(onBack = onDone)
    var tokenMode by remember { mutableStateOf(false) }
    var token by remember { mutableStateOf("") }
    var webRef by remember { mutableStateOf<WebView?>(null) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { tokenMode = !tokenMode }, contentPadding = PaddingValues(horizontal = 10.dp)) {
                Text(if (tokenMode) "Siteye dön" else "Token ile giriş")
            }
            if (!tokenMode) OutlinedButton(onClick = { webRef?.reload() },
                contentPadding = PaddingValues(horizontal = 10.dp)) { Text("Yenile") }
            Spacer(Modifier.weight(1f))
            Button(onClick = {
                if (tokenMode && token.isNotBlank()) KickWeb.setManualToken(token)
                android.webkit.CookieManager.getInstance().flush()
                onDone()
            }) { Text("Bitti") }
        }
        if (tokenMode) {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Bilgisayarda Brave ile kick.com'a giriş yap. F12 → Application → Cookies → https://kick.com " +
                    "→ session_token satırının Value değerini kopyala ve buraya yapıştır.",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(value = token, onValueChange = { token = it },
                    label = { Text("session_token") }, modifier = Modifier.fillMaxWidth(), minLines = 3)
                Text("Sonra yukarıdaki Bitti'ye bas.", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
            }
        } else {
            Text("Sağ üstteki 'Log In' / 'Giriş' düğmesine bas. Sayfa küçükse iki parmakla yakınlaştır. " +
                "Giriş ekranı açılmazsa 'Token ile giriş'i kullan.",
                style = MaterialTheme.typography.labelSmall, color = Color.Gray,
                modifier = Modifier.padding(horizontal = 8.dp))
            AndroidView(
                factory = { c ->
                    WebView(c).apply {
                        KickWeb.configure(this)
                        settings.javaScriptCanOpenWindowsAutomatically = true
                        settings.setSupportMultipleWindows(true)
                        settings.databaseEnabled = true
                        settings.mediaPlaybackRequiresUserGesture = true
                        webViewClient = WebViewClient()
                        webChromeClient = object : android.webkit.WebChromeClient() {
                            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean,
                                                        resultMsg: android.os.Message): Boolean {
                                // Açılır pencereleri (giriş/captcha) aynı ekranda aç
                                val popup = WebView(view.context)
                                KickWeb.configure(popup)
                                popup.webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(v: WebView,
                                        r: android.webkit.WebResourceRequest): Boolean {
                                        view.loadUrl(r.url.toString()); return true
                                    }
                                }
                                (resultMsg.obj as WebView.WebViewTransport).webView = popup
                                resultMsg.sendToTarget()
                                return true
                            }
                        }
                        loadUrl("https://kick.com/")
                        webRef = this
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
