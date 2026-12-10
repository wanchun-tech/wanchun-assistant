package dev.mygo

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.qrcode.QRCodeMultiReader

/**
 * A rectangle of a camera frame's Y (luminance) plane: [pixels] is the plane
 * as the camera hands it over, rows [rowStride] bytes apart, and the
 * rectangle starts at [left], [top] and is [width] by [height].
 */
class LumaRegion(val pixels: ByteArray, val rowStride: Int, val left: Int, val top: Int, val width: Int, val height: Int)

/**
 * ZXing QR decoding of a luminance frame, with no Android types in it so the
 * regression tests run it on the JVM. The camera path tries ML Kit first and
 * falls back to this; the gallery path does the same.
 */
object QrFrameDecoder {
    private val hints: Map<DecodeHintType, Any> = mapOf(
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
    )

    /** How much of the frame's middle each zoom pass looks at, and how much it enlarges it. */
    private val zoomPasses = arrayOf(0.5 to 2, 0.34 to 3)

    /**
     * The texts of the QR codes in [region], turned upright first: the
     * camera's frames lie as the sensor reads them, and
     * [rotationDegrees] is the clockwise turn that stands them up.
     */
    fun decode(region: LumaRegion, rotationDegrees: Int): Set<String> {
        val turned = ((rotationDegrees % 360) + 360) % 360
        val upright = upright(region, turned) ?: return emptySet()
        val whole = read(upright.source())
        if (whole.isNotEmpty()) return whole
        // A label's code is small in the frame: look at the middle, enlarged,
        // where the user aims, where the binarizer gets more pixels per module.
        val found = LinkedHashSet<String>()
        for ((fraction, factor) in zoomPasses) {
            val zoomed = zoom(upright, fraction, factor) ?: continue
            found += read(zoomed.source())
        }
        return found
    }

    /** The texts of the QR codes in an ARGB image of [width] by [height]. */
    fun decodeRgb(width: Int, height: Int, pixels: IntArray): Set<String> {
        if (width <= 0 || height <= 0 || pixels.size < width * height) return emptySet()
        return read(RGBLuminanceSource(width, height, pixels))
    }

    private fun read(source: com.google.zxing.LuminanceSource): Set<String> {
        val reader = QRCodeMultiReader()
        return try {
            reader.decodeMultiple(BinaryBitmap(HybridBinarizer(source)), hints)
                .mapNotNull { it.text?.trim()?.takeIf(String::isNotEmpty) }
                .toSet()
        } catch (_: ReaderException) {
            emptySet()
        } catch (_: IllegalArgumentException) {
            emptySet()
        }
    }

    /**
     * The rectangle as a contiguous, upright frame, or null when it does not
     * lie inside the plane. [turned] is the clockwise turn the camera
     * reports, 0, 90, 180 or 270; anything else is not a frame to read.
     */
    private fun upright(region: LumaRegion, turned: Int): Frame? {
        val width = region.width
        val height = region.height
        if (width <= 0 || height <= 0 || region.rowStride < width || region.left < 0 || region.top < 0) return null
        val pixels = region.pixels
        if (region.left + width > region.rowStride) return null
        if ((region.top + height - 1).toLong() * region.rowStride + region.left + width > pixels.size) return null
        if (turned == 0) {
            val out = ByteArray(width * height)
            for (row in 0 until height) {
                System.arraycopy(pixels, (region.top + row) * region.rowStride + region.left, out, row * width, width)
            }
            return Frame(out, width, height)
        }
        if (turned != 90 && turned != 180 && turned != 270) return null
        val outWidth = if (turned == 180) width else height
        val outHeight = if (turned == 180) height else width
        val out = ByteArray(outWidth * outHeight)
        for (y in 0 until height) {
            val rowStart = (region.top + y) * region.rowStride + region.left
            for (x in 0 until width) {
                val value = pixels[rowStart + x]
                when (turned) {
                    90 -> out[x * outWidth + (height - 1 - y)] = value
                    180 -> out[(height - 1 - y) * outWidth + (width - 1 - x)] = value
                    else -> out[(width - 1 - x) * outWidth + y] = value
                }
            }
        }
        return Frame(out, outWidth, outHeight)
    }

    /**
     * The middle [fraction] of [frame], enlarged [factor] times with bilinear
     * interpolation, or null when there is nothing to gain.
     */
    private fun zoom(frame: Frame, fraction: Double, factor: Int): Frame? {
        val width = frame.width
        val height = frame.height
        val pixels = frame.pixels
        val cropWidth = (width * fraction).toInt()
        val cropHeight = (height * fraction).toInt()
        if (cropWidth < 16 || cropHeight < 16) return null
        val left = (width - cropWidth) / 2
        val top = (height - cropHeight) / 2
        val outWidth = cropWidth * factor
        val outHeight = cropHeight * factor
        if (outWidth > 4096 || outHeight > 4096) return null
        val out = ByteArray(outWidth * outHeight)
        for (y in 0 until outHeight) {
            val sourceY = top + (y + 0.5) / factor - 0.5
            val y0 = sourceY.toInt().coerceIn(0, height - 1)
            val y1 = (y0 + 1).coerceAtMost(height - 1)
            val weightY = (sourceY - y0).coerceIn(0.0, 1.0)
            for (x in 0 until outWidth) {
                val sourceX = left + (x + 0.5) / factor - 0.5
                val x0 = sourceX.toInt().coerceIn(0, width - 1)
                val x1 = (x0 + 1).coerceAtMost(width - 1)
                val weightX = (sourceX - x0).coerceIn(0.0, 1.0)
                val topLeft = pixels[y0 * width + x0].toInt() and 0xFF
                val topRight = pixels[y0 * width + x1].toInt() and 0xFF
                val bottomLeft = pixels[y1 * width + x0].toInt() and 0xFF
                val bottomRight = pixels[y1 * width + x1].toInt() and 0xFF
                val upper = topLeft + (topRight - topLeft) * weightX
                val lower = bottomLeft + (bottomRight - bottomLeft) * weightX
                out[y * outWidth + x] = (upper + (lower - upper) * weightY).toInt().coerceIn(0, 255).toByte()
            }
        }
        return Frame(out, outWidth, outHeight)
    }

    /** A contiguous luminance image. */
    private fun Frame.source(): com.google.zxing.LuminanceSource =
        PlanarYUVLuminanceSource(pixels, width, height, 0, 0, width, height, false)

    private class Frame(val pixels: ByteArray, val width: Int, val height: Int)
}
