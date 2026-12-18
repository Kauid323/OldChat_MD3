@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.yhchat.oldchat

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CardGiftcard
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.yhchat.oldchat.api.*
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@AndroidEntryPoint
class RedPacketActivity : AccountActivity() {
    @Composable override fun Content(owner: String) {
        val packet = remember { intent.getStringExtra("packet_id").orEmpty().trim() }
        val access = remember(owner) { provider.access(owner) }
        val scope = rememberCoroutineScope()
        var detail by remember(packet) { mutableStateOf<RedPacketDetail?>(null) }
        var busy by remember(packet) { mutableStateOf(false) }
        var problem by remember(packet) { mutableStateOf("") }
        var receipt by remember(packet) { mutableStateOf("") }
        var claimNeedsRefresh by remember(packet) { mutableStateOf(false) }
        val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
        suspend fun refresh() {
            detail = access.redPacketDetail(packet)
            claimNeedsRefresh = false
        }
        fun load() {
            if (busy) return
            busy = true; problem = ""; claimNeedsRefresh = true
            scope.launch {
                try { refresh() }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { problem = e.message ?: "加载红包失败" }
                finally { busy = false }
            }
        }
        fun claim() {
            if (busy || claimNeedsRefresh || detail?.canClaim != true) return
            busy = true; problem = ""; receipt = ""; claimNeedsRefresh = true
            scope.launch {
                try {
                    val amount = access.claimRedPacket(packet)
                    receipt = if (amount != null && amount > 0) "已领取 $amount 旧币" else "领取请求已返回，请以下方最新详情为准"
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { problem = e.message ?: "领取结果未确认，请刷新详情核对" }
                finally {
                    try { refresh() }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { problem = listOf(problem, "详情未刷新，请刷新后核对领取状态").filter { it.isNotBlank() }.joinToString("\n") }
                    finally { busy = false }
                }
            }
        }
        LaunchedEffect(packet) { load() }
        Scaffold(topBar = { TopAppBar(title = { Text("红包详情") }, navigationIcon = {
            IconButton(onClick = { finish() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
        }, actions = { TextButton(onClick = { load() }, enabled = !busy) { Text("刷新") } }) }) { padding ->
            LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                if (problem.isNotBlank()) item {
                    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.large) {
                        Text(problem, Modifier.fillMaxWidth().padding(16.dp), color = MaterialTheme.colorScheme.onErrorContainer)
                    }
                }
                if (receipt.isNotBlank()) item { Text(receipt, color = MaterialTheme.colorScheme.primary) }
                val value = detail
                if (value != null) {
                    item {
                        Surface(color = Color(0xFF9C222B), contentColor = Color.White,
                            shape = RoundedCornerShape(32.dp), shadowElevation = 8.dp) {
                            Box(Modifier.fillMaxWidth()) {
                                // Local artwork: redpacket.detail contains no cover URL. Keep the
                                // illustration available offline, with no unrelated image service.
                                val artwork = remember { redPacketArtwork() }
                                Image(artwork, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                                Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(
                                    Color.Black.copy(alpha = .44f), Color.Black.copy(alpha = .26f), Color.Black.copy(alpha = .64f)))))
                                Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(Icons.Default.CardGiftcard, null, Modifier.size(44.dp), tint = Color(0xFFFFD99B))
                                    Text("${value.creatorName.ifBlank { value.creatorUid }.ifBlank { "好友" }} 发出的红包",
                                        style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
                                    Text(value.title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                                    Text(value.statusLabel, style = MaterialTheme.typography.titleMedium, color = Color(0xFFFFD99B))
                                    value.myClaimAmount?.takeIf { it > 0 }?.let {
                                        Text("$it 旧币", style = MaterialTheme.typography.displaySmall, color = Color(0xFFFFD99B))
                                    }
                                    if (value.totalCount != null && value.remainingCount != null) Text("剩余 ${value.remainingCount} / ${value.totalCount} 个")
                                    value.totalAmount?.let { Text("共 $it 旧币", style = MaterialTheme.typography.bodyMedium) }
                                    if (value.canClaim) Button(onClick = { claim() }, enabled = !busy && !claimNeedsRefresh,
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFFD99B), contentColor = Color(0xFF58212A),
                                            disabledContainerColor = Color(0xFFFFD99B).copy(alpha = .3f), disabledContentColor = Color.White.copy(alpha = .7f)),
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("领取红包") }
                                }
                            }
                        }
                    }
                    item { Text("领取记录 · ${value.claims.size}", style = MaterialTheme.typography.titleMedium) }
                    if (value.claims.isEmpty()) item { Text("暂无领取记录", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    itemsIndexed(value.claims) { _, row ->
                        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(row.name.ifBlank { "用户" }, style = MaterialTheme.typography.titleSmall)
                                    if (row.createdMs > 0) Text(dateFormat.format(Date(row.createdMs)), style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text("${row.amount} 旧币", style = MaterialTheme.typography.titleMedium)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Decorative envelope folds and gold ribbons, bundled as a vector image. */
private fun redPacketArtwork(): ImageVector = ImageVector.Builder(
    name = "RedPacketCover", defaultWidth = 480.dp, defaultHeight = 560.dp,
    viewportWidth = 480f, viewportHeight = 560f
).apply {
    path(fill = SolidColor(Color(0xFFAF3039))) {
        moveTo(0f, 0f); lineTo(480f, 0f); lineTo(480f, 560f); lineTo(0f, 560f); close()
    }
    path(fill = SolidColor(Color(0xFFD74C43))) {
        moveTo(0f, 0f); lineTo(480f, 0f); lineTo(480f, 106f)
        curveTo(326f, 210f, 154f, 210f, 0f, 106f); close()
    }
    path(fill = SolidColor(Color(0xFF8B1D30))) {
        moveTo(0f, 328f); lineTo(238f, 496f); lineTo(480f, 328f)
        lineTo(480f, 560f); lineTo(0f, 560f); close()
    }
    path(fill = SolidColor(Color(0xFFFFD99B)), fillAlpha = .3f) {
        moveTo(0f, 97f); curveTo(154f, 201f, 326f, 201f, 480f, 97f)
        lineTo(480f, 102f); curveTo(326f, 206f, 154f, 206f, 0f, 102f); close()
        moveTo(0f, 322f); lineTo(238f, 490f); lineTo(480f, 322f)
        lineTo(480f, 326f); lineTo(238f, 494f); lineTo(0f, 326f); close()
    }
    path(fill = SolidColor(Color(0xFFFFD99B)), fillAlpha = .16f) {
        moveTo(408f, 24f); lineTo(420f, 48f); lineTo(444f, 60f); lineTo(420f, 72f)
        lineTo(408f, 96f); lineTo(396f, 72f); lineTo(372f, 60f); lineTo(396f, 48f); close()
        moveTo(62f, 410f); lineTo(70f, 426f); lineTo(86f, 434f); lineTo(70f, 442f)
        lineTo(62f, 458f); lineTo(54f, 442f); lineTo(38f, 434f); lineTo(54f, 426f); close()
    }
}.build()
