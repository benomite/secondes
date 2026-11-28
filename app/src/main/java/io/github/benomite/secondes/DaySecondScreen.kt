package io.github.benomite.secondes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate

const val DAY_SECOND_TAG = "day-second"
const val DAY_SECOND_OTHER_VIDEO_TAG = "day-second-other-video"
const val DAY_SECOND_BACK_TAG = "day-second-back"

/**
 * A filled day's second, playing in a loop with its sound in a polaroid signed by its [author]: the clip kept on this
 * phone, whoever filled the day. [onOtherVideo] replaces it with a video picked here; null (a closed journal, only
 * read) shows no such button. [player] plays the clip, sized to the space it is given.
 */
@Composable
fun DaySecondScreen(
    date: LocalDate,
    author: String,
    video: VideoInfo,
    onOtherVideo: (() -> Unit)?,
    onBack: () -> Unit,
    player: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
) {
    val locale = LocalConfiguration.current.locales[0]
    val day = secondDayTitle(date, locale)
    Column(
        modifier = modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            IconButton(onClick = onBack, modifier = Modifier.size(MinTouchTarget).testTag(DAY_SECOND_BACK_TAG)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back), tint = Palette.Ink)
            }
            Column(modifier = Modifier.padding(start = 8.dp)) {
                Text(
                    stringResource(R.string.day_second_title).uppercase(locale),
                    color = Palette.Label,
                    fontFamily = Figtree,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.sp,
                    letterSpacing = 1.5.sp,
                )
                Text(day, style = MaterialTheme.typography.headlineSmall, color = Palette.Ink)
            }
        }
        BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val width = (minOf(maxWidth, maxHeight - PolaroidFrame - PolaroidBottomMargin) * 0.94f).coerceAtLeast(0.dp)
            Polaroid(index = date.dayOfMonth, modifier = Modifier.width(width), caption = stringResource(R.string.second_caption, day, author)) {
                Box(Modifier.fillMaxSize().background(Color.Black).testTag(DAY_SECOND_TAG)) {
                    VerticalFrame(video, Modifier.align(Alignment.Center).fillMaxHeight()) { player(Modifier.fillMaxSize()) }
                }
            }
        }
        if (onOtherVideo != null) {
            SecondaryButton(
                text = stringResource(R.string.second_cancel),
                onClick = onOtherVideo,
                modifier = Modifier.fillMaxWidth().testTag(DAY_SECOND_OTHER_VIDEO_TAG),
            )
        }
    }
}
