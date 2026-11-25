package com.raspify.player.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * Raspify shapes. Covers and cards use [Shapes.small] (12dp, small thumbnails), [Shapes.medium]
 * (14dp, grid cards) and [Shapes.large] (16dp, big artwork); sheets and dialogs use
 * [Shapes.extraLarge].
 */
internal val RaspifyShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(28.dp),
)
