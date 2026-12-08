package wtf.iskra.x.account

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import java.nio.ByteBuffer

object PairingQr {
    fun render(code: String): Bitmap {
        require(code.length in 1..512)
        val encoding = QRCodeWriter().encode(code, BarcodeFormat.QR_CODE, 384, 384)
        val pixels = IntArray(encoding.width * encoding.height) { index ->
            if (encoding[index % encoding.width, index / encoding.width]) Color.BLACK else Color.WHITE
        }
        return Bitmap.createBitmap(pixels, encoding.width, encoding.height, Bitmap.Config.ARGB_8888)
    }

    suspend fun read(context: Context, image: Uri): String = withTimeLimit {
        val bytes = readAccountFile(context, image)
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val width = info.size.width
            val height = info.size.height
            val largest = maxOf(width, height)
            if (width <= 0 || height <= 0 || largest > MAX_SOURCE_EDGE) throw ArchiveRefused()
            if (largest > MAX_EDGE) {
                decoder.setTargetSize((width * MAX_EDGE / largest).coerceAtLeast(1), (height * MAX_EDGE / largest).coerceAtLeast(1))
            }
        }
        try {
            decode(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    fun decode(bitmap: Bitmap): String {
        if (bitmap.width > MAX_EDGE || bitmap.height > MAX_EDGE) throw ArchiveRefused()
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val source = RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
        val code = try {
            QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source)), mapOf(DecodeHintType.TRY_HARDER to true)).text
        } catch (_: ReaderException) {
            throw ArchiveRefused()
        } finally {
            pixels.fill(0)
        }
        if (code.length !in 1..512) throw ArchiveRefused()
        return code
    }

    private const val MAX_EDGE = 2048
    private const val MAX_SOURCE_EDGE = 16_384
}
