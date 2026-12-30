package com.sonnyapp.video

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.CancellationSignal
import android.util.LruCache
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import com.sonnyapp.theme.Ink2
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val COVER_EDGE = 512
private val slots = Semaphore(2)
private val covers = object : LruCache<Uri, Bitmap>(12 * 1024 * 1024) {
    override fun sizeOf(key: Uri, value: Bitmap): Int = value.allocationByteCount
}

@Composable
fun VideoThumb(uri: Uri, modifier: Modifier) = key(uri) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(covers.get(uri), uri) {
        if (value != null) return@produceState
        value = withContext(Dispatchers.IO) {
            slots.withPermit {
                covers.get(uri) ?: loadCover(context, uri)?.also { covers.put(uri, it) }
            }
        }
    }
    Box(modifier.background(Ink2)) {
        bitmap?.let {
            Image(it.asImageBitmap(), contentDescription = null,
                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

private suspend fun loadCover(context: Context, uri: Uri): Bitmap? {
    try {
        return suspendCancellableCoroutine<Bitmap> { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation { signal.cancel() }
            try {
                continuation.resume(context.contentResolver.loadThumbnail(uri, Size(COVER_EDGE, COVER_EDGE), signal))
            } catch (e: Exception) {
                continuation.resumeWithException(e)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        val reader = MediaMetadataRetriever()
        return try {
            reader.setDataSource(context, uri)
            reader.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, COVER_EDGE, COVER_EDGE)
        } catch (_: Exception) {
            null
        } finally {
            reader.release()
        }
    }
}
