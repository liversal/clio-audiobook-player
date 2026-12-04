package de.clio.features.playbackScreen.view

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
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
import kotlin.time.Duration

@Composable
internal fun SliderRow(
  duration: Duration,
  playedTime: Duration,
  isCustomBackground: Boolean,
  enabled: Boolean,
  onSeek: (Duration) -> Unit,
) {
  val surfaceColor = MaterialTheme.colorScheme.surface
  val isDark = isCustomBackground || (0.299f * surfaceColor.red + 0.587f * surfaceColor.green + 0.114f * surfaceColor.blue) < 0.5f

  val labelColor = (if (isDark) Color.White else MaterialTheme.colorScheme.onSurface).copy(alpha = 0.85f)
  val trackBackgroundColor = if (isDark) {
    Color.White.copy(alpha = 0.22f)
  } else {
    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
  }
  val activeProgressColor = if (isDark) {
    Color.White
  } else {
    MaterialTheme.colorScheme.primary
  }

  Column(
    modifier = Modifier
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

    Box(
      modifier = Modifier
        .fillMaxWidth()
        .height(22.dp),
      contentAlignment = Alignment.Center,
    ) {
      // Custom full-width track background
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .height(10.dp)
          .background(
            color = trackBackgroundColor,
            shape = RoundedCornerShape(5.dp),
          ),
      )

      // Custom progress track
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .height(10.dp),
        contentAlignment = Alignment.CenterStart,
      ) {
        Box(
          modifier = Modifier
            .fillMaxWidth(sliderValue)
            .fillMaxHeight()
            .background(
              color = activeProgressColor,
              shape = RoundedCornerShape(
                topStart = 5.dp,
                bottomStart = 5.dp,
                topEnd = 0.dp,
                bottomEnd = 0.dp,
              ),
            ),
        )
      }

      // The actual slider on top, with transparent tracks and NO thumb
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
      // Left: Playback resume time
      Text(
        modifier = Modifier.semantics {
          contentDescription = currentTimeContentDescription
        },
        text = currentTimeText,
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.SemiBold,
        color = labelColor,
      )

      // Right: Total duration
      Text(
        modifier = Modifier.semantics {
          contentDescription = totalDurationContentDescription
        },
        text = totalDurationText,
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.SemiBold,
        color = labelColor,
      )
    }
  }
}
