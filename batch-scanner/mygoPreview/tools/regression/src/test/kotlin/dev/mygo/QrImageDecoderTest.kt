package dev.mygo

import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.qrcode.QRCodeMultiReader
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.*
import org.junit.Test

class QrImageDecoderTest {
    private val text = "WC-000042"

    /** A QR code of [text], [edge] pixels square, as luminance bytes. */
    private fun qr(edge: Int, payload: String = text): ByteArray {
        val matrix = QRCodeWriter().encode(
            payload, BarcodeFormat.QR_CODE, edge, edge,
            mapOf(EncodeHintType.MARGIN to 2, EncodeHintType.CHARACTER_SET to "UTF-8"),
        )
        return ByteArray(edge * edge) { if (matrix.get(it % edge, it / edge)) 0 else 255.toByte() }
    }

    @Test fun readsIndustrialAndRetailBarcodesWithoutLosingZeros() {
        val writer = com.google.zxing.MultiFormatWriter()
        for ((format, value) in listOf(
            BarcodeFormat.CODE_128 to "X1_000042",
            BarcodeFormat.CODE_39 to "WC-00042",
            BarcodeFormat.CODE_93 to "ABC004",
            BarcodeFormat.ITF to "000042",
            BarcodeFormat.EAN_13 to "6901234567892",
            BarcodeFormat.EAN_8 to "96385074"
        )) {
            val matrix = writer.encode(value, format, 640, 160)
            val pixels = IntArray(640*160) { if(matrix[it%640,it/640]) 0xff000000.toInt() else -1 }
            assertEquals(format.name,setOf(value),QrImageDecoder.decodeRgb(640,160,pixels))
        }
    }

    @Test fun rejectsInvalidRgbImages() {
        assertTrue(QrImageDecoder.decodeRgb(64, 48, IntArray(10)).isEmpty())
        assertTrue(QrImageDecoder.decodeRgb(Int.MAX_VALUE, 48, IntArray(10)).isEmpty())
    }

    @Test fun decodesRgbImages() {
        val edge = 200
        val code = qr(edge)
        val pixels = IntArray(edge * edge) {
            val luminance = code[it].toInt() and 0xFF
            (0xFF shl 24) or (luminance shl 16) or (luminance shl 8) or luminance
        }
        assertEquals(setOf(text), QrImageDecoder.decodeRgb(edge, edge, pixels))
    }

    @Test fun smallRotatedDeviceLabelsCanBeRecoveredFromPhotos() {
        val width = 960
        val height = 1440
        val scale = 3
        val cases = listOf("""{"deviceId":"000042"}""", "https://example.test/?sn=X1%5F001")
        for (payload in cases) {
            val edge = 80
            val code = qr(edge, payload)
            var misses = 0
            for (offset in 0 until 6) {
                val frame = ByteArray(width * height) { 255.toByte() }
                for (y in 0 until edge) {
                    for (x in 0 until edge) {
                        frame[(700 + offset + y) * width + 300 + x] = code[(edge - 1 - x) * edge + y]
                    }
                }
                // Model a lower-resolution analysis stream by averaging luma.
                val w = width / scale
                val h = height / scale
                val analysis = ByteArray(w * h) { i ->
                    val start = i / w * scale * width + i % w * scale
                    var sum = 0
                    for (y in 0 until scale) {
                        for (x in 0 until scale) {
                            sum += frame[start + y * width + x].toInt() and 255
                        }
                    }
                    (sum / (scale * scale)).toByte()
                }
                // The previous CameraPlugin used the luma plane and no decode hints.
                val source = PlanarYUVLuminanceSource(analysis, w, h, 0, 0, w, h, false)
                val live = try {
                    QRCodeMultiReader().decodeMultiple(BinaryBitmap(HybridBinarizer(source))).map { it.text }
                } catch (_: ReaderException) {
                    emptyList()
                }
                if (payload !in live) misses++
                val pixels = IntArray(frame.size) {
                    val luma = frame[it].toInt() and 255
                    0xFF000000.toInt() or (luma * 0x010101)
                }
                assertEquals("payload $payload at offset $offset", setOf(payload), QrImageDecoder.decodeRgb(width, height, pixels))
            }
            assertTrue("expected a default-decoder miss for $payload", misses > 0)
            println("Default ZXing missed $misses/6 offsets for $payload")
        }
    }
}
