package com.raspify.player.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AllInclusive
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.raspify.player.R
import com.raspify.player.ui.navigation.LocalAppContainer

/**
 * The "Casuale continuo" chip of Now Playing.
 *
 * A small pill in the accent color, visible (with a short fade and scale) only while `PlaybackUiState.endlessShuffle`
 * is true. Tapping it calls `PlayerConnection.stopEndlessShuffle()`: the current queue stays, endless mode ends and
 * the chip goes away once the service confirms. It reads the player from `LocalAppContainer` itself.
 *
 * @param modifier extra modifiers (placement only: the chip sizes itself).
 */
@Composable
fun EndlessShuffleChip(modifier: Modifier = Modifier) {
    val player = LocalAppContainer.current.player
    val state by player.state.collectAsStateWithLifecycle()

    AnimatedVisibility(
        visible = state.endlessShuffle,
        modifier = modifier,
        enter = fadeIn() + scaleIn(initialScale = 0.85f),
        exit = fadeOut() + scaleOut(targetScale = 0.85f),
        label = "endlessShuffleChip",
    ) {
        val description = stringResource(R.string.endless_chip_stop_description)
        Surface(
            onClick = { player.stopEndlessShuffle() },
            modifier = Modifier.semantics { contentDescription = description },
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Row(
                modifier = Modifier.padding(start = 12.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.AllInclusive,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.endless_chip),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                )
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}
