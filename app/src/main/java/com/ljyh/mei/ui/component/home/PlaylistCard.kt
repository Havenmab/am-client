package com.ljyh.mei.ui.component.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.request.ImageRequest
import coil3.size.Size
import com.kyant.capsule.ContinuousRoundedRectangle
import com.ljyh.mei.constants.LikedPlaylistStarSize
import com.ljyh.mei.constants.PlaylistCardSize
import com.ljyh.mei.ui.component.item.AlternateVersionSubtitle
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.icons.SfSymbol
import com.ljyh.mei.utils.largeImage

private val PlaylistCardShape = ContinuousRoundedRectangle(6.dp)
private val PlaylistCardTextShadow = Shadow(
    color = Color.Black.copy(alpha = 0.7f),
    offset = Offset(2f, 2f),
    blurRadius = 4f,
)

@Composable
fun PlaylistCard(
    id: String,
    title: String,
    coverImg: String,
    subTitle: List<String>? = null,
    extInfo: String? = null,
    imageSize: Boolean = true,
    cardSize: Dp = PlaylistCardSize,
    titleMaxLines: Int = 1,
    secondaryTitle: String? = null,
    showAlternateVersion: Boolean = false,
    onAlternateVersionClick: (() -> Unit)? = null,
    onClick: () -> Unit
) {
    val textShadow = PlaylistCardTextShadow

    Column(
        modifier = Modifier
            .width(cardSize)
            .clickable(
                interactionSource = null,
                indication = null,
                onClick = onClick,
            )
    ) {
        Box(
            modifier = Modifier
                .size(cardSize)
                // Cache the static squircle-clipped artwork + border tile in a GPU layer to avoid
                // per-frame SW path mask texture uploads during scrolling and nav transitions.
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .homeArtworkBorder(PlaylistCardShape)
        ) {
            HomeCoverImage(
                model = coverImg.takeIf(String::isNotBlank)?.let { if (imageSize) it.largeImage() else it },
                modifier = Modifier
                    .matchParentSize()
                    .clip(PlaylistCardShape),
            )

            // 底部左侧副标题 (如果有)
            if (subTitle != null) {
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp)
                ) {
                    subTitle.forEach { t ->
                        Text(
                            text = t,
                            fontSize = 11.sp,
                            color = Color.White,
                            fontWeight = FontWeight.Medium,
                            style = LocalTextStyle.current.copy(lineHeight = TextUnit.Unspecified, shadow = textShadow)
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        // 标题
        Text(
            text = title,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = titleMaxLines,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.fillMaxWidth()
        )
        if (showAlternateVersion || !secondaryTitle.isNullOrBlank()) {
            val subtitleColor = MaterialTheme.colorScheme.onSurfaceVariant
            AlternateVersionSubtitle(
                showBadge = showAlternateVersion,
                color = subtitleColor,
                onBadgeClick = onAlternateVersionClick,
            ) {
                if (!secondaryTitle.isNullOrBlank()) {
                    Text(
                        text = secondaryTitle,
                        overflow = TextOverflow.Ellipsis,
                        color = subtitleColor,
                        maxLines = 1,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        if (extInfo != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Filled.Headset,
                    contentDescription = null,
                    modifier = Modifier.size(12.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(2.dp))
                Text(
                    text = extInfo,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = LocalTextStyle.current.copy(lineHeight = TextUnit.Unspecified),
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
internal fun Modifier.homeArtworkBorder(shape: Shape): Modifier = border(
    width = 0.5.dp,
    color = Color(0xFF8E8E93).copy(alpha = if (LocalGlassColors.current.isDark) 0.30f else 0.10f),
    shape = shape,
)

@Composable
internal fun LikedPlaylistArtwork(
    artworkUrl: String?,
    modifier: Modifier = Modifier,
    iconSize: Dp = LikedPlaylistStarSize,
    useOriginalSize: Boolean = false,
) {
    val url = artworkUrl?.takeIf(String::isNotBlank)
    val model = if (useOriginalSize && url != null) {
        val context = LocalContext.current
        remember(context, url) { ImageRequest.Builder(context).data(url).size(Size.ORIGINAL).build() }
    } else url
    Box(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            model = model,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.matchParentSize(),
        )
        SfIcon("star.fill", null, tint = Color.White.copy(alpha = 0.8f), size = iconSize)
    }
}

/** Keeps the cover's geometry and placeholder stable during loading and failures. */
@Composable
internal fun HomeCoverImage(
    model: Any?,
    modifier: Modifier = Modifier,
    placeholder: @Composable (Modifier) -> Unit = { iconModifier ->
        SfIcon(
            symbol = SfSymbol.MusicNote,
            contentDescription = null,
            modifier = iconModifier,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
            size = 32.dp,
        )
    },
    onLoading: ((AsyncImagePainter.State.Loading) -> Unit)? = null,
    onSuccess: ((AsyncImagePainter.State.Success) -> Unit)? = null,
    onError: ((AsyncImagePainter.State.Error) -> Unit)? = null,
) {
    var hasImage by remember(model) { mutableStateOf(false) }
    Box(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        // Toggle placeholder visibility in draw phase so cached artwork loads never recompose
        // or detach/attach SfIcon mid-scroll.
        placeholder(Modifier.drawWithContent { if (!hasImage) drawContent() })
        AsyncImage(
            model = model,
            contentDescription = null,
            modifier = Modifier.matchParentSize(),
            contentScale = ContentScale.Crop,
            onLoading = { state ->
                hasImage = false
                onLoading?.invoke(state)
            },
            onSuccess = { state ->
                hasImage = true
                onSuccess?.invoke(state)
            },
            onError = { state ->
                hasImage = false
                onError?.invoke(state)
            },
        )
    }
}
