package dev.mygo

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.*
import org.junit.Test

class QrImageDecoderTest {
    private val text = "WC-000042"

    /** A QR code of [text], [edge] pixels square, as luminance bytes. */
    private fun qr(edge: Int): ByteArray {
        val matrix = QRCodeWriter().encode(
            text, BarcodeFormat.QR_CODE, edge, edge,
            mapOf(EncodeHintType.MARGIN to 2, EncodeHintType.CHARACTER_SET to "UTF-8"),
        )
        return ByteArray(edge * edge) { if (matrix.get(it % edge, it / edge)) 0 else 255.toByte() }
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
}
