package dev.mygo

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.*
import org.junit.Test
import java.util.Random

/**
 * The camera path's ZXing fallback, run on the JVM: [QrFrameDecoder] has no
 * Android types in it. ML Kit, which the app tries first, is an Android
 * library with native code and cannot run here; a device is the only way to
 * try it.
 */
class QrFrameDecoderTest {
    private val text = "WC-000042"

    /** A QR code of [text], [edge] pixels square, as luminance bytes. */
    private fun qr(edge: Int): ByteArray {
        val matrix = QRCodeWriter().encode(
            text, BarcodeFormat.QR_CODE, edge, edge,
            mapOf(EncodeHintType.MARGIN to 2, EncodeHintType.CHARACTER_SET to "UTF-8"),
        )
        return ByteArray(edge * edge) { if (matrix.get(it % edge, it / edge)) 0 else 255.toByte() }
    }

    private fun image(width: Int, height: Int, fill: Int = 205): ByteArray = ByteArray(width * height) { fill.toByte() }

    private fun paste(frame: ByteArray, width: Int, height: Int, patch: ByteArray, edge: Int, centerX: Int, centerY: Int) {
        val left = centerX - edge / 2
        val top = centerY - edge / 2
        for (y in 0 until edge) {
            System.arraycopy(patch, y * edge, frame, (top + y) * width + left, edge)
        }
        assertTrue(left >= 0 && top >= 0 && left + edge <= width && top + edge <= height)
    }

    /** A 1-2-1 blur, then noise of up to [noise] levels either way, as a lens and a sensor give. */
    private fun degrade(pixels: ByteArray, width: Int, height: Int, noise: Int, seed: Long): ByteArray {
        val blurred = ByteArray(pixels.size)
        for (y in 0 until height) {
            for (x in 0 until width) {
                var sum = 0
                var count = 0
                for (dy in -1..1) for (dx in -1..1) {
                    val sx = x + dx
                    val sy = y + dy
                    if (sx in 0 until width && sy in 0 until height) {
                        val weight = (if (dx == 0) 2 else 1) * (if (dy == 0) 2 else 1)
                        sum += (pixels[sy * width + sx].toInt() and 0xFF) * weight
                        count += weight
                    }
                }
                blurred[y * width + x] = (sum / count).toByte()
            }
        }
        val random = Random(seed)
        return ByteArray(pixels.size) {
            ((blurred[it].toInt() and 0xFF) + random.nextInt(2 * noise + 1) - noise).coerceIn(0, 255).toByte()
        }
    }

    /** [upright] turned counter-clockwise by [degrees]: what the sensor reads before the decoder turns it back. */
    private fun sensorFrame(upright: ByteArray, width: Int, height: Int, degrees: Int): Triple<ByteArray, Int, Int> {
        if (degrees == 0 || degrees == 180) {
            val out = ByteArray(upright.size)
            for (y in 0 until height) for (x in 0 until width) {
                val tx = if (degrees == 180) width - 1 - x else x
                val ty = if (degrees == 180) height - 1 - y else y
                out[ty * width + tx] = upright[y * width + x]
            }
            return Triple(out, width, height)
        }
        val outWidth = height
        val outHeight = width
        val out = ByteArray(upright.size)
        for (y in 0 until height) for (x in 0 until width) {
            if (degrees == 90) {
                // Counter-clockwise by 90: (x, y) -> (y, width - 1 - x).
                out[(width - 1 - x) * outWidth + y] = upright[y * width + x]
            } else {
                // Clockwise by 90: (x, y) -> (height - 1 - y, x).
                out[x * outWidth + (height - 1 - y)] = upright[y * width + x]
            }
        }
        return Triple(out, outWidth, outHeight)
    }

    /** A plane as the camera hands it over: rows padded to [rowStride], the frame [left], [top] into it. */
    private fun plane(frame: ByteArray, width: Int, height: Int, rowStride: Int, left: Int, top: Int): LumaRegion {
        val pixels = ByteArray(rowStride * (top + height))
        for (row in 0 until top + height) {
            for (index in 0 until rowStride) pixels[row * rowStride + index] = 0x5A
        }
        for (row in 0 until height) {
            System.arraycopy(frame, row * width, pixels, (top + row) * rowStride + left, width)
        }
        return LumaRegion(pixels, rowStride, left, top, width, height)
    }

