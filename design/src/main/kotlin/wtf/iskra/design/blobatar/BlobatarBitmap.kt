//  The bitmap side of the blobatar port. The generator it draws is ported from blobatar
//  (https://blobatar.dev), MIT licence, Copyright (c) 2026 Alain. See Licenses/blobatar.txt.
//  Kotlin port of BlobatarImage in IskraDesign.

package wtf.iskra.design.blobatar

import android.graphics.Bitmap
import android.graphics.Canvas
import android.content.Context
import android.content.res.Configuration

/**
 * То же существо, что [BlobatarFace], но картинкой — для мест, где Compose нет: лицо отправителя на
 * уведомлении (`Person` в `MessagingStyle`) и на ярлыке разговора. Без фото человек на экране
 * блокировки выглядит так же, как в списке чатов, а не буквой, которую нарисовала система.
 *
 * С подложкой-кругом: систему просят обрезать картинку в круг, и существо без подложки на тёмной шторке
 * пропадало бы краями.
 */
object BlobatarBitmap {
    fun render(context: Context, seed: String, size: Int): Bitmap {
        val drawing = BlobatarCache.drawing(seed, Blobatar.Backdrop.CIRCLE)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        drawing.draw(Canvas(bitmap), size.toFloat(), size.toFloat(), night == Configuration.UI_MODE_NIGHT_YES)
        return bitmap
    }
}
