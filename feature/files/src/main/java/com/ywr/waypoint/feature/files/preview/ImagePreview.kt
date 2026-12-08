package com.ywr.waypoint.feature.files.preview

import com.ywr.waypoint.core.base.fmt
import com.ywr.waypoint.core.base.tx
import com.ywr.waypoint.feature.files.R
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.ywr.waypoint.core.files.Formats
import com.ywr.waypoint.feature.files.CenterMessage
import com.ywr.waypoint.feature.files.LocalFilesStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** 解码出来的图。[sample] 是采样倍数（1 = 原始分辨率）。 */
internal class DecodedImage(val bitmap: Bitmap, val sourceWidth: Int, val sourceHeight: Int, val sample: Int, val rotation: Int)

internal object ImageDecoder {
    /** 单边上限：超过多数 GPU 的最大纹理尺寸画不出来。 */
    const val MAX_DIMENSION = 4096

    /** 像素总数上限：1200 万像素 ≈ 48 MB（ARGB_8888）。再大的图先按 2 的幂降采样。 */
    const val MAX_PIXELS = 12_000_000L

    /** 算采样倍数：2 的幂，直到单边和总像素都在上限以内。纯函数，便于单测。 */
    fun sampleSize(width: Int, height: Int, maxDimension: Int = MAX_DIMENSION, maxPixels: Long = MAX_PIXELS): Int {
        var sample = 1
        while (width / sample > maxDimension || height / sample > maxDimension ||
            (width / sample).toLong() * (height / sample) > maxPixels
        ) {
            sample *= 2
        }
        return sample
    }

    /**
     * 两遍解码：先 `inJustDecodeBounds` 只读尺寸，算出采样倍数，再真正解码——
     * 一亿像素的全景图也不会按原始分辨率进内存。然后按 EXIF 方向摆正。
     */
    fun decode(file: File): DecodedImage {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IllegalArgumentException(tx(R.string.fm_not_a_decodable_image_or_the))
        val sample = sampleSize(bounds.outWidth, bounds.outHeight)
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val raw = BitmapFactory.decodeFile(file.path, opts) ?: throw IllegalArgumentException(tx(R.string.fm_failed_to_decode_the_image))

        val orientation = runCatching {
            ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val m = Matrix()
        var rotation = 0
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> { m.postRotate(90f); rotation = 90 }
            ExifInterface.ORIENTATION_ROTATE_180 -> { m.postRotate(180f); rotation = 180 }
            ExifInterface.ORIENTATION_ROTATE_270 -> { m.postRotate(270f); rotation = 270 }
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f); rotation = 90 }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f); rotation = 270 }
        }
        val upright = if (m.isIdentity) raw else {
            Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true).also { if (it !== raw) raw.recycle() }
        }
        val swap = rotation == 90 || rotation == 270
        return DecodedImage(
            upright,
            if (swap) bounds.outHeight else bounds.outWidth,
            if (swap) bounds.outWidth else bounds.outHeight,
            sample,
            rotation,
        )
    }
}

/** 图片预览：双指缩放、拖动平移、双击在「适应屏幕 / 放大」之间切换。 */
@Composable
internal fun ImagePreview(file: File) {
    var image by remember { mutableStateOf<DecodedImage?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(file) {
        try {
            image = withContext(Dispatchers.IO) { ImageDecoder.decode(file) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            error = tx(R.string.fm_the_image_is_too_large_to)
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        }
    }
    DisposableEffect(Unit) { onDispose { image?.bitmap?.recycle() } }

    val img = image
    when {
        error != null -> CenterMessage(tx(R.string.fm_can_t_open_this_image), detail = error, isError = true)
        img == null -> CenterMessage(tx(R.string.fm_decoding))
        else -> {
            var scale by remember { mutableFloatStateOf(1f) }
            var offset by remember { mutableStateOf(Offset.Zero) }
            BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).clipToBounds()) {
                val w = constraints.maxWidth.toFloat()
                val h = constraints.maxHeight.toFloat()

                // 放大后最多能把图拖到边缘对齐，不让它被拖出屏幕
                fun clamp(o: Offset, s: Float): Offset {
                    val maxX = (w * (s - 1f) / 2f).coerceAtLeast(0f)
                    val maxY = (h * (s - 1f) / 2f).coerceAtLeast(0f)
                    return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
                }

                Image(
                    bitmap = remember(img) { img.bitmap.asImageBitmap() },
                    contentDescription = file.name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(img) {
                            detectTransformGestures { centroid, pan, zoom, _ ->
                                val next = (scale * zoom).coerceIn(1f, MAX_SCALE)
                                // 以手指中心为锚点缩放
                                val center = Offset(w / 2f, h / 2f)
                                val anchored = (offset - (centroid - center)) * (next / scale) + (centroid - center)
                                scale = next
                                offset = clamp(anchored + pan, next)
                            }
                        }
                        .pointerInput(img) {
                            detectTapGestures(onDoubleTap = { tap ->
                                if (scale > 1.01f) {
                                    scale = 1f
                                    offset = Offset.Zero
                                } else {
                                    val center = Offset(w / 2f, h / 2f)
                                    scale = DOUBLE_TAP_SCALE
                                    offset = clamp((center - tap) * (DOUBLE_TAP_SCALE - 1f), DOUBLE_TAP_SCALE)
                                }
                            })
                        }
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        },
                )
                Text(
                    buildString {
                        append("${img.sourceWidth}×${img.sourceHeight}")
                        if (img.sample > 1) append(tx(R.string.fm_image_sampled, img.sample))
                        if (img.rotation != 0) append(" · EXIF ${img.rotation}°")
                        append(" · ${Formats.size(file.length())}")
                        if (scale > 1.01f) append(fmt(" · %.1f×", scale))
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(10.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalFilesStyle.current.mono),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private const val MAX_SCALE = 8f
private const val DOUBLE_TAP_SCALE = 2.5f