    @Test fun decodesSmallCodesInEveryOrientation() {
        for ((width, height) in listOf(640 to 480, 1280 to 720)) {
            for (edge in listOf(60, 90, 140)) {
                for (degrees in listOf(0, 90, 180, 270)) {
                    val upright = image(width, height)
                    paste(upright, width, height, qr(edge), edge, width / 2, height / 2)
                    val (sensor, sensorWidth, sensorHeight) = sensorFrame(upright, width, height, degrees)
                    val noisy = degrade(sensor, sensorWidth, sensorHeight, 10, seed = (width + edge * 7 + degrees).toLong())
                    val region = plane(noisy, sensorWidth, sensorHeight, sensorWidth + 37, 8, 4)
                    assertEquals(
                        "${width}x$height 码 $edge 像素 旋转 $degrees",
                        setOf(text),
                        QrFrameDecoder.decode(region, degrees),
                    )
                }
            }
        }
    }

    @Test fun enlargesTheMiddleForACodeTheWholeFrameCannotRead() {
        val width = 1280
        val height = 720
        val middle = image(width, height)
        paste(middle, width, height, qr(56), 56, width / 2, height / 2)
        assertEquals(
            setOf(text),
            QrFrameDecoder.decode(plane(degrade(middle, width, height, 10, seed = 5), width, height, width, 0, 0), 0),
        )
        // The same code in a corner is left to the whole frame, which does not
        // read one this small: nothing, and no failure.
        val corner = image(width, height)
        paste(corner, width, height, qr(56), 56, 160, 120)
        assertTrue(QrFrameDecoder.decode(plane(degrade(corner, width, height, 10, seed = 5), width, height, width, 0, 0), 0).isEmpty())
    }

    @Test fun decodesCodeOffCenterInFullFrame() {
        val width = 1280
        val height = 720
        val upright = image(width, height)
        paste(upright, width, height, qr(140), 140, 200, 160)
        val noisy = degrade(upright, width, height, 8, seed = 11)
        assertEquals(setOf(text), QrFrameDecoder.decode(plane(noisy, width, height, width, 0, 0), 0))
    }

    @Test fun reportsEveryCodeInTheFrame() {
        val width = 1280
        val height = 720
        val frame = image(width, height)
        paste(frame, width, height, qr(140), 140, 360, 360)
        val other = "WC-000043"
        val matrix = QRCodeWriter().encode(other, BarcodeFormat.QR_CODE, 140, 140, mapOf(EncodeHintType.MARGIN to 2))
        val patch = ByteArray(140 * 140) { if (matrix.get(it % 140, it / 140)) 0 else 255.toByte() }
        paste(frame, width, height, patch, 140, 920, 360)
        assertEquals(setOf(text, other), QrFrameDecoder.decode(plane(frame, width, height, width, 0, 0), 0))
    }

    @Test fun returnsNothingWithoutACode() {
        val width = 640
        val height = 480
        val blank = degrade(image(width, height), width, height, 25, seed = 3)
        assertTrue(QrFrameDecoder.decode(plane(blank, width, height, width + 16, 0, 0), 0).isEmpty())
        assertTrue(QrFrameDecoder.decode(plane(blank, width, height, width, 0, 0), 90).isEmpty())
        // A code too small to read is not a code: no text, and no failure either.
        val tiny = image(width, height)
        paste(tiny, width, height, qr(18), 18, width / 2, height / 2)
        assertTrue(QrFrameDecoder.decode(plane(tiny, width, height, width, 0, 0), 0).isEmpty())
    }

    @Test fun returnsNothingForFramesItCannotRead() {
        val frame = image(64, 48)
        assertTrue(QrFrameDecoder.decode(LumaRegion(frame, 64, 0, 0, 64, 48), 0).isEmpty())
        assertTrue(QrFrameDecoder.decode(LumaRegion(frame, 64, 0, 0, 64, 49), 0).isEmpty())
        assertTrue(QrFrameDecoder.decode(LumaRegion(frame, 64, 8, 0, 64, 48), 0).isEmpty())
        assertTrue(QrFrameDecoder.decode(LumaRegion(frame, 64, 0, 0, 64, 48), 45).isEmpty())
        assertTrue(QrFrameDecoder.decode(LumaRegion(ByteArray(0), 64, 0, 0, 64, 48), 0).isEmpty())
        assertTrue(QrFrameDecoder.decodeRgb(64, 48, IntArray(10)).isEmpty())
    }

    @Test fun decodesRgbImages() {
        val edge = 200
        val code = qr(edge)
        val pixels = IntArray(edge * edge) {
            val luminance = code[it].toInt() and 0xFF
            (0xFF shl 24) or (luminance shl 16) or (luminance shl 8) or luminance
        }
        assertEquals(setOf(text), QrFrameDecoder.decodeRgb(edge, edge, pixels))
    }
}
