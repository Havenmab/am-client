package com.ljyh.mei.ui.component.playlist

import androidx.compose.animation.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.github.neoruaa.glasmio.core.LocalGlassColors
import com.ljyh.mei.ui.local.LocalColorfulPageBackgrounds
import com.ljyh.mei.utils.color.ColorExtractionUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs

data class CoverBackground(
    val color: Color,
    val endColor: Color,
    val brush: Brush,
    val seedColor: Color? = null,
)

private const val MIN_TEXT_CONTRAST = 4.5f

/**
 * The source's own background colour, moved along its own hue only as far as the page's text needs to
 * stay readable: the page's text colour comes from the theme, which does not follow a cover.
 */
internal fun readableBackground(color: Color, isDark: Boolean): Color {
    var candidate = color.copy(alpha = 1f)
    repeat(24) {
        val textLuminance = if (isDark) 1f else 0f
        val backgroundLuminance = candidate.luminance()
        val contrast = (maxOf(textLuminance, backgroundLuminance) + 0.05f) /
            (minOf(textLuminance, backgroundLuminance) + 0.05f)
        if (contrast >= MIN_TEXT_CONTRAST) return candidate
        candidate = if (isDark) {
            Color(candidate.red * 0.9f, candidate.green * 0.9f, candidate.blue * 0.9f, 1f)
        } else {
            Color(
                candidate.red + (1f - candidate.red) * 0.1f,
                candidate.green + (1f - candidate.green) * 0.1f,
                candidate.blue + (1f - candidate.blue) * 0.1f,
                1f,
            )
        }
    }
    return candidate
}

@Composable
fun rememberCoverBackground(
    coverUrl: String,
    getCachedColor: (String) -> Color?,
    getOrExtractColor: suspend (String) -> Color,
    ownerKey: Any? = Unit,
    /** The colour a moving cover shows at its bottom edge; it wins over the still cover's own colour. */
    motionColor: Color? = null,
): CoverBackground {
    val colors = LocalGlassColors.current
    val colorfulBackgrounds = LocalColorfulPageBackgrounds.current
    if (!colorfulBackgrounds) {
        return remember(colors.groupedBackground) {
            CoverBackground(
                color = colors.groupedBackground,
                endColor = colors.groupedBackground,
                brush = Brush.verticalGradient(listOf(colors.groupedBackground, colors.groupedBackground)),
            )
        }
    }
    val currentGetCachedColor by rememberUpdatedState(getCachedColor)
    val currentGetOrExtractColor by rememberUpdatedState(getOrExtractColor)
    var coverColor by remember(ownerKey, coverUrl) {
        mutableStateOf(currentGetCachedColor(coverUrl)?.takeUnless { it == Color.Black })
    }
    LaunchedEffect(ownerKey, coverUrl) {
        if (coverUrl.isBlank()) return@LaunchedEffect
        try {
            coverColor = currentGetOrExtractColor(coverUrl).takeUnless { it == Color.Black }
        } catch (cause: CancellationException) {
            throw cause
        } catch (_: Exception) {
            // Keep the cached seed or the regular page background if extraction fails.
        }
    }
    val seedColor = motionColor ?: coverColor
    // A moving cover's colour is the source's own and is used as it is, top to bottom. A still cover's
    // colour is only a seed the page background is derived from.
    val targetBackground = remember(seedColor, motionColor, colors.isDark, colors.groupedBackground) {
        when {
            seedColor == null -> colors.groupedBackground
            motionColor != null -> readableBackground(motionColor, colors.isDark)
            else -> ColorExtractionUtils.detailBackgroundColor(seedColor, colors.isDark)
        }
    }
    val targetBackgroundEnd = remember(targetBackground, seedColor, motionColor) {
        when {
            seedColor == null || motionColor != null -> targetBackground
            else -> ColorExtractionUtils.detailBackgroundEndColor(targetBackground)
        }
    }
    // Animate cached seeds from the neutral surface too; reset on theme changes.
    val backgroundAnimation = remember(ownerKey, coverUrl, colors.isDark) {
        Animatable(colors.groupedBackground)
    }
    val backgroundEndAnimation = remember(ownerKey, coverUrl, colors.isDark) {
        Animatable(colors.groupedBackground)
    }
    LaunchedEffect(backgroundAnimation, backgroundEndAnimation, targetBackground, targetBackgroundEnd) {
        coroutineScope {
            launch { backgroundAnimation.animateTo(targetBackground, tween(600)) }
            launch { backgroundEndAnimation.animateTo(targetBackgroundEnd, tween(600)) }
        }
    }
    val pageBackground = backgroundAnimation.value
    val animatedBackgroundEnd = backgroundEndAnimation.value
    // Near black, a single 8-bit channel step can exceed 10% relative luminance.
    val pageBackgroundEnd = if (
        abs(animatedBackgroundEnd.luminance() - pageBackground.luminance()) <=
        pageBackground.luminance() * 0.1f
    ) animatedBackgroundEnd else pageBackground
    val brush = remember(pageBackground, pageBackgroundEnd) {
        Brush.verticalGradient(listOf(pageBackground, pageBackgroundEnd))
    }
    return CoverBackground(pageBackground, pageBackgroundEnd, brush, seedColor)
}

@Composable
fun PlaylistBackground(coverUrl: String?) {
    Box(modifier = Modifier.fillMaxSize()) {
        if (coverUrl != null) {
            AsyncImage(
                model = coverUrl,
                contentDescription = null,
                modifier = Modifier
                    .fillMaxSize()
                    .blur(50.dp)
                    .matchParentSize(),
                contentScale = ContentScale.Crop,
                alpha = 0.6f
            )
            // Gradient Overlay for readability
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.3f),
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
                                MaterialTheme.colorScheme.surface
                            )
                        )
                    )
            )
        }
    }
}
