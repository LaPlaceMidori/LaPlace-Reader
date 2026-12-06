package com.laplacereader.android.ui.bookshelf

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.laplacereader.android.designsystem.BookCoverThumbnail
import com.laplacereader.android.designsystem.LaPlaceListRow
import com.laplacereader.android.designsystem.LaPlaceProgressBar
import com.laplacereader.android.designsystem.LaPlaceRadius
import com.laplacereader.android.designsystem.LaPlaceSpacing
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.android.designsystem.tabular
import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.model.Book
import com.laplacereader.core.model.BookGroup
import com.laplacereader.core.model.BookshelfFolderStyle

/**
 * Single emphasized tonal hero card on the Bookshelf for resuming the most recently read book.
 * Tapping either the card or the primary play button opens the reader directly.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ContinueReadingHeroCard(
    book: Book,
    storage: AppStoragePaths,
    onContinue: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null
) {
    val tokens = LocalLaPlaceTokens.current
    val cardShape = RoundedCornerShape(24.dp)
    val containerColor = if (tokens.isEInk) {
        tokens.surfaceCanvas
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    val border = if (tokens.isEInk) {
        BorderStroke(1.25.dp, tokens.hairline)
    } else {
        null
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .combinedClickable(
                onClick = onContinue,
                onLongClick = onLongClick
            ),
        shape = cardShape,
        color = containerColor,
        contentColor = tokens.textPrimary,
        border = border,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BookCoverThumbnail(
                book = book,
                storage = storage,
                aspectRatio = 0.70f,
                cornerRadius = 6.dp,
                showTitleOnDefault = true,
                showAuthorOnDefault = false,
                showFormatBadge = false,
                modifier = Modifier.width(60.dp)
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = book.title.ifBlank { "无标题" },
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 17.sp,
                        lineHeight = 24.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = tokens.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = book.author.trim().ifEmpty { "未知作者" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(12.dp))
                LaPlaceProgressBar(
                    progress = book.clampedReadingPercentage.toFloat(),
                    height = 4.dp,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                )
            }

            Surface(
                onClick = onContinue,
                shape = RoundedCornerShape(18.dp),
                color = tokens.accent,
                contentColor = tokens.onAccent,
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
                modifier = Modifier.size(56.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "继续阅读",
                        modifier = Modifier.size(28.dp)
                    )
                }
            }
        }
    }
}

/**
 * Minimalist v2 Bookshelf grid cell:
 * tactile paper cover (zero format stickers), single-line ellipsized title, and ultra-thin progress bar.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BookGridCard(
    book: Book,
    storage: AppStoragePaths,
    isSelectionMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    coverAspectRatio: Float = 0.70f,
    showTitleOnDefaultCover: Boolean = true,
    showAuthorOnDefaultCover: Boolean = false
) {
    val tokens = LocalLaPlaceTokens.current
    val coverScale by animateFloatAsState(
        targetValue = if (isSelectionMode && isSelected) 0.90f else 1f,
        animationSpec = if (tokens.reduceMotion) snap() else tween(durationMillis = 160),
        label = "gridCoverScale"
    )
    val showProgress = book.clampedReadingPercentage > 0.001 && !book.isFinished

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(LaPlaceRadius.Cover))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            BookCoverThumbnail(
                book = book,
                storage = storage,
                aspectRatio = coverAspectRatio,
                cornerRadius = LaPlaceRadius.Cover,
                showTitleOnDefault = showTitleOnDefaultCover,
                showAuthorOnDefault = showAuthorOnDefaultCover,
                showFormatBadge = false,
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        scaleX = coverScale
                        scaleY = coverScale
                    }
            )

            if (isSelectionMode) {
                SelectionCheckIndicator(
                    selected = isSelected,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = book.title.ifBlank { "无标题" },
            style = MaterialTheme.typography.titleSmall,
            color = tokens.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        if (showProgress) {
            Spacer(modifier = Modifier.height(6.dp))
            LaPlaceProgressBar(
                progress = book.clampedReadingPercentage.toFloat(),
                height = 3.dp,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
            )
        }
    }
}

/**
 * Clean borderless native Android 15 Bookshelf list row:
 * compact tactile cover, title, author, and quiet half-width progress bar.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BookListRow(
    book: Book,
    storage: AppStoragePaths,
    isSelectionMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val showProgress = book.clampedReadingPercentage > 0.001 && !book.isFinished
    val rowBg = when {
        isSelectionMode && isSelected && tokens.isEInk -> tokens.accentSoftFill
        isSelectionMode && isSelected -> tokens.accentContainer.copy(alpha = 0.45f)
        else -> Color.Transparent
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 96.dp)
            .background(rowBg)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        if (isSelectionMode) {
            SelectionCheckIndicator(selected = isSelected)
        }

        BookCoverThumbnail(
            book = book,
            storage = storage,
            aspectRatio = 0.70f,
            cornerRadius = 6.dp,
            showTitleOnDefault = true,
            showAuthorOnDefault = false,
            showFormatBadge = false,
            modifier = Modifier.width(52.dp)
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = book.title.ifBlank { "无标题" },
                style = MaterialTheme.typography.titleMedium,
                color = tokens.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = book.author.trim().ifEmpty { "未知作者" },
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (showProgress) {
                Spacer(modifier = Modifier.height(10.dp))
                LaPlaceProgressBar(
                    progress = book.clampedReadingPercentage.toFloat(),
                    height = 3.dp,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier.fillMaxWidth(0.50f)
                )
            }
        }
    }
}

/**
 * Clean v2 group folder card supporting both [BookshelfFolderStyle.STACKED] and
 * [BookshelfFolderStyle.GRID_2X2] previews without badge clutter.
 * Long-press triggers the folder actions sheet.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FolderCard(
    group: BookGroup,
    booksInGroup: List<Book>,
    storage: AppStoragePaths,
    folderStyle: BookshelfFolderStyle,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    coverAspectRatio: Float = 0.70f
) {
    val tokens = LocalLaPlaceTokens.current
    val previewShape = RoundedCornerShape(12.dp)
    val previewBg = if (tokens.isEInk) {
        tokens.surfaceCanvas
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(LaPlaceRadius.Cover))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(coverAspectRatio.coerceIn(0.62f, 0.85f))
                .clip(previewShape)
                .background(previewBg)
                .then(
                    if (tokens.isEInk) {
                        Modifier.border(1.25.dp, tokens.hairline, previewShape)
                    } else {
                        Modifier
                    }
                )
        ) {
            if (booksInGroup.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FolderOpen,
                        contentDescription = null,
                        tint = tokens.textTertiary,
                        modifier = Modifier.size(32.dp)
                    )
                }
            } else {
                when (folderStyle) {
                    BookshelfFolderStyle.GRID_2X2 -> {
                        FolderGrid2x2Preview(
                            books = booksInGroup.take(4),
                            storage = storage,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(8.dp)
                        )
                    }
                    BookshelfFolderStyle.STACKED -> {
                        FolderStackedPreview(
                            books = booksInGroup.take(3),
                            storage = storage,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(10.dp)
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = group.name.ifBlank { "未命名" },
            style = MaterialTheme.typography.titleSmall,
            color = tokens.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Native borderless list row representing a book group in Bookshelf list view.
 */
