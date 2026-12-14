package com.streammydrone.app

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** How often a live video's comments are read while the pilot looks at the screen. */
private const val COMMENT_POLL_MS = 4_000L

/** After Facebook says "too many calls", wait this long before asking again. */
private const val COMMENT_RATE_BACKOFF_MS = 60_000L

/** Comments kept per live video; only the newest few are drawn. */
private const val COMMENTS_KEPT = 50

/** Comments drawn over the picture at once. */
internal const val COMMENTS_SHOWN = 4

/**
 * Viewers' comments on one connected profile's Facebook live video, for the pilot's screen only.
 * The broadcast itself is never touched: the video goes to the platforms as it came from DJI Fly.
 */
@Stable
internal class FacebookCommentsView(val profileId: String) {
    var comments by mutableStateOf<List<FacebookComment>>(emptyList())
    /** Set when Facebook refuses to share the comments, so the pilot is not left waiting for them. */
    var unavailable by mutableStateOf(false)

    /** Adds what Facebook returned, oldest first, without repeating comments already shown. */
    fun merge(latest: List<FacebookComment>) {
        comments = mergeComments(comments, latest)
    }
}

internal fun mergeComments(current: List<FacebookComment>, latest: List<FacebookComment>): List<FacebookComment> {
    val known = current.mapTo(mutableSetOf(), FacebookComment::id)
    val added = latest.filter { it.id !in known }
    return if (added.isEmpty()) current else (current + added).takeLast(COMMENTS_KEPT)
}

/**
 * Reads the comments of this profile's current live video every few seconds while the app is on
 * screen. Nothing is read when [enabled] is false, so hiding the comments also stops the calls.
 */
@Composable
internal fun rememberFacebookComments(profile: DestinationProfile, connection: FacebookConnection, enabled: Boolean): FacebookCommentsView {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current
    val view = remember(profile.id, connection) { FacebookCommentsView(profile.id) }
    LaunchedEffect(view, lifecycle, enabled) {
        if (!enabled) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val api = FacebookApi(GraphFacebookTransport())
            var token: String? = null
            var liveVideoId: String? = null
            while (true) {
                var wait = COMMENT_POLL_MS
                try {
                    val latest = withContext(Dispatchers.IO) {
                        val session = FacebookSessionStore(context).load().firstOrNull { it.profileId == profile.id }
                        if (session == null || session.userId != connection.userId || session.targetId != connection.targetId) {
                            null
                        } else {
                            val current = token ?: api.targetToken(connection.targetId, connection.page,
                                facebookUserToken(context, connection.userId, connection.page)).also { token = it }
                            session.liveVideoId to api.comments(session.liveVideoId, current)
                        }
                    }
                    if (latest != null) {
                        val (videoId, comments) = latest
                        // A new broadcast on the same profile starts with an empty list.
                        if (videoId != liveVideoId) {
                            liveVideoId = videoId
                            view.comments = emptyList()
                        }
                        view.merge(comments)
                    }
                    view.unavailable = false
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    token = null
                    when ((failure as? FacebookLiveException)?.failure) {
                        // Facebook will not share comments with this login: asking again changes nothing.
                        FacebookFailure.AUTH -> {
                            view.unavailable = true
                            break
                        }
                        FacebookFailure.RATE -> wait = COMMENT_RATE_BACKOFF_MS
                        else -> Unit
                    }
                }
                delay(wait)
            }
        }
    }
    return view
}

/**
 * The newest comments straight over the picture: no card behind them, only a shadow under the
 * letters so they stay readable on sky and on grass alike. Newest at the bottom, like a chat.
 */
@Composable
internal fun LiveCommentsOverlay(comments: List<FacebookComment>, note: String?, modifier: Modifier = Modifier) {
    if (comments.isEmpty() && note == null) return
    val shadow = Shadow(color = Color.Black.copy(alpha = 0.85f), offset = Offset(0f, 1.5f), blurRadius = 6f)
    Column(
        modifier = modifier
            .widthIn(max = 360.dp)
            .animateContentSize(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        note?.let {
            Text(it, style = TextStyle(color = Color.White.copy(alpha = 0.75f), fontSize = 13.sp, lineHeight = 18.sp, shadow = shadow))
        }
        comments.takeLast(COMMENTS_SHOWN).forEach { comment ->
            key(comment.id) {
                Text(
                    text = buildAnnotatedString {
                        comment.name?.let { name ->
                            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = Color.White.copy(alpha = 0.75f))) { append(name) }
                            append("  ")
                        }
                        append(comment.message)
                    },
                    style = TextStyle(color = Color.White, fontSize = 15.sp, lineHeight = 20.sp, shadow = shadow),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
