package wtf.iskra.features.support

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import wtf.iskra.core.media.MediaLoader
import wtf.iskra.core.rooms.RoomFace
import wtf.iskra.design.Theme
import wtf.iskra.design.blobatar.BlobatarFace
import java.text.BreakIterator

/** Загрузчик медиа вошедшего сеанса. Нет сеанса — нет картинок, и лица рисуются без них. */
val LocalMediaLoader = compositionLocalOf<MediaLoader?> { null }

/** Кто читает: его лицо стоит в кластере группы рядом с остальными. */
val LocalOwnAvatarUrl = compositionLocalOf<String?> { null }
val LocalOwnUserId = compositionLocalOf { "" }

/** Настройки приложения — для того, что экран читает и пишет по ходу (недавние реакции). */
val LocalAppSettings = compositionLocalOf<wtf.iskra.core.support.AppSettings?> { null }

/** Два силуэта: круг — человек или чат, скруглённый квадрат — пространство, видно до всяких слов. */
enum class AvatarShape {
    CIRCLE,
    ROUNDED_SQUARE,
    ;

    fun shape(size: Dp): Shape = when (this) {
        CIRCLE -> CircleShape
        ROUNDED_SQUARE -> RoundedCornerShape(size * SPACE_CORNER)
    }
}

/** Скругление пространства — доля размера, чтобы на крупном шрифте квадрат не стал острой плиткой. */
private const val SPACE_CORNER = 0.28f

/** По умолчанию фото профиля имеет приоритет, а у людей без фото отображается мордочка. */
data class FaceMode(
    val creatures: Boolean = true,
    val forced: Boolean = false,
)

val LocalFaceMode = compositionLocalOf { FaceMode() }

/**
 * Круглое лицо: картинка, если есть; заместитель, пока она не пришла, — и он же навсегда, если её
 * нет. Порт `Avatar.swift`. Заместитель — не спиннер: у большинства людей картинки нет вовсе, и
 * список серых кругов, тихо крутящихся, был бы приложением, изображающим занятость. Поэтому
 * заместитель рисуется сразу как ответ, а фото, придя, сменяет его плавно, не двигая строку.
 */
@Composable
fun Avatar(
    name: String,
    url: String?,
    size: Dp,
    modifier: Modifier = Modifier,
    shape: AvatarShape = AvatarShape.CIRCLE,
    /** Из чего растёт существо: Matrix ID или ID комнаты. **Идентификатор, никогда имя.** */
    seed: String? = null,
) {
    val faces = LocalFaceMode.current
    // Принудительно — картинка даже не скачивается: иначе переключатель тихо стоил бы людям трафика.
    val image = rememberAvatarImage(url.takeUnless { faces.creatures && faces.forced && seed != null }, size)
    val outline = shape.shape(size)
    val drawsCreature = faces.creatures && seed != null && image == null
    // Подложка под буквами одна для всех, как серые диски на iOS: цвет по человеку делал одного
    // красным, а другого серым — без смысла, который читался бы в списке.
    val scheme = MaterialTheme.colorScheme
    val fill = scheme.secondaryContainer
    val ink = scheme.onSecondaryContainer
    Box(
        modifier
            .size(size)
            .clip(outline)
            // Под существом серой подложки нет: оно рисует своё тело и сидит прямо на фоне.
            .then(if (drawsCreature) Modifier else Modifier.background(fill)),
        contentAlignment = Alignment.Center,
    ) {
        Crossfade(targetState = image, animationSpec = tween(Theme.Timing.reaction.inWholeMilliseconds.toInt()), label = "avatar") { loaded ->
            when {
                loaded != null -> Image(loaded, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                drawsCreature && seed != null -> BlobatarFace(seed, Modifier.fillMaxSize())
                else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        initials(name),
                        fontSize = initialsSize(size),
                        fontWeight = FontWeight.Medium,
                        color = ink,
                    )
                }
            }
        }
    }
}

/**
 * Лицо рядом с разговором — три ответа по порядку (`RoomAvatar.swift`): своя картинка комнаты; люди
 * в ней, когда это группа и сервер назвал нескольких; один заместитель для самой комнаты. Личный
 * чат до середины не доходит: он уже взял картинку и сид собеседника в `RoomSummary`.
 */
