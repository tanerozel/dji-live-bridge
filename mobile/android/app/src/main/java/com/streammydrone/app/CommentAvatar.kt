package com.streammydrone.app

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI

/** Where YouTube and Instagram keep profile pictures; nothing else is ever loaded. */
private val AVATAR_HOSTS = listOf("ggpht.com", "googleusercontent.com", "cdninstagram.com", "fbcdn.net")
private const val AVATAR_MAX_BYTES = 512 * 1024
private const val AVATAR_PIXELS = 128

private val AVATAR_COLORS = listOf(0xFFE4572E, 0xFF2E86AB, 0xFF8E44AD, 0xFF1E8E5A, 0xFFC2185B, 0xFFB7791F, 0xFF3F51B5, 0xFF00838F).map { Color(it) }

/** Pictures of recent commenters, in memory only. */
private val avatars = LruCache<String, ImageBitmap>(60)

/** A viewer's picture address, or null when it is not an https address of a platform's own servers. */
internal fun commentAvatarUrl(value: String?): String? {
    val url = value?.takeIf { it.isNotBlank() && it.length <= 2_000 } ?: return null
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    val host = uri.host?.lowercase() ?: return null
    return url.takeIf { uri.scheme == "https" && uri.userInfo == null && AVATAR_HOSTS.any { host == it || host.endsWith(".$it") } }
}

/** The letter on a viewer's circle when there is no picture; "@name" gives N. */
internal fun commentInitial(name: String?): String? = name?.firstOrNull(Char::isLetterOrDigit)?.uppercase()

private fun loadAvatar(url: String): ImageBitmap? = try {
    val connection = URI(url).toURL().openConnection() as HttpURLConnection
    try {
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = 10_000
        connection.readTimeout = 10_000
        val bytes = ByteArrayOutputStream()
        if (connection.responseCode == 200) connection.inputStream.use { input ->
            val buffer = ByteArray(8_192)
            while (bytes.size() <= AVATAR_MAX_BYTES) {
                val count = input.read(buffer)
                if (count < 0) break
                bytes.write(buffer, 0, count)
            }
        }
        val data = bytes.toByteArray().takeIf { it.size in 1..AVATAR_MAX_BYTES }
        data?.let {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(it, 0, it.size, options)
            var sample = 1
            while (minOf(options.outWidth, options.outHeight) / (sample * 2) >= AVATAR_PIXELS) sample *= 2
            BitmapFactory.decodeByteArray(it, 0, it.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
        }
    } finally {
        connection.disconnect()
    }
} catch (_: Exception) {
    null
}

/** The viewer's picture, or a coloured circle with their initial until it loads or if there is none. */
@Composable
internal fun CommentAvatar(comment: LiveComment) {
    val url = comment.avatar
    var picture by remember(url) { mutableStateOf(url?.let(avatars::get)) }
    LaunchedEffect(url) {
        if (url != null && picture == null) {
            picture = withContext(Dispatchers.IO) { loadAvatar(url) }?.also { avatars.put(url, it) }
        }
    }
    // The same viewer always gets the same colour.
    val color = AVATAR_COLORS[(comment.name.orEmpty().sumOf { it.code }) % AVATAR_COLORS.size]
    Box(
        modifier = Modifier
            .padding(top = 1.dp)
            .size(34.dp)
            .clip(CircleShape)
            .background(color),
        contentAlignment = Alignment.Center,
    ) {
        val shown = picture
        val initial = commentInitial(comment.name)
        when {
            shown != null -> Image(shown, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            initial != null -> Text(initial, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            else -> Icon(Icons.Rounded.Person, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
        }
    }
}
