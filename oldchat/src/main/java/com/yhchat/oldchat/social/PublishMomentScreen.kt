@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package com.yhchat.oldchat.social

import android.net.Uri
import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import androidx.activity.compose.BackHandler
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.yhchat.canary.messaging.ChatProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@HiltViewModel
class PublishViewModel @Inject constructor(private val provider: ChatProvider) : ViewModel() {
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var sent by mutableStateOf(false)
        private set
    var progress by mutableFloatStateOf(0f)
        private set

    fun reset() { sent = false; error = null }

    fun post(account: String, body: String, photos: List<Uri>, video: Uri?, visibility: Int) {
        if (busy || sent || (body.isBlank() && photos.isEmpty() && video == null)) return
        busy = true
        error = null
        progress = 0f
        viewModelScope.launch {
            try {
                require(video == null || photos.isEmpty()) { "图片和视频不能同时发布" }
                if (video == null) provider.post(account, body.trim(), photos, visibility)
                else provider.postVideo(account, body.trim(), video, visibility) { progress = it.coerceIn(0f, 1f) }
                sent = true
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "发布失败，请重试" }
            finally { busy = false }
        }
    }
}

@Composable
fun PublishMomentScreen(account: String, onBack: () -> Unit, onPublished: () -> Unit) {
    val state: PublishViewModel = viewModel(key = "publish:$account")
    var body by rememberSaveable(account) { mutableStateOf("") }
    var photos by rememberSaveable(account) { mutableStateOf(arrayListOf<Uri>()) }
    var video by rememberSaveable(account) { mutableStateOf<Uri?>(null) }
    var audience by rememberSaveable(account) { mutableIntStateOf(1) }
    var confirmBack by rememberSaveable(account) { mutableStateOf(false) }
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { picked ->
        if (state.busy || state.sent || picked.isEmpty()) return@rememberLauncherForActivityResult
        video = null
        val merged = (photos + picked).distinct()
        if (merged.size > 9) Toast.makeText(context, "最多添加 9 张图片，已保留前 9 张", Toast.LENGTH_SHORT).show()
        photos = ArrayList(merged.take(9))
    }
    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { picked ->
        if (picked != null && !state.busy && !state.sent) { photos = arrayListOf(); video = picked }
    }
    val dirty = body.isNotBlank() || photos.isNotEmpty() || video != null
    fun close() {
        if (state.busy || state.sent) return
        if (dirty) confirmBack = true else { state.reset(); onBack() }
    }
    BackHandler { close() }
    val canPublish = dirty && !state.busy && !state.sent
    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("发朋友圈", style = MaterialTheme.typography.headlineSmall) },
                    navigationIcon = {
                        IconButton(::close, enabled = !state.busy && !state.sent) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                        }
                    },
                    actions = {
                        Button(
                            onClick = { state.post(account, body, photos, video, audience) },
                            enabled = canPublish,
                            modifier = Modifier.padding(end = 8.dp)
                        ) {
                            if (state.busy) LoadingIndicator(Modifier.size(20.dp))
                            else Icon(Icons.AutoMirrored.Filled.Send, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (state.busy && video != null) "${(state.progress * 100).toInt()}%" else if (state.busy) "发布中" else "发布")
                        }
                    }
                )
            }
        },
        snackbarHost = {
            state.error?.let { message ->
                Snackbar(Modifier.padding(12.dp), dismissAction = {
                    IconButton(onClick = state::reset) { Icon(Icons.Default.Close, "关闭提示") }
                }) { Text(message, maxLines = 3) }
            }
        }
    ) { inset ->
        Column(Modifier.fillMaxSize().padding(inset).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(28.dp), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(18.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Person, null, Modifier.size(32.dp))
                    Column { Text("分享此刻", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold); Text("选择谁可以看到这条动态") }
                }
            }
            OutlinedTextField(body, { body = it }, Modifier.fillMaxWidth(), minLines = 6, maxLines = 14,
                label = { Text("写下你想分享的内容") }, placeholder = { Text("今天有什么新鲜事？") }, enabled = !state.busy)
            if (state.busy && video != null) LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth())
            if (photos.isNotEmpty()) {
                photos.chunked(3).forEach { row -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { uri -> Box(Modifier.weight(1f).aspectRatio(1f)) {
                        AsyncImage(uri, "已选择图片", Modifier.fillMaxSize().clip(MaterialTheme.shapes.large), contentScale = ContentScale.Crop)
                        IconButton({ photos = ArrayList(photos - uri) }, enabled = !state.busy, modifier = Modifier.align(Alignment.TopEnd).background(MaterialTheme.colorScheme.scrim.copy(alpha = .55f), RoundedCornerShape(50))) { Icon(Icons.Default.Close, "移除", tint = androidx.compose.ui.graphics.Color.White) }
                    } }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                } }
            }
            video?.let {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(24.dp)) {
                    Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Icon(Icons.Default.VideoLibrary, null, Modifier.size(40.dp))
                        Column(Modifier.weight(1f)) {
                            Text("已选择 1 个视频", style = MaterialTheme.typography.titleMedium)
                            Text("最多 25 MB · 发布时生成封面", style = MaterialTheme.typography.bodySmall)
                        }
                        IconButton(onClick = { video = null }, enabled = !state.busy) { Icon(Icons.Default.Close, "移除视频") }
                    }
                }
            }
            OutlinedButton(onClick = { picker.launch("image/*") }, enabled = video == null && photos.size < 9 && !state.busy, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                Icon(Icons.Default.AddPhotoAlternate, null); Spacer(Modifier.width(8.dp)); Text("添加图片 ${photos.size}/9")
            }
            OutlinedButton(onClick = { videoPicker.launch("video/*") }, enabled = photos.isEmpty() && !state.busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                Icon(Icons.Default.VideoLibrary, null); Spacer(Modifier.width(8.dp)); Text(if (video == null) "添加视频" else "更换视频")
            }
            Text("可添加最多 9 张图片，或 1 个不超过 25 MB 的视频。", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("谁可以看", style = MaterialTheme.typography.titleMedium)
            Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                audiences.forEachIndexed { index, label ->
                    val selected = audience == index
                    val colors = MaterialTheme.colorScheme
                    Surface(
                        shape = RoundedCornerShape(
                            topStart = if (index == 0) 24.dp else 6.dp,
                            topEnd = if (index == 0) 24.dp else 6.dp,
                            bottomStart = if (index == audiences.lastIndex) 24.dp else 6.dp,
                            bottomEnd = if (index == audiences.lastIndex) 24.dp else 6.dp
                        ),
                        color = if (selected) colors.secondaryContainer else colors.surfaceContainer
                    ) {
                        Row(
                            Modifier.fillMaxWidth().selectable(selected, enabled = !state.busy,
                                role = Role.RadioButton, onClick = { audience = index }).padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected, onClick = null, enabled = !state.busy)
                            Spacer(Modifier.width(12.dp))
                            Text(label, style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
            }
        }
    }
    if (confirmBack) AlertDialog(onDismissRequest = { confirmBack = false }, title = { Text("放弃这条动态？") },
        text = { Text("返回后已经输入的文字和选择的图片、视频会被清除。") },
        confirmButton = { TextButton({ confirmBack = false; state.reset(); onBack() }) { Text("放弃") } },
        dismissButton = { TextButton({ confirmBack = false }) { Text("继续编辑") } })
    LaunchedEffect(state.sent) {
        if (state.sent) {
            Toast.makeText(context, "朋友圈已发布", Toast.LENGTH_SHORT).show()
            state.reset()
            onPublished()
        }
    }
}
