package com.yhchat.oldchat.api

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Precision
import coil.size.Scale
import com.yhchat.canary.thirdparty.materialcolor.hct.Hct
import com.yhchat.canary.thirdparty.materialcolor.quantize.QuantizerCelebi
import com.yhchat.canary.thirdparty.materialcolor.scheme.SchemeTonalSpot
import com.yhchat.canary.thirdparty.materialcolor.score.Score
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

private const val AVATAR_SAMPLE_SIZE = 96

internal data class AvatarCardColors(val container: Color, val onContainer: Color)

/**
 * Card-local Monet colors. Uses the existing Coil loader/cache, never a placeholder drawable.
 * Google's image seed pipeline is Celebi quantization followed by HCT-based Score ranking:
 * https://github.com/material-foundation/material-color-utilities/blob/f0268a6396f5e97ddef9def2651ed0dd6fefd57a/typescript/utils/image_utils.ts
 */
@Composable
internal fun rememberAvatarCardColors(account: String, avatarReference: String, avatarUrl: String,
    dark: Boolean): State<AvatarCardColors?> {
    val context = LocalContext.current
    // Reset across accounts/themes. While a replacement avatar loads, retain this account's
    // previous palette so the card transitions once, directly to the newly computed colors.
    return key(context, account, dark) {
        var completedAvatar by remember { mutableStateOf<String?>(null) }
        produceState<AvatarCardColors?>(initialValue = null, key1 = avatarReference, key2 = avatarUrl) {
            // Signed download URLs may change while the uploaded avatar remains identical.
            if (completedAvatar == avatarReference) return@produceState
            // A blank URL is the app's default AccountCircle avatar: keep the system scheme.
            if (avatarReference.isBlank() || avatarUrl.isBlank()) {
                completedAvatar = null; value = null; return@produceState
            }
            value = try {
                withTimeoutOrNull(10_000L) {
                    val image = withContext(Dispatchers.IO) {
                        val request = ImageRequest.Builder(context)
                            .data(avatarUrl)
                            .size(AVATAR_SAMPLE_SIZE)
                            .scale(Scale.FIT)
                            .precision(Precision.EXACT)
                            .allowHardware(false)
                            .build()
                        context.imageLoader.execute(request) as? SuccessResult
                    } ?: return@withTimeoutOrNull null
                    withContext(Dispatchers.Default) {
                        currentCoroutineContext().ensureActive()
                        val drawable = image.drawable
                        val width = drawable.intrinsicWidth.coerceAtLeast(1)
                        val height = drawable.intrinsicHeight.coerceAtLeast(1)
                        val scale = (AVATAR_SAMPLE_SIZE.toFloat() / maxOf(width, height)).coerceAtMost(1f)
                        // Bound even custom/SVG drawables before allocating or reading pixels.
                        val bitmap = drawable.toBitmap(
                            width = (width * scale).roundToInt().coerceIn(1, AVATAR_SAMPLE_SIZE),
                            height = (height * scale).roundToInt().coerceIn(1, AVATAR_SAMPLE_SIZE),
                            config = Bitmap.Config.ARGB_8888
                        )
                        val pixels = IntArray(bitmap.width * bitmap.height)
                        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                        var count = 0
                        for (pixel in pixels) {
                            // Match the official image utility: transparent padding has no vote.
                            if (AndroidColor.alpha(pixel) == 255) pixels[count++] = pixel
                        }
                        if (count == 0) return@withContext null
                        currentCoroutineContext().ensureActive()
                        val populations = QuantizerCelebi.quantize(pixels.copyOf(count), 128)
                        // For a neutral avatar, keep an actual image color instead of Google's
                        // default blue fallback, which would introduce an unrelated hue.
                        val fallback = populations.maxByOrNull { it.value }?.key ?: return@withContext null
                        val seed = Score.score(populations, 1, fallback, true).first()
                        currentCoroutineContext().ensureActive()
                        val scheme = SchemeTonalSpot(Hct.fromInt(seed), dark, 0.0)
                        AvatarCardColors(Color(scheme.primaryContainer), Color(scheme.onPrimaryContainer))
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            completedAvatar = avatarReference.takeIf { value != null }
        }
    }
}
