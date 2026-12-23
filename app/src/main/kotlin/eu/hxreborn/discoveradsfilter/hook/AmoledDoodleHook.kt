package eu.hxreborn.discoveradsfilter.hook

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.util.Log
import eu.hxreborn.discoveradsfilter.module
import eu.hxreborn.discoveradsfilter.util.Logger
import java.io.InputStream
import kotlin.math.abs

object AmoledDoodleHook {
    private val DOODLE_ASPECT_RATIOS = 2.8f..2.96f
    private const val DOODLE_BACKGROUND = 0xFF232429.toInt()
    private const val JPEG_TOLERANCE = 3
    private const val BLACK_POINT = 0x2C

    private val blackPointFilter =
        ColorMatrixColorFilter(
            ColorMatrix().apply {
                val scale = 255f / (255 - BLACK_POINT)
                setScale(scale, scale, scale, 1f)
                listOf(4, 9, 14).forEach { array[it] = -BLACK_POINT * scale }
            },
        )

    fun install(): Boolean {
        val decodeStream =
            BitmapFactory::class.java.getDeclaredMethod(
                "decodeStream",
                InputStream::class.java,
                Rect::class.java,
                BitmapFactory.Options::class.java,
            )
        module.hook(decodeStream).intercept { chain ->
            val decoded = chain.proceed() as Bitmap?
            val options = chain.args[2] as BitmapFactory.Options?
            val isJpeg = options?.outMimeType == "image/jpeg"
            if (decoded != null && isJpeg && hasDoodleShape(decoded)) {
                blackenDoodle(decoded)
            } else {
                decoded
            }
        }
        Logger.log(Log.INFO, "hooked doodle background")
        return true
    }

    private fun hasDoodleShape(bitmap: Bitmap): Boolean =
        bitmap.width.toFloat() / bitmap.height in DOODLE_ASPECT_RATIOS

    private fun blackenDoodle(decoded: Bitmap): Bitmap {
        val source = softwareBitmap(decoded) ?: return decoded
        if (!edgesMatchDoodleBackground(source)) return decoded

        val width = source.width
        val height = source.height
        val blackened = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, false)
        blackened.density = decoded.density
        val paint = Paint()
        paint.colorFilter = blackPointFilter
        Canvas(blackened).drawBitmap(source, 0f, 0f, paint)
        Logger.log(Log.INFO, "blackened doodle ${width}x$height")
        if (!decoded.isMutable) return blackened
        Canvas(decoded).drawBitmap(blackened, 0f, 0f, null)
        return decoded
    }

    private fun softwareBitmap(bitmap: Bitmap): Bitmap? =
        if (bitmap.config == Bitmap.Config.HARDWARE) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            bitmap
        }

    private fun edgesMatchDoodleBackground(bitmap: Bitmap): Boolean {
        val right = bitmap.width - 1
        val middle = bitmap.height / 2
        val bottom = bitmap.height - 1
        return isDoodleBackground(bitmap.getPixel(0, 0)) &&
            isDoodleBackground(bitmap.getPixel(right, 0)) &&
            isDoodleBackground(bitmap.getPixel(0, middle)) &&
            isDoodleBackground(bitmap.getPixel(right, middle)) &&
            isDoodleBackground(bitmap.getPixel(0, bottom)) &&
            isDoodleBackground(bitmap.getPixel(right, bottom))
    }

    private fun isDoodleBackground(pixel: Int): Boolean =
        abs(Color.red(pixel) - Color.red(DOODLE_BACKGROUND)) <= JPEG_TOLERANCE &&
            abs(Color.green(pixel) - Color.green(DOODLE_BACKGROUND)) <= JPEG_TOLERANCE &&
            abs(Color.blue(pixel) - Color.blue(DOODLE_BACKGROUND)) <= JPEG_TOLERANCE
}
