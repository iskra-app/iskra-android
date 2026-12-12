//  The Compose side of the blobatar port. The generator it draws is ported from blobatar
//  (https://blobatar.dev), MIT licence, Copyright (c) 2026 Alain. See Licenses/blobatar.txt.
//  Kotlin port of IskraDesign/Blobatar/BlobatarView.swift.

package wtf.iskra.design.blobatar

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import wtf.iskra.design.LocalAccent

@Composable
fun BlobatarFace(seed: String, modifier: Modifier = Modifier, backdrop: Blobatar.Backdrop = Blobatar.Backdrop.CIRCLE) {
    val drawing = remember(seed, backdrop) { BlobatarCache.drawing(seed, backdrop) }
    val dark = LocalAccent.current.isDark
    Canvas(modifier) {
        drawIntoCanvas { drawing.draw(it.nativeCanvas, size.width, size.height, dark) }
    }
}

/** Cached geometry in the generator's 100 × 100 coordinates. */
internal class BlobatarDrawing(figure: Blobatar.Figure) {
    private val plate = figure.backdrop?.path(1f)?.asAndroidPath()
    private val head = BlobatarPalette.color(figure.palette.head)
    private val silhouette = Path().apply {
        val marks = figure.marks.drop(if (plate == null) 0 else 1)
        val eyeCount = figure.layout.eyes.size
        for (mark in marks.dropLast(eyeCount)) op(mark.path(1f).asAndroidPath(), Path.Op.UNION)
        for (eye in marks.takeLast(eyeCount)) op(eye.path(1f).asAndroidPath(), Path.Op.DIFFERENCE)
    }

    fun draw(canvas: AndroidCanvas, width: Float, height: Float, dark: Boolean) {
        val side = minOf(width, height)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.save()
        canvas.translate((width - side) / 2, (height - side) / 2)
        canvas.scale(side / 100, side / 100)
        if (plate != null) {
            val weight = if (dark) 0.31f else 0.24f
            val offset = if (dark) 0f else 1f - weight
            paint.color = head.copy(red = head.red * weight + offset, green = head.green * weight + offset,
                blue = head.blue * weight + offset).toArgb()
            canvas.drawPath(plate, paint)
            canvas.clipPath(plate)
        }
        canvas.translate(-5f, -5f)
        canvas.scale(1.1f, 1.1f)
        paint.color = head.toArgb()
        canvas.drawPath(silhouette, paint)
        canvas.restore()
    }
}

/**
 * Уже вычисленные существа. blobatar стоит хэша и тригонометрии — ничто, пока список не перерисовывает
 * сорок строк за кадр. Ограничен: долгий сеанс видит много отправителей, а это удобство, не склад.
 */
internal object BlobatarCache {
    private const val LIMIT = 512

    private val drawings = object : LinkedHashMap<String, BlobatarDrawing>(LIMIT, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, BlobatarDrawing>) = size > LIMIT
    }

    @Synchronized
    fun drawing(seed: String, backdrop: Blobatar.Backdrop): BlobatarDrawing = drawings.getOrPut("$backdrop\u0000$seed") {
        val figure = Blobatar.figure(seed, Blobatar.Options(backdrop = backdrop))
        BlobatarDrawing(figure)
    }
}