@Composable
fun RoomAvatar(
    name: String,
    url: String?,
    size: Dp,
    modifier: Modifier = Modifier,
    shape: AvatarShape = AvatarShape.CIRCLE,
    seed: String? = null,
    faces: List<RoomFace> = emptyList(),
) {
    val me = LocalOwnUserId.current
    if (url == null && faces.isNotEmpty()) {
        val cluster = if (me.isEmpty()) faces.take(5) else
            faces.filter { it.id != me }.take(4) + RoomFace(me, me, LocalOwnAvatarUrl.current)
        CompositionLocalProvider(LocalFaceMode provides FaceMode()) { FaceCluster(cluster, size, modifier) }
    } else if (faces.isNotEmpty()) {
        CompositionLocalProvider(LocalFaceMode provides FaceMode()) { Avatar(name, url, size, modifier, shape, seed) }
    } else {
        Avatar(name, url, size, modifier, shape, seed)
    }
}

private val clusterPlaces = listOf(
    listOf(0.5f to 0.5f),
    listOf(0.34f to 0.39f, 0.66f to 0.61f),
    listOf(0.5f to 0.31f, 0.31f to 0.62f, 0.69f to 0.62f),
    listOf(0.32f to 0.32f, 0.68f to 0.32f, 0.32f to 0.68f, 0.68f to 0.68f),
    listOf(0.35f to 0.28f, 0.65f to 0.28f, 0.24f to 0.55f, 0.76f to 0.55f, 0.5f to 0.71f),
)
private val clusterSizes = listOf(0.65f, 0.55f, 0.49f, 0.44f, 0.38f)

@Composable
private fun FaceCluster(faces: List<RoomFace>, size: Dp, modifier: Modifier) {
    val gray = if (wtf.iskra.design.LocalAccent.current.isDark) 0.23f else 0.87f
    val inner = size * clusterSizes[faces.size - 1]
    Box(modifier.size(size).clip(CircleShape).background(androidx.compose.ui.graphics.Color(gray, gray, gray))) {
        faces.zip(clusterPlaces[faces.size - 1]).forEach { (face, place) ->
            Avatar(face.name, face.avatarUrl, inner, seed = face.id,
                modifier = Modifier.offset(x = size * place.first - inner / 2, y = size * place.second - inner / 2))
        }
    }
}

/** Буквы — четыре десятых круга. */
@Composable
private fun initialsSize(size: Dp): TextUnit = with(LocalDensity.current) { (size * INITIALS_FRACTION).toSp() }

private const val INITIALS_FRACTION = 0.4f

/** Первая видимая буква первых двух слов — не половина суррогатной пары и не «@» перед ID. */
internal fun initials(name: String): String {
    val words = name.trimStart('#', '@', '!').split(' ', ' ').filter { it.isNotBlank() }.take(2)
    return words.joinToString("") { word ->
        val iterator = BreakIterator.getCharacterInstance()
        iterator.setText(word)
        word.substring(0, iterator.next().coerceAtLeast(1)).uppercase()
    }
}

/**
 * Картинка по `mxc://`, из памяти или от сервера. Только в памяти, не на диске: аватарки публичны,
 * но единственный кэш приложения — стор SDK, а второй рядом — это каталог чужих лиц в бэкапе,
 * которого никто не собирался делать. Запрос — в пикселях круга, а не в dp: иначе размазня.
 */
@Composable
internal fun rememberAvatarImage(url: String?, size: Dp): ImageBitmap? {
    val loader = LocalMediaLoader.current
    val pixels = with(LocalDensity.current) { size.roundToPx() }
    var image by remember(url) { mutableStateOf(url?.let { AvatarCache.get(it) }) }
    LaunchedEffect(url, loader, pixels) {
        if (url == null || loader == null || image != null) return@LaunchedEffect
        val bytes = runCatching { loader.avatar(url, pixels) }.getOrNull() ?: return@LaunchedEffect
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() ?: return@LaunchedEffect
        AvatarCache.put(url, bitmap)
        image = bitmap
    }
    return image
}

/** Уже скачанные лица — на время жизни процесса. */
private object AvatarCache {
    private val images = LruCache<String, ImageBitmap>(LIMIT)
    fun get(url: String): ImageBitmap? = images.get(url)
    fun put(url: String, image: ImageBitmap) {
        images.put(url, image)
    }

    private const val LIMIT = 256
}
