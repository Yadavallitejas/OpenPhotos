package com.qaxlabs.openphotos.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private val CardShape = RoundedCornerShape(20.dp)

/**
 * Clean Material 3 tonal card used across Auth, Settings, and Backup sheets.
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = 0.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val bg = MaterialTheme.colorScheme.surfaceContainer
    val border = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding)
            .clip(CardShape)
            .drawBehind { drawRect(color = bg) }
            .border(width = 1.dp, color = border, shape = CardShape)
            .padding(20.dp),
        content = content,
    )
}
