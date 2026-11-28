// Transformer is @UnstableApi in media3.
@file:SuppressLint("UnsafeOptInUsageError")

package io.github.benomite.secondes

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.transformer.Composition
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** The folder, in the app's private files, where the days' seconds are kept as files of their own. */
fun secondsDir(context: Context): File = File(context.filesDir, "seconds")

/**
 * Cuts a day's second with media3's Transformer: the chosen window of the video, with its sound, re-encoded as
 * H.264 and AAC in an .mp4 that any player, the Drive app's included, opens. Called off the main thread; it waits
 * for the cut, which runs on the main thread, where the Transformer is driven.
 */
class TransformerSecondCutter(private val context: Context) : SecondCutter {
    override fun cut(clip: SharedClip, output: File) {
        output.parentFile?.mkdirs()
        output.delete()
        val item = MediaItem.Builder()
            .setUri(Uri.parse(clip.videoUri))
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(clip.window.startMs)
                    .setEndPositionMs(clip.window.endMs)
                    .build(),
            )
            .build()
        try {
            runBlocking { withContext(Dispatchers.Main) { transform(item, output) } }
        } catch (e: Exception) {
            // The video is gone, unreadable, or cannot be encoded on this phone: the day stays pending.
            output.delete()
            throw e as? IOException ?: IOException("the second could not be cut: ${e.message}", e)
        }
        if (!output.isFile || output.length() == 0L) throw IOException("the second could not be cut")
    }

    private suspend fun transform(item: MediaItem, output: File): Unit = suspendCancellableCoroutine { continuation ->
        val transformer = Transformer.Builder(context)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    continuation.resume(Unit)
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    continuation.resumeWithException(exportException)
                }
            })
            .build()
        continuation.invokeOnCancellation { Handler(Looper.getMainLooper()).post { transformer.cancel() } }
        transformer.start(item, output.path)
    }
}
