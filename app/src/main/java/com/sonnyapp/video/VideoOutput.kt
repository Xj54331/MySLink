package com.sonnyapp.video

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

internal data class VideoSource(val width: Int, val height: Int, val duration: Long, val audio: Boolean)

internal suspend fun readVideoSource(context: Context, uri: Uri): VideoSource = withContext(Dispatchers.IO) {
    val reader = MediaMetadataRetriever()
    try {
        reader.setDataSource(context, uri)
        fun meta(key: Int) = reader.extractMetadata(key)
        val w = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        val h = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        val rotated = (meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0) % 180 != 0
        val duration = meta(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        val audio = meta(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
        check(w > 0 && h > 0 && duration > 0) { "无法读取原片尺寸或时长，请确认文件完整" }
        if (rotated) VideoSource(h, w, duration, audio) else VideoSource(w, h, duration, audio)
    } finally {
        reader.release()
    }
}

internal data class SavedCopy(val uri: Uri, val name: String, val linked: Boolean = false)

/** Writes to a fresh pending record only. Failure or cancellation removes just that record. */
internal suspend fun publishCopy(context: Context, file: File, name: String, video: Boolean): SavedCopy {
    val resolver = context.contentResolver
    val root = if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
    val collection = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, if (video) "video/mp4" else "image/jpeg")
        put(MediaStore.MediaColumns.RELATIVE_PATH, "$root/SonnyLink/")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    check(file.length() > 0) { "副本为空" }
    currentCoroutineContext().ensureActive()
    val out = checkNotNull(resolver.insert(collection, values)) { "无法创建相册副本" }
    try {
        file.inputStream().use { input ->
            checkNotNull(resolver.openOutputStream(out, "w")) { "无法写入相册" }.use { output ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
            }
        }
        val size = resolver.openFileDescriptor(out, "r")?.use { it.statSize }
        check(size == file.length()) { "保存的副本不完整，请检查可用空间" }
        currentCoroutineContext().ensureActive()
        val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        check(resolver.update(out, ready, null, null) == 1) { "系统相册未能保存副本" }
        return SavedCopy(out, name)
    } catch (failure: Throwable) {
        runCatching { resolver.delete(out, null, null) }
        throw failure
    }
}

private val stillLock = Mutex()

internal suspend fun saveStill(context: Context, uri: Uri, title: String, positionMs: Long) =
    withContext(Dispatchers.IO) {
        stillLock.withLock {
            val file = File.createTempFile("still-", ".jpg", context.cacheDir)
            try {
                val reader = MediaMetadataRetriever()
                val frame = try {
                    reader.setDataSource(context, uri)
                    val duration = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                    val at = positionMs.coerceIn(0L, ((duration ?: Long.MAX_VALUE) - 1).coerceAtLeast(0L))
                    checkNotNull(reader.getFrameAtTime(at * 1000, MediaMetadataRetriever.OPTION_CLOSEST)) {
                        "无法提取当前帧，请换个位置重试"
                    }
                } finally {
                    reader.release()
                }
                try {
                    ensureActive()
                    file.outputStream().buffered().use {
                        check(frame.compress(Bitmap.CompressFormat.JPEG, 96, it)) { "无法生成 JPEG" }
                    }
                } finally {
                    frame.recycle()
                }
                val name = "${baseName(title)}_${positionMs}ms_${System.currentTimeMillis()}.jpg"
                publishCopy(context, file, name, video = false)
            } finally {
                file.delete()
            }
        }
    }

internal fun verifyVideo(file: File, plan: VideoPlan) {
    val reader = MediaExtractor()
    try {
        reader.setDataSource(file.absolutePath)
        val tracks = List(reader.trackCount) { reader.getTrackFormat(it) }
        val video = tracks.indexOfFirst { it.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_VIDEO_AVC }
        check(video >= 0) { "副本缺少 H.264 视频轨" }
        val format = tracks[video]
        val width = format.getInteger(MediaFormat.KEY_WIDTH)
        val height = format.getInteger(MediaFormat.KEY_HEIGHT)
        // Some encoders store vertical output as a horizontal bitstream with a rotation tag.
        val rotated = format.getInteger(MediaFormat.KEY_ROTATION, 0) % 180 != 0
        val w = if (rotated) height else width
        val h = if (rotated) width else height
        check(plan.format.width == w && plan.format.height == h) { "编码器未按所选分辨率输出，请改选预设" }
        plan.checkDuration(format.getLong(MediaFormat.KEY_DURATION, 0L) / 1000)
        reader.selectTrack(video)
        check(reader.sampleSize > 0) { "副本无可读画面" }
        val audio = tracks.indexOfFirst { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
        if (plan.audio) {
            check(audio >= 0 && tracks[audio].getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC) {
                "缺少 AAC 音轨，请检查原片或尝试静音导出"
            }
            reader.unselectTrack(video)
            reader.selectTrack(audio)
            reader.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            check(reader.sampleSize > 0) { "无法读取音轨，请尝试静音导出" }
        } else {
            check(audio < 0) { "静音副本中仍有音轨" }
        }
    } finally {
        reader.release()
    }
}
