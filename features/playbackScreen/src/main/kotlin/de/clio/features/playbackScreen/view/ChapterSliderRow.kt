package de.clio.features.playbackScreen.view

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.clio.core.strings.R
import de.clio.core.ui.formatTime
import de.clio.core.ui.icons.ClioIcons
import kotlin.time.Duration

@Composable
internal fun ChapterTitleHeader(
  chapterName: String?,
  hasChapters: Boolean,
  isChaptersOpen: Boolean,
  isCustomBackground: Boolean,
  enabled: Boolean,
  onToggleChapters: () -> Unit,
  modifier: Modifier = Modifier,
) {
  if (chapterName != null) {
    val arrowRotation by animateFloatAsState(
      targetValue = if (isChaptersOpen) 180f else 0f,
      animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
      label = "chapter_arrow_rotation",
    )

    Row(
      verticalAlignment = Alignment.CenterVertically,
      modifier = modifier
        .padding(horizontal = 16.dp)
        .clip(RoundedCornerShape(6.dp))
        .then(
          if (hasChapters && enabled) {
            Modifier.clickable { onToggleChapters() }
          } else {
            Modifier
          },
        )
        .padding(horizontal = 4.dp, vertical = 2.dp),
    ) {
      Text(
        text = chapterName,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = if (isCustomBackground) Color.White else MaterialTheme.colorScheme.onSurface,
      )
      if (hasChapters) {
        Spacer(modifier = Modifier.size(4.dp))
        Icon(
          imageVector = ClioIcons.ExpandMore,
          contentDescription = null,
          tint = if (isCustomBackground) Color.White else MaterialTheme.colorScheme.onSurface,
          modifier = Modifier
            .size(20.dp)
            .graphicsLayer {
              alpha = if (enabled) 1f else 0.38f
            }
            .rotate(arrowRotation),
        )
      }
    }
  }
}

@Composable
internal fun ChapterSliderBar(
  duration: Duration,
  playedTime: Duration,
  isCustomBackground: Boolean,
  enabled: Boolean,
  onSeek: (Duration) -> Unit,
  modifier: Modifier = Modifier,
) {
  val surfaceColor = MaterialTheme.colorScheme.surface
  val isDark = isCustomBackground || (0.299f * surfaceColor.red + 0.587f * surfaceColor.green + 0.114f * surfaceColor.blue) < 0.5f

  val labelColor = (if (isDark) Color.White else MaterialTheme.colorScheme.onSurface).copy(alpha = 0.75f)
  val trackBackgroundColor = if (isDark) {
    Color.White.copy(alpha = 0.18f)
  } else {
    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
  }
  val activeTrackColor = if (isDark) {
    Color.White.copy(alpha = 0.88f)
  } else {
    MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
  }

  Column(
    modifier = modifier
      .fillMaxWidth()
      .padding(horizontal = 16.dp),
  ) {
    val playbackProgress = (playedTime / duration).toFloat().coerceIn(0F, 1F)
    var localValue by remember { mutableFloatStateOf(playbackProgress) }
    var trackWidth by remember { mutableFloatStateOf(1F) }
    val interactionSource = remember { MutableInteractionSource() }
    val dragging by interactionSource.collectIsDraggedAsState()

    LaunchedEffect(playbackProgress, dragging) {
      if (!dragging) {
        localValue = playbackProgress
      }
    }

    val currentDisplayTime = duration * localValue.toDouble()
    val sliderValue = localValue
    val dragState = rememberDraggableState { delta ->
      localValue = (localValue + delta / trackWidth).coerceIn(0F, 1F)
    }

    val currentTimeText = formatTime(currentDisplayTime.inWholeMilliseconds, duration.inWholeMilliseconds)
    val totalDurationText = formatTime(duration.inWholeMilliseconds, duration.inWholeMilliseconds)
    val sliderContentDescription = stringResource(id = R.string.playback_seek_bar_content_description)
    val currentTimeContentDescription = stringResource(
      id = R.string.playback_time_resume_content_description,
      currentTimeText,
    )
    val totalDurationContentDescription = stringResource(
      id = R.string.playback_time_total_content_description,
      totalDurationText,
    )

    val animatedProgress by animateFloatAsState(
      targetValue = sliderValue,
      animationSpec = tween(durationMillis = 150),
      label = "chapter_progress",
    )
    val displayProgress = if (dragging) sliderValue else animatedProgress

    Box(
      modifier = Modifier
        .fillMaxWidth()
        .height(18.dp),
      contentAlignment = Alignment.Center,
    ) {
      // Custom thinner track background
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .height(6.dp)
          .background(
            color = trackBackgroundColor,
            shape = RoundedCornerShape(3.dp),
          ),
      )

      // Custom progress track
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .height(6.dp),
        contentAlignment = Alignment.CenterStart,
      ) {
        Box(
          modifier = Modifier
            .fillMaxWidth(displayProgress)
            .fillMaxHeight()
            .background(
              color = activeTrackColor,
              shape = RoundedCornerShape(
                topStart = 3.dp,
                bottomStart = 3.dp,
                topEnd = 0.dp,
                bottomEnd = 0.dp,
              ),
            ),
        )
      }

      Box(
        modifier = Modifier
          .fillMaxWidth()
          .fillMaxHeight()
          .onSizeChanged { trackWidth = it.width.toFloat().coerceAtLeast(1F) }
          .pointerInput(duration, enabled) {
            detectTapGestures { offset ->
              if (enabled) {
                val value = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0F, 1F)
                localValue = value
                onSeek(duration * value.toDouble())
              }
            }
          }
          .draggable(
            state = dragState,
            orientation = Orientation.Horizontal,
            enabled = enabled,
            interactionSource = interactionSource,
            onDragStopped = {
              onSeek(duration * localValue.toDouble())
            },
          )
          .semantics(mergeDescendants = true) {
            contentDescription = sliderContentDescription
            stateDescription = currentTimeText
            role = Role.Slider
            progressBarRangeInfo = ProgressBarRangeInfo(sliderValue, 0F..1F)
            setProgress { target ->
              if (!enabled) {
                false
              } else {
                val value = target.coerceIn(0F, 1F)
                localValue = value
                onSeek(duration * value.toDouble())
                true
              }
            }
          },
      )
    }

    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Text(
        modifier = Modifier.semantics {
          contentDescription = currentTimeContentDescription
        },
        text = currentTimeText,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Medium,
        color = labelColor,
      )
      Text(
        modifier = Modifier.semantics {
          contentDescription = totalDurationContentDescription
        },
        text = totalDurationText,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Medium,
        color = labelColor,
      )
    }
  }
}

@Composable
internal fun ChapterSliderRow(
  chapterName: String?,
  duration: Duration,
  playedTime: Duration,
  isCustomBackground: Boolean,
  enabled: Boolean,
  onSeek: (Duration) -> Unit,
  hasChapters: Boolean = false,
  isChaptersOpen: Boolean = false,
  onToggleChapters: () -> Unit = {},
) {
  Column(
    modifier = Modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(0.dp),
  ) {
    ChapterTitleHeader(
      chapterName = chapterName,
      hasChapters = hasChapters,
      isChaptersOpen = isChaptersOpen,
      isCustomBackground = isCustomBackground,
      enabled = enabled,
      onToggleChapters = onToggleChapters,
    )
    ChapterSliderBar(
      duration = duration,
      playedTime = playedTime,
      isCustomBackground = isCustomBackground,
      enabled = enabled,
      onSeek = onSeek,
    )
  }
}
