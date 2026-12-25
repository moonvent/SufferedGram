package dev.tgclient.messages

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.tgclient.R

/** Opens the profile of whoever wrote a message. One's own name leads nowhere. */
@Immutable
internal class AuthorProfiles(private val myId: Long, private val open: (SenderKey) -> Unit) {
    fun action(author: SenderKey?): (() -> Unit)? =
        if (author == null || author.user && author.id == myId) null else { { open(author) } }
}

internal val LocalAuthorProfiles = staticCompositionLocalOf<AuthorProfiles?> { null }

/** Makes a name or an avatar open the profile of [author]. A long press still does what it does around it. */
@Composable
internal fun Modifier.opensProfile(
    author: SenderKey?, shape: Shape = RoundedCornerShape(4.dp), onLongClick: (() -> Unit)? = null
): Modifier {
    val open = LocalAuthorProfiles.current?.action(author) ?: return this
    return clip(shape).combinedClickable(
        onClickLabel = stringResource(R.string.profile_open), role = Role.Button, onLongClick = onLongClick, onClick = open
    )
}

/**
 * Keeps touches beside [content] from counting as touches on it. Compose widens small targets to 48 dp, and a name above
 * a line that leads elsewhere would take that line's taps.
 */
@Composable
internal fun ExactTouchTarget(content: @Composable () -> Unit) {
    val usual = LocalViewConfiguration.current
    val exact = remember(usual) {
        object : ViewConfiguration by usual {
            override val minimumTouchTargetSize = DpSize.Zero
        }
    }
    CompositionLocalProvider(LocalViewConfiguration provides exact, content = content)
}