@Composable
fun FolderListRow(
    group: BookGroup,
    bookCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    LaPlaceListRow(
        title = group.name.ifBlank { "未命名" },
        modifier = modifier,
        leading = {
            Icon(
                imageVector = Icons.Outlined.Folder,
                contentDescription = null,
                tint = tokens.textSecondary,
                modifier = Modifier.size(24.dp)
            )
        },
        trailing = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.xs)
            ) {
                Text(
                    text = "$bookCount",
                    style = MaterialTheme.typography.bodyMedium.tabular(),
                    color = tokens.textSecondary
                )
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = tokens.textSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
        },
        onClick = onClick
    )
}

@Composable
private fun FolderGrid2x2Preview(
    books: List<Book>,
    storage: AppStoragePaths,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        for (row in 0 until 2) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                for (col in 0 until 2) {
                    val item = books.getOrNull(row * 2 + col)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentAlignment = Alignment.Center
                    ) {
                        if (item != null) {
                            BookCoverThumbnail(
                                book = item,
                                storage = storage,
                                aspectRatio = 0.72f,
                                cornerRadius = 4.dp,
                                showTitleOnDefault = true,
                                showAuthorOnDefault = false,
                                showFormatBadge = false,
                                maxDecodeWidthPx = 200,
                                modifier = Modifier.fillMaxHeight()
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .aspectRatio(0.72f)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(
                                        if (tokens.isEInk) {
                                            tokens.surfaceCanvas
                                        } else {
                                            MaterialTheme.colorScheme.surfaceContainerHigh
                                        }
                                    )
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderStackedPreview(
    books: List<Book>,
    storage: AppStoragePaths,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        val count = books.size
        for (depth in (count - 1) downTo 0) {
            val book = books[depth]
            val offsetX = when (depth) {
                2 -> 10.dp
                1 -> 5.dp
                else -> (-3).dp
            }
            val offsetY = when (depth) {
                2 -> (-5).dp
                1 -> (-2).dp
                else -> 3.dp
            }
            val rotation = if (tokens.isEInk) {
                0f
            } else {
                when (depth) {
                    2 -> 6f
                    1 -> 3f
                    else -> (-1.5f)
                }
            }
            val heightFraction = when (depth) {
                2 -> 0.76f
                1 -> 0.82f
                else -> 0.88f
            }

            BookCoverThumbnail(
                book = book,
                storage = storage,
                aspectRatio = 0.70f,
                cornerRadius = 6.dp,
                showTitleOnDefault = depth == 0,
                showAuthorOnDefault = false,
                showFormatBadge = false,
                maxDecodeWidthPx = 240,
                modifier = Modifier
                    .fillMaxHeight(heightFraction)
                    .offset(x = offsetX, y = offsetY)
                    .rotate(rotation)
            )
        }
    }
}

/**
 * Circular multi-select checkmark badge matching the v2 Bookshelf select prototype.
 */
@Composable
fun SelectionCheckIndicator(
    selected: Boolean,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val bgColor = when {
        selected -> tokens.accent
        tokens.isEInk -> tokens.surfaceCanvas
        else -> Color.Black.copy(alpha = 0.24f)
    }
    val borderColor = when {
        selected && tokens.isEInk -> tokens.surfaceCanvas
        selected -> tokens.accent
        tokens.isEInk -> tokens.hairline
        else -> Color.White
    }

    Box(
        modifier = modifier
            .size(24.dp)
            .clip(CircleShape)
            .background(bgColor)
            .border(width = 2.dp, color = borderColor, shape = CircleShape)
            .then(
                if (selected && tokens.isEInk) {
                    Modifier.border(width = 1.dp, color = tokens.hairline, shape = CircleShape)
                } else {
                    Modifier
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = "已选",
                tint = tokens.onAccent,
                modifier = Modifier.size(15.dp)
            )
        }
    }
}
