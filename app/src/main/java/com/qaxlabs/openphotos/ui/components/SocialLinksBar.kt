package com.qaxlabs.openphotos.ui.components

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AlternateEmail
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Tag
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

private data class SocialProfile(
    val label: String,
    val url: String,
    val icon: ImageVector,
    val accent: Color,
)

private val QaxLabsProfiles = listOf(
    SocialProfile(
        label = "YouTube",
        url = "https://www.youtube.com/@Qaxlabs",
        icon = Icons.Filled.PlayArrow,
        accent = Color(0xFFFF3D3D),
    ),
    SocialProfile(
        label = "Instagram",
        url = "https://www.instagram.com/qaxlabs/",
        icon = Icons.Filled.PhotoCamera,
        accent = Color(0xFFE1306C),
    ),
    SocialProfile(
        label = "X",
        url = "https://x.com/QaxLabs",
        icon = Icons.Filled.Tag,
        accent = Color(0xFF94A3B8),
    ),
    SocialProfile(
        label = "Threads",
        url = "https://www.threads.com/@qaxlabs",
        icon = Icons.Filled.AlternateEmail,
        accent = Color(0xFF38BDF8),
    ),
    SocialProfile(
        label = "GitHub",
        url = "https://github.com/Yadavallitejas/OpenPhotos/",
        icon = Icons.Filled.Code,
        accent = Color(0xFF60A5FA),
    ),
)

/**
 * Compact interactive "Follow Qax Labs" chip bar for onboarding and About screens.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SocialLinksBar(
    title: String = "Follow Qax Labs",
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.Medium,
        )

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            QaxLabsProfiles.forEach { profile ->
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(profile.url))
                                )
                            }
                        },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    ) {
                        Icon(
                            imageVector = profile.icon,
                            contentDescription = profile.label,
                            tint = profile.accent,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = profile.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}
