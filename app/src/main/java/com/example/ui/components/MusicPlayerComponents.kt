package com.example.ui.components

import android.graphics.Bitmap
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.MusicPlayerEngine
import com.example.data.MusicPlayerState
import com.example.ui.theme.BrandCyan
import com.example.ui.theme.LocalRcPalette

@Composable
fun MusicWaveBars(
    isPlaying: Boolean,
    barColor: Color = Color(0xFF38BDF8),
    barCount: Int = 5,
    maxHeight: Dp = 14.dp,
    barWidth: Dp = 2.5.dp,
    modifier: Modifier = Modifier
) {
    if (!isPlaying) {
        Row(
            modifier = modifier.height(maxHeight),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            val restRatios = remember(barCount) {
                List(barCount) { idx -> 0.25f + ((idx % 3) * 0.14f) }
            }
            restRatios.forEach { ratio ->
                Box(
                    modifier = Modifier
                        .width(barWidth)
                        .height(maxHeight * ratio)
                        .clip(RoundedCornerShape(50))
                        .background(barColor.copy(alpha = 0.55f))
                )
            }
        }
        return
    }

    val transition = rememberInfiniteTransition(label = "music_wave_bars")
    val barRatios = (0 until barCount).map { idx ->
        val duration = 360 + (idx % 4) * 95
        val targetMin = 0.22f + (idx % 2) * 0.08f
        val targetMax = 0.98f - (idx % 3) * 0.12f
        transition.animateFloat(
            initialValue = if (idx % 2 == 0) targetMin else targetMax,
            targetValue = if (idx % 2 == 0) targetMax else targetMin,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = duration, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "wave_bar_$idx"
        )
    }

    Row(
        modifier = modifier.height(maxHeight),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        barRatios.forEach { ratioState ->
            Box(
                modifier = Modifier
                    .width(barWidth)
                    .height(maxHeight * ratioState.value)
                    .clip(RoundedCornerShape(50))
                    .background(barColor)
            )
        }
    }
}

@Composable
fun MusicTrackThumbnail(
    bitmap: Bitmap?,
    isVideo: Boolean,
    isPlaying: Boolean,
    size: Dp,
    cornerRadius: Dp = 9.dp,
    modifier: Modifier = Modifier
) {
    val imageBitmap = remember(bitmap) { bitmap?.asImageBitmap() }
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = if (isVideo) {
                        listOf(Color(0xFFEC4899), Color(0xFF7C3AED))
                    } else {
                        listOf(Color(0xFF0EA5E9), Color(0xFF6366F1))
                    }
                )
            )
            .border(
                width = if (isPlaying) 1.4.dp else 1.dp,
                color = if (isPlaying) Color(0xFF38BDF8) else Color.White.copy(alpha = 0.25f),
                shape = shape
            ),
        contentAlignment = Alignment.Center
    ) {
        if (imageBitmap != null) {
            Image(
                bitmap = imageBitmap,
                contentDescription = "Music thumbnail",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = Icons.Filled.MusicNote,
                contentDescription = "Music icon",
                tint = Color.White,
                modifier = Modifier.size(size * 0.56f)
            )
        }

        if (isPlaying) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.52f))
                    .padding(vertical = 2.dp),
                contentAlignment = Alignment.Center
            ) {
                MusicWaveBars(
                    isPlaying = true,
                    barColor = Color(0xFF38BDF8),
                    barCount = 4,
                    maxHeight = (size * 0.28f).coerceIn(7.dp, 14.dp),
                    barWidth = 2.dp
                )
            }
        }
    }
}

