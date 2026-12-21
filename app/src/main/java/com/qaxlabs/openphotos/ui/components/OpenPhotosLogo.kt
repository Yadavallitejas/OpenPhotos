package com.qaxlabs.openphotos.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.qaxlabs.openphotos.R

/**
 * Pure transparent-background OpenPhotos 'P' mountain-and-sun emblem.
 */
@Composable
fun OpenPhotosMark(
    size: Dp = 28.dp,
    modifier: Modifier = Modifier,
) {
    Image(
        painter = painterResource(R.drawable.ic_brand_mark),
        contentDescription = "OpenPhotos Logo",
        contentScale = ContentScale.Fit,
        modifier = modifier.size(size),
    )
}

/**
 * Clean cloud-framed OpenPhotos emblem (for splash, login, and about surfaces).
 */
@Composable
fun OpenPhotosCloudBadge(
    size: Dp = 84.dp,
    modifier: Modifier = Modifier,
) {
    Image(
        painter = painterResource(R.drawable.ic_brand_cloud_badge),
        contentDescription = "OpenPhotos",
        contentScale = ContentScale.Fit,
        modifier = modifier.size(size),
    )
}

/**
 * Branded "OpenPhotos" wordmark: weighted "Open" + crisp lighter "Photos".
 */
@Composable
fun OpenPhotosWordmark(
    style: TextStyle = MaterialTheme.typography.titleLarge,
    modifier: Modifier = Modifier,
) {
    Text(
        text = buildAnnotatedString {
            withStyle(
                SpanStyle(
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            ) {
                append("Open")
            }
            withStyle(
                SpanStyle(
                    fontWeight = FontWeight.Normal,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            ) {
                append("Photos")
            }
        },
        style = style,
        modifier = modifier,
    )
}

/**
 * Compact horizontal lockup for TopAppBar, sheets, and settings headers.
 */
@Composable
fun OpenPhotosTopBarBrand(
    markSize: Dp = 28.dp,
    wordmarkStyle: TextStyle = MaterialTheme.typography.titleLarge,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier,
    ) {
        OpenPhotosMark(size = markSize)
        Spacer(Modifier.width(8.dp))
        OpenPhotosWordmark(style = wordmarkStyle)
    }
}

/**
 * Centered hero branding lockup for Splash and onboarding screens.
 */
@Composable
fun OpenPhotosHeroBrand(
    badgeSize: Dp = 92.dp,
    subtitle: String? = "Private Telegram Cloud Vault",
    modifier: Modifier = Modifier,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier,
    ) {
        OpenPhotosCloudBadge(size = badgeSize)
        Spacer(Modifier.height(10.dp))
        OpenPhotosWordmark(style = MaterialTheme.typography.headlineMedium)
        if (!subtitle.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
