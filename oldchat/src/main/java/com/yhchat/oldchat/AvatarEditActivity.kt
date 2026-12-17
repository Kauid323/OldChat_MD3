@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.yhchat.oldchat

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RotateLeft
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

@AndroidEntryPoint
class AvatarEditActivity : AccountActivity() {
    @Composable override fun Content(owner: String) {
        val source = remember { intent.data }
        var bitmap by remember { mutableStateOf<Bitmap?>(null) }
        var loading by remember { mutableStateOf(true) }
        var saving by remember { mutableStateOf(false) }
        var problem by remember { mutableStateOf("") }
        var retry by remember { mutableIntStateOf(0) }
        var frame by rememberSaveable { mutableStateOf(true) }
        var zoom by remember { mutableFloatStateOf(1f) }
        var rotation by remember { mutableFloatStateOf(0f) }
        var editor by remember { mutableStateOf<AvatarCropView?>(null) }
        val scope = rememberCoroutineScope()
        LaunchedEffect(source, retry) {
            loading = true; problem = ""
            try {
                require(source != null) { "没有选中的图片" }
                bitmap = withContext(Dispatchers.IO) { loadAvatarBitmap(source) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { problem = e.message ?: "图片无法读取，请重新选择" }
            finally { loading = false }
        }
        fun uploadOriginal() {
            if (saving || source == null) return
            saving = true
            setResult(RESULT_OK, Intent().setData(source).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            finish()
        }
        fun save() {
            if (saving || loading) return
            val snapshot = try { editor?.snapshot() ?: error("图片尚未准备好") }
            catch (e: Exception) { problem = e.message ?: "裁切区域不可用"; return }
            saving = true; problem = ""
            scope.launch {
                try {
                    val result = withContext(Dispatchers.IO) { saveAvatarCrop(snapshot) }
                    setResult(RESULT_OK, Intent().setData(result).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    finish()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { problem = e.message ?: "保存失败，请重试" }
                finally { saving = false }
            }
        }
        Scaffold(topBar = {
            TopAppBar(title = { Text("编辑头像") }, navigationIcon = {
                IconButton(onClick = { if (!saving) finish() }, enabled = !saving) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "取消") }
            }, actions = {
                TextButton(onClick = { uploadOriginal() }, enabled = source != null && !saving) { Text("直接上传") }
                TextButton(onClick = { save() }, enabled = bitmap != null && !loading && !saving) { Text("使用头像") }
            })
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).navigationBarsPadding()) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    val image = bitmap
                    if (image != null) AndroidView(factory = { context ->
                        AvatarCropView(context).apply {
                            onTransform = { value, angle -> zoom = value; rotation = angle }
                            setImage(image)
                            editor = this
                        }
                    }, update = { view -> view.setImage(image); view.adjustFrame = frame; view.isEnabled = !saving }, modifier = Modifier.fillMaxSize())
                    if (loading || saving) CircularProgressIndicator()
                }
                if (problem.isNotBlank()) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(problem, Modifier.weight(1f), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    if (bitmap == null && !loading) TextButton(onClick = { retry++ }) { Text("重试") }
                }
                Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = frame, onClick = { frame = true }, label = { Text("自由裁切框") }, enabled = !saving)
                        FilterChip(selected = !frame, onClick = { frame = false }, label = { Text("移动图片") }, enabled = !saving)
                        IconButton(onClick = { editor?.reset() }, enabled = !saving) { Icon(Icons.Default.Refresh, "重置裁切、旋转和缩放") }
                    }
                    Text(if (frame) "拖动四角或边缘自由裁切，拖动框内移动裁切区域" else "拖动图片调整位置，双指捏合缩放",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("缩放 ${"%.2f".format(zoom)}×", Modifier.width(100.dp), style = MaterialTheme.typography.labelMedium)
                        Slider(value = zoom, onValueChange = { editor?.setZoom(it) }, valueRange = AvatarCropView.MIN_ZOOM..AvatarCropView.MAX_ZOOM,
                            enabled = bitmap != null && !saving, modifier = Modifier.weight(1f))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("旋转 ${rotation.roundToInt()}°", Modifier.width(100.dp), style = MaterialTheme.typography.labelMedium)
                        Slider(value = rotation, onValueChange = { editor?.setImageRotation(it) }, valueRange = -180f..180f,
                            enabled = bitmap != null && !saving, modifier = Modifier.weight(1f))
                        IconButton(onClick = { editor?.setImageRotation(wrapDegrees(rotation - 90f)) }, enabled = bitmap != null && !saving) {
                            Icon(Icons.Default.RotateLeft, "向左旋转90度")
                        }
                        IconButton(onClick = { editor?.setImageRotation(wrapDegrees(rotation + 90f)) }, enabled = bitmap != null && !saving) {
                            Icon(Icons.Default.RotateRight, "向右旋转90度")
                        }
                    }
                    Text("裁切比例不限；透明或棋盘区域会保留为透明背景。", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }

    private fun loadAvatarBitmap(source: Uri): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(source)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "所选文件不是可编辑的图片" }
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > 2560 ||
            (bounds.outWidth.toLong() / sample) * (bounds.outHeight.toLong() / sample) > 4_000_000L) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val decoded = contentResolver.openInputStream(source)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: error("图片解码失败，请换一张图片")
        val orientation = try {
            contentResolver.openInputStream(source)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
                ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Exception) { ExifInterface.ORIENTATION_NORMAL }
        val transform = Matrix().apply {
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(-90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
            }
        }
        if (transform.isIdentity) return decoded
        return Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, transform, true).also { if (it !== decoded) decoded.recycle() }
    }

    private fun saveAvatarCrop(snapshot: AvatarCropSnapshot): Uri {
        val folder = File(cacheDir, "avatar-edits").apply { check(isDirectory || mkdirs()) { "无法创建头像缓存" } }
        // Only this dedicated cache is managed; unfinished edits do not touch the original photo.
        val cutoff = System.currentTimeMillis() - 24 * 60 * 60_000L
        folder.listFiles()?.filter { it.isFile && it.name.startsWith("avatar-") && it.lastModified() < cutoff }?.forEach { it.delete() }
        val output = File(folder, "avatar-${UUID.randomUUID()}.png")
        val rendered = snapshot.render()
        var encoded = rendered
        try {
            while (true) {
                output.outputStream().use { check(encoded.compress(Bitmap.CompressFormat.PNG, 100, it)) { "头像保存失败" } }
                if (output.length() <= 5L * 1024 * 1024) break
                val reduced = Bitmap.createScaledBitmap(encoded, (encoded.width * .8f).roundToInt().coerceAtLeast(1),
                    (encoded.height * .8f).roundToInt().coerceAtLeast(1), true)
                check(reduced !== encoded) { "无法缩小头像" }
                if (encoded !== rendered) encoded.recycle()
                encoded = reduced
            }
            require(output.length() in 1..(5L * 1024 * 1024)) { "编辑后的头像仍超过5MB，请缩小裁切范围" }
            return FileProvider.getUriForFile(this, "$packageName.fileprovider", output)
        } catch (e: Exception) { output.delete(); throw e }
        finally { if (encoded !== rendered) encoded.recycle(); rendered.recycle() }
    }
}

private fun wrapDegrees(value: Float): Float = ((value + 180f) % 360f + 360f) % 360f - 180f