@Composable
fun HeaderMusicMiniPill(
    musicState: MusicPlayerState,
    thumbnail: Bitmap?,
    onOpenPlayer: () -> Unit,
    onTogglePlay: () -> Unit,
    onNextTrack: () -> Unit,
    onMusicUpClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalRcPalette.current
    val track = musicState.currentTrack

    if (track == null) {
        Surface(
            color = Color(0xFF7C3AED).copy(alpha = if (palette.isDark) 0.24f else 0.12f),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, Color(0xFF8B5CF6).copy(alpha = 0.55f)),
            modifier = modifier
                .minimumInteractiveComponentSize()
                .height(32.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onMusicUpClick)
                .testTag("btn_header_music_up")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.LibraryMusic,
                    contentDescription = "Music Up",
                    tint = if (palette.isDark) Color(0xFFC4B5FD) else Color(0xFF6D28D9),
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = "Music Up",
                    color = palette.primaryText,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
        }
        return
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Surface(
            color = if (musicState.isPlaying) {
                Color(0xFF0EA5E9).copy(alpha = if (palette.isDark) 0.22f else 0.13f)
            } else {
                palette.inputBackground
            },
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(
                width = 1.dp,
                color = if (musicState.isPlaying) Color(0xFF38BDF8).copy(alpha = 0.7f) else palette.inputBorder
            ),
            modifier = Modifier
                .widthIn(max = 128.dp)
                .height(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onOpenPlayer)
                .testTag("header_music_thumbnail_pill")
        ) {
            Row(
                modifier = Modifier.padding(start = 4.dp, end = 6.dp, top = 3.dp, bottom = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                MusicTrackThumbnail(
                    bitmap = thumbnail,
                    isVideo = track.isVideo,
                    isPlaying = musicState.isPlaying,
                    size = 26.dp,
                    cornerRadius = 6.dp
                )
                MusicWaveBars(
                    isPlaying = musicState.isPlaying,
                    barColor = if (musicState.isPlaying) Color(0xFF38BDF8) else palette.secondaryText,
                    barCount = 4,
                    maxHeight = 13.dp,
                    barWidth = 2.dp
                )
                Text(
                    text = track.title,
                    color = palette.primaryText,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
        }
        IconButton(
            onClick = onTogglePlay,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("header_music_play_toggle")
        ) {
            Icon(
                imageVector = if (musicState.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = if (musicState.isPlaying) "Pause music" else "Play music",
                tint = if (musicState.isPlaying) Color(0xFF38BDF8) else palette.secondaryText,
                modifier = Modifier.size(18.dp)
            )
        }
        if (musicState.tracks.size > 1) {
            IconButton(
                onClick = onNextTrack,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("header_music_next")
            ) {
                Icon(
                    imageVector = Icons.Filled.SkipNext,
                    contentDescription = "Next song",
                    tint = palette.secondaryText,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
fun DrawerMusicPlayerCard(
    musicState: MusicPlayerState,
    thumbnails: Map<String, Bitmap>,
    onMusicUpClick: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onOpenPlaylistDialog: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalRcPalette.current
    val track = musicState.currentTrack
    val thumb = track?.let { thumbnails[it.id] }

    Surface(
        color = Color(0xFF0F172A).copy(alpha = if (palette.isDark) 0.92f else 0.95f),
        shape = RoundedCornerShape(13.dp),
        border = BorderStroke(
            width = 1.dp,
            color = if (musicState.isPlaying) Color(0xFF38BDF8).copy(alpha = 0.75f) else Color(0xFF6366F1).copy(alpha = 0.45f)
        ),
        modifier = modifier
            .fillMaxWidth()
            .testTag("menu_music_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.linearGradient(
                        colors = listOf(Color(0xFF1E1B4B), Color(0xFF0F172A), Color(0xFF0C4A6E))
                    )
                )
                .padding(horizontal = 9.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MusicTrackThumbnail(
                    bitmap = thumb,
                    isVideo = track?.isVideo == true,
                    isPlaying = musicState.isPlaying,
                    size = 46.dp,
                    cornerRadius = 9.dp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .clickable(onClick = onOpenPlaylistDialog)
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable(onClick = onOpenPlaylistDialog)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        MusicWaveBars(
                            isPlaying = musicState.isPlaying,
                            barColor = if (musicState.isPlaying) Color(0xFF38BDF8) else Color(0xFF94A3B8),
                            barCount = 5,
                            maxHeight = 13.dp,
                            barWidth = 2.5.dp
                        )
                        Text(
                            text = track?.title ?: "No Music Added",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    val subText = if (track != null) {
                        val kind = if (track.isVideo) "Video → Audio" else "Audio"
                        val idxText = "${musicState.currentIndex + 1}/${musicState.tracks.size}"
                        val timeText = "${MusicPlayerEngine.formatDuration(musicState.positionMs)}/${MusicPlayerEngine.formatDuration(musicState.durationMs)}"
                        "$kind • $idxText • $timeText"
                    } else {
                        "Video বা Audio ফাইল Add করে শুনুন"
                    }
                    Text(
                        text = subText,
                        color = Color(0xFF94A3B8),
                        fontSize = 9.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Surface(
                    color = Color(0xFFEC4899),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onMusicUpClick)
                        .testTag("menu_music_up")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.UploadFile,
                            contentDescription = "Music Up",
                            tint = Color.White,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = "Music Up",
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1
                        )
                    }
                }
            }

            if (musicState.tracks.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onPrevious,
                        modifier = Modifier.testTag("menu_music_prev")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SkipPrevious,
                            contentDescription = "Previous track",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Surface(
                        color = if (musicState.isPlaying) Color(0xFF0EA5E9) else Color(0xFF334155),
                        shape = CircleShape,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(CircleShape)
                            .clickable(onClick = onTogglePlayPause)
                            .testTag("menu_music_play_pause")
                    ) {
                        Box(
                            modifier = Modifier.size(36.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (musicState.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = if (musicState.isPlaying) "Pause" else "Play",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    IconButton(
                        onClick = onNext,
                        modifier = Modifier.testTag("menu_music_next")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SkipNext,
                            contentDescription = "Next track",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Surface(
                        color = Color.White.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onOpenPlaylistDialog)
                            .testTag("menu_music_playlist")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.QueueMusic,
                                contentDescription = "Open Playlist",
                                tint = Color(0xFF7DD3FC),
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "List (${musicState.tracks.size})",
                                color = Color.White,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun MusicPlayerDialog(
    musicState: MusicPlayerState,
    thumbnails: Map<String, Bitmap>,
    onMusicUpClick: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSelectTrack: (Int) -> Unit,
    onRemoveTrack: (String) -> Unit,
    onClearAll: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = LocalRcPalette.current
    val currentTrack = musicState.currentTrack
    val currentThumb = currentTrack?.let { thumbnails[it.id] }
    var isDraggingSlider by remember { mutableStateOf(false) }
    var sliderDragFraction by remember { mutableFloatStateOf(0f) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = palette.dialogCard),
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(1.dp, Color(0xFF38BDF8).copy(alpha = 0.45f)),
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .widthIn(max = 520.dp)
                .heightIn(max = 640.dp)
                .testTag("music_player_dialog")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.LibraryMusic,
                            contentDescription = "Music Player",
                            tint = Color(0xFF38BDF8),
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "Music Player (Audio / Video)",
                            color = palette.primaryText,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Close",
                            tint = palette.secondaryText
                        )
                    }
                }

                // Now Playing Card with Thumbnail & Animated Wave
                Surface(
                    color = Color(0xFF0F172A),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, Color(0xFF38BDF8).copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.linearGradient(
                                    colors = listOf(Color(0xFF1E1B4B), Color(0xFF0F172A), Color(0xFF0C4A6E))
                                )
                            )
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            MusicTrackThumbnail(
                                bitmap = currentThumb,
                                isVideo = currentTrack?.isVideo == true,
                                isPlaying = musicState.isPlaying,
                                size = 68.dp,
                                cornerRadius = 12.dp
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = currentTrack?.title ?: "কোনো গান যোগ করা হয়নি",
                                    color = Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    MusicWaveBars(
                                        isPlaying = musicState.isPlaying,
                                        barColor = Color(0xFF38BDF8),
                                        barCount = 7,
                                        maxHeight = 16.dp,
                                        barWidth = 3.dp
                                    )
                                    Text(
                                        text = when {
                                            musicState.isPreparing -> "লোড হচ্ছে..."
                                            currentTrack == null -> "Music Up চাপুন"
                                            currentTrack.isVideo -> "Video → Audio Playing"
                                            musicState.isPlaying -> "Playing Audio"
                                            else -> "Paused"
                                        },
                                        color = Color(0xFF7DD3FC),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        }

                        if (currentTrack != null) {
                            val totalDur = musicState.durationMs.coerceAtLeast(1L)
                            val liveFraction = (musicState.positionMs.toFloat() / totalDur.toFloat()).coerceIn(0f, 1f)
                            val shownFraction = if (isDraggingSlider) sliderDragFraction else liveFraction
                            Column {
                                Slider(
                                    value = shownFraction,
                                    onValueChange = {
                                        isDraggingSlider = true
                                        sliderDragFraction = it
                                    },
                                    onValueChangeFinished = {
                                        isDraggingSlider = false
                                        onSeekTo((sliderDragFraction * totalDur).toLong())
                                    },
                                    colors = SliderDefaults.colors(
                                        thumbColor = Color(0xFF38BDF8),
                                        activeTrackColor = Color(0xFF38BDF8),
                                        inactiveTrackColor = Color.White.copy(alpha = 0.22f)
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = MusicPlayerEngine.formatDuration(
                                            if (isDraggingSlider) (sliderDragFraction * totalDur).toLong() else musicState.positionMs
                                        ),
                                        color = Color(0xFF94A3B8),
                                        fontSize = 10.5.sp
                                    )
                                    Text(
                                        text = MusicPlayerEngine.formatDuration(musicState.durationMs),
                                        color = Color(0xFF94A3B8),
                                        fontSize = 10.5.sp
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(
                                    onClick = onPrevious,
                                    modifier = Modifier.testTag("dialog_music_prev")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.SkipPrevious,
                                        contentDescription = "Previous",
                                        tint = Color.White,
                                        modifier = Modifier.size(28.dp)
                                    )
                                }
                                Surface(
                                    color = Color(0xFF0EA5E9),
                                    shape = CircleShape,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .clip(CircleShape)
                                        .clickable(onClick = onTogglePlayPause)
                                        .testTag("dialog_music_play_pause")
                                ) {
                                    Box(
                                        modifier = Modifier.size(48.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = if (musicState.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                            contentDescription = if (musicState.isPlaying) "Pause" else "Play",
                                            tint = Color.White,
                                            modifier = Modifier.size(26.dp)
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = onNext,
                                    modifier = Modifier.testTag("dialog_music_next")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.SkipNext,
                                        contentDescription = "Next",
                                        tint = Color.White,
                                        modifier = Modifier.size(28.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Action Row: Music Up + Clear
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onMusicUpClick,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFFEC4899),
                            contentColor = Color.White
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 44.dp)
                            .testTag("dialog_music_up")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.UploadFile,
                            contentDescription = "Music Up",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Music Up (Audio / Video)",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (musicState.tracks.isNotEmpty()) {
                        Button(
                            onClick = onClearAll,
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFFDC2626),
                                contentColor = Color.White
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .testTag("dialog_music_clear")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.DeleteSweep,
                                contentDescription = "Clear Playlist",
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                // Playlist Items
                if (musicState.tracks.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 18.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "উপরের Music Up বাটনে চাপ দিয়ে ফাইল থেকে অডিও বা ভিডিও গান যোগ করুন",
                            color = palette.secondaryText,
                            fontSize = 12.sp
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        itemsIndexed(
                            items = musicState.tracks,
                            key = { _, item -> item.id }
                        ) { index, item ->
                            val isActive = index == musicState.currentIndex
                            val itemThumb = thumbnails[item.id]
                            Surface(
                                color = if (isActive) {
                                    BrandCyan.copy(alpha = if (palette.isDark) 0.18f else 0.10f)
                                } else {
                                    palette.inputBackground
                                },
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(
                                    1.dp,
                                    if (isActive) BrandCyan else palette.inputBorder
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { onSelectTrack(index) }
                                    .testTag("music_playlist_item_$index")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    MusicTrackThumbnail(
                                        bitmap = itemThumb,
                                        isVideo = item.isVideo,
                                        isPlaying = isActive && musicState.isPlaying,
                                        size = 38.dp,
                                        cornerRadius = 8.dp
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.title,
                                            color = palette.primaryText,
                                            fontSize = 12.sp,
                                            fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = buildString {
                                                append(if (item.isVideo) "Video → Audio" else "Audio")
                                                if (item.durationMs > 0L) {
                                                    append(" • ")
                                                    append(MusicPlayerEngine.formatDuration(item.durationMs))
                                                }
                                            },
                                            color = palette.secondaryText,
                                            fontSize = 10.sp
                                        )
                                    }
                                    if (isActive) {
                                        MusicWaveBars(
                                            isPlaying = musicState.isPlaying,
                                            barColor = BrandCyan,
                                            barCount = 4,
                                            maxHeight = 14.dp
                                        )
                                    }
                                    IconButton(
                                        onClick = { onRemoveTrack(item.id) }
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.DeleteOutline,
                                            contentDescription = "Remove track",
                                            tint = palette.secondaryText,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
