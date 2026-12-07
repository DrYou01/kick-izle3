package com.dryou.kickizle

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.launch

private val emoteRe = Regex("\\[emote:(\\d+):([^\\]]+)\\]")

private fun userColor(hex: String?): Color {
    val c = try { Color(android.graphics.Color.parseColor(hex)) } catch (e: Exception) { Color(0xFFB0B0B0) }
    return if (c.luminance() < 0.4f) lerp(c, Color.White, 0.45f) else c
}

@Composable
private fun MessageLine(m: ChatMsg) {
    val (text, inline) = remember(m.id) {
        val map = mutableMapOf<String, InlineTextContent>()
        val t = buildAnnotatedString {
            for (b in m.badges) {
                when (b) {
                    "broadcaster" -> withStyle(SpanStyle(color = Color.White, background = Color(0xFFD32F2F), fontSize = 10.sp, fontWeight = FontWeight.Bold)) { append(" YAYINCI ") }
                    "moderator" -> withStyle(SpanStyle(color = Color.Black, background = KickGreen, fontSize = 10.sp, fontWeight = FontWeight.Bold)) { append(" MOD ") }
                    "vip" -> withStyle(SpanStyle(color = Color.White, background = Color(0xFFD81B60), fontSize = 10.sp, fontWeight = FontWeight.Bold)) { append(" VIP ") }
                    "verified" -> withStyle(SpanStyle(color = Color(0xFF42A5F5), fontSize = 11.sp, fontWeight = FontWeight.Bold)) { append("✓") }
                    "subscriber", "founder", "og", "sub_gifter" -> withStyle(SpanStyle(color = Color(0xFFFFC107), fontSize = 11.sp)) { append("★") }
                }
                if (b in setOf("broadcaster", "moderator", "vip", "verified", "subscriber", "founder", "og", "sub_gifter")) append(" ")
            }
            withStyle(SpanStyle(color = userColor(m.color), fontWeight = FontWeight.Bold)) { append(m.user) }
            append(": ")
            var last = 0
            for (mr in emoteRe.findAll(m.content)) {
                append(m.content.substring(last, mr.range.first))
                val id = mr.groupValues[1]
                val key = "e${id}_${mr.range.first}"
                map[key] = InlineTextContent(
                    Placeholder(22.sp, 22.sp, PlaceholderVerticalAlign.TextCenter)
                ) {
                    AsyncImage(
                        model = "https://files.kick.com/emotes/$id/fullsize",
                        contentDescription = mr.groupValues[2],
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                appendInlineContent(key, mr.groupValues[2])
                last = mr.range.last + 1
            }
            append(m.content.substring(last))
        }
        t to map
    }
    Text(text, inlineContent = inline, color = Color.White, fontSize = 13.sp, lineHeight = 18.sp,
        modifier = Modifier.padding(vertical = 2.dp))
}

/**
 * Uygulamaya özel sohbet paneli: mesaj listesi, otomatik kaydırma ve yazma kutusu.
 * [onSend] başarılıysa null, değilse hata metni döndürür.
 */
@Composable
fun ChatPanel(
    modifier: Modifier,
    messages: List<ChatMsg>,
    status: String,
    onSend: suspend (String) -> String?,
) {
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var stick by remember { mutableStateOf(true) }
    var input by remember { mutableStateOf("") }
    var sendError by remember { mutableStateOf<String?>(null) }
    var sending by remember { mutableStateOf(false) }

    LaunchedEffect(listState.isScrollInProgress) {
        if (!listState.isScrollInProgress) stick = !listState.canScrollForward
    }
    LaunchedEffect(messages.size) {
        if (stick && messages.isNotEmpty()) listState.scrollToItem(messages.size - 1)
    }

    Column(modifier.background(Color(0xFF0F1415)).imePadding()) {
        if (status.isNotBlank()) {
            Text(status, color = Color.Gray, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                items(messages, key = { it.id }) { MessageLine(it) }
            }
            if (!stick && messages.isNotEmpty()) {
                FilledTonalButton(
                    onClick = { stick = true; scope.launch { listState.scrollToItem(messages.size - 1) } },
                    modifier = Modifier.align(Alignment.BottomCenter).padding(6.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                ) { Text("↓ Yeni mesajlar", fontSize = 12.sp) }
            }
        }
        sendError?.let {
            Text(it, color = Color(0xFFFF6B6B), fontSize = 11.sp, modifier = Modifier.padding(horizontal = 10.dp))
        }
        Row(Modifier.fillMaxWidth().padding(6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(
                value = input, onValueChange = { input = it.take(500) },
                modifier = Modifier.weight(1f),
                placeholder = { Text(if (KickWeb.isLoggedIn()) "Sohbete yaz…" else "Yazmak için giriş yap", fontSize = 13.sp) },
                singleLine = true,
                enabled = KickWeb.isLoggedIn(),
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp),
            )
            Button(
                enabled = KickWeb.isLoggedIn() && input.isNotBlank() && !sending,
                onClick = {
                    val t = input.trim()
                    sending = true; sendError = null
                    scope.launch {
                        val err = try { onSend(t) } catch (e: Exception) { e.message ?: "Hata" }
                        sending = false
                        if (err == null) input = "" else sendError = err
                    }
                },
                contentPadding = PaddingValues(horizontal = 12.dp),
            ) { Text("Gönder") }
        }
    }
}
