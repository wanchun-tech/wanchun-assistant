package dev.mygo

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.qrcode.QRCodeMultiReader

/** ZXing fallback for selected images, also exercised on the JVM. */
object QrImageDecoder {
    private val hints: Map<DecodeHintType, Any> = mapOf(
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
    )

    /** The texts of the QR codes in an ARGB image of [width] by [height]. */
    fun decodeRgb(width: Int, height: Int, pixels: IntArray): Set<String> {
        if (width <= 0 || height <= 0 || pixels.size.toLong() < width.toLong() * height) return emptySet()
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
}
