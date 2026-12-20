package com.streammydrone.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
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
import org.json.JSONObject

/** How often a live video's comments are read while the pilot looks at the screen. */
private const val COMMENT_POLL_MS = 4_000L

/** After Facebook says "too many calls", wait this long before asking again. */
private const val COMMENT_RATE_BACKOFF_MS = 60_000L

/** Comments kept per live video; the pilot can scroll back through them. */
private const val COMMENTS_KEPT = 100

/**
 * The comments action of instagram-api.js, oldest first. Ids get an "instagram:" prefix so they
 * never meet a Facebook comment's id in the shared list.
 */
internal fun instagramComments(result: JSONObject): List<LiveComment> {
    val items = result.optJSONArray("comments") ?: return emptyList()
    return (0 until items.length()).mapNotNull { index ->
        val item = items.optJSONObject(index) ?: return@mapNotNull null
        val id = item.optString("id").takeIf { it.isNotBlank() && it.length <= 120 } ?: return@mapNotNull null
        val message = item.optString("message").trim().take(FACEBOOK_COMMENT_MAX_CHARS).takeIf(String::isNotEmpty) ?: return@mapNotNull null
        val name = if (item.isNull("name")) null else item.optString("name").trim().takeIf(String::isNotEmpty)
        LiveComment("instagram:$id", name, message, item.optLong("at", 0L).coerceAtLeast(0L))
    }.sortedBy { it.at }
}

/** Height of the comment list over the picture: about four short comments, the rest scroll. */
private val COMMENTS_MAX_HEIGHT = 190.dp

/**
 * Viewers' comments on one connected profile's Facebook live video, for the pilot's screen only.
 * The broadcast itself is never touched: the video goes to the platforms as it came from DJI Fly.
 */
@Stable
internal class FacebookCommentsView(
    val profileId: String,
    /**
     * A live video on the user's own profile. Facebook counts its comments but never returns them
     * to an app (checked 2026-12-20: total_count 2, data empty), so the app does not ask.
     */
    val profileTarget: Boolean,
) {
    var comments by mutableStateOf<List<LiveComment>>(emptyList())
    /** Set when Facebook refuses to share the comments, so the pilot is not left waiting for them. */
    var unavailable by mutableStateOf(false)

    /** Adds what Facebook returned, oldest first, without repeating comments already shown. */
    fun merge(latest: List<LiveComment>) {
        comments = mergeComments(comments, latest)
    }
}

internal fun mergeComments(current: List<LiveComment>, latest: List<LiveComment>): List<LiveComment> {
    val known = current.mapTo(mutableSetOf(), LiveComment::id)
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
    val view = remember(profile.id, connection) { FacebookCommentsView(profile.id, profileTarget = !connection.page) }
    LaunchedEffect(view, lifecycle, enabled) {
        if (!enabled || view.profileTarget) return@LaunchedEffect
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
 * Viewers' comments over the picture, newest at the bottom like a chat. Each sits on a
 * see-through dark strip so white letters stay readable on sky and snow. The list follows new
 * comments; once the pilot scrolls back it stays put and an arrow brings it down again.
 */
@Composable
internal fun LiveCommentsOverlay(comments: List<LiveComment>, note: String?, modifier: Modifier = Modifier) {
    if (comments.isEmpty() && note == null) return
    val shadow = Shadow(color = Color.Black.copy(alpha = 0.85f), offset = Offset(0f, 1.5f), blurRadius = 6f)
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // Following the newest comment until the pilot scrolls back; scrolling to the end follows again.
    // Only the pilot's own drag decides it, not the list's own scrolling to a new comment.
    var follow by remember { mutableStateOf(true) }
    var dragged by remember { mutableStateOf(false) }
    LaunchedEffect(list) {
        list.interactionSource.interactions.collect { if (it is DragInteraction.Start) dragged = true }
    }
    LaunchedEffect(list.isScrollInProgress) {
        if (!list.isScrollInProgress && dragged) {
            dragged = false
            follow = !list.canScrollForward
        }
    }
    val lastId = comments.lastOrNull()?.id
    LaunchedEffect(lastId) {
        if (lastId != null && follow) list.animateScrollToItem(comments.lastIndex)
    }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        note?.let {
            Text(it, style = TextStyle(color = Color.White.copy(alpha = 0.75f), fontSize = 13.sp, lineHeight = 18.sp, shadow = shadow))
        }
        if (comments.isNotEmpty()) {
            Box {
                LazyColumn(
                    state = list,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = COMMENTS_MAX_HEIGHT),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(comments, key = { it.id }) { comment ->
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
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }
                if (!follow && list.canScrollForward) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp)
                            .size(32.dp)
                            .background(Color.Black.copy(alpha = 0.6f), CircleShape)
                            .clickable {
                                follow = true
                                scope.launch { list.animateScrollToItem(comments.lastIndex) }
                            }
                            .padding(4.dp),
                    )
                }
            }
        }
    }
}
