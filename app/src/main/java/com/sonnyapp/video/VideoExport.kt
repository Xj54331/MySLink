package com.sonnyapp.video

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException

internal data class ExportProgress(val label: String, val percent: Int? = null, val publishing: Boolean = false)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal suspend fun exportVideo(
    context: Context, uri: Uri, title: String, plan: VideoPlan, progress: (ExportProgress) -> Unit,
): SavedCopy = withContext(Dispatchers.Main.immediate) {
    val name = plan.outputName(title, System.currentTimeMillis())
    val file = File(context.cacheDir, "export-${java.util.UUID.randomUUID()}.mp4")
    try {
        withContext(Dispatchers.IO) {
            val space = context.cacheDir.usableSpace
            check(space >= plan.requiredBytes) {
                "可用空间不足，临时文件与副本共需约 ${plan.requiredBytes / 1048576 + 1} MiB"
            }
        }
        val format = plan.format
        val encoder = DefaultEncoderFactory.Builder(context)
            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(format.bitsPerSecond).build())
            .setEnableFallback(false).build()
        val effect = Presentation.createForWidthAndHeight(format.width, format.height, Presentation.LAYOUT_SCALE_TO_FIT)
        val source = MediaItem.Builder().setUri(uri)
        if (!plan.range.full) {
            val clip = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(plan.startMs)
            if (plan.endMs != plan.range.durationMs) clip.setEndPositionMs(plan.endMs)
            source.setClippingConfiguration(clip.build())
        }
        val item = EditedMediaItem.Builder(source.build()).setRemoveAudio(!plan.audio)
            .setEffects(Effects(emptyList(), listOf(effect))).build()
        val result = CompletableDeferred<Unit>()
        val transformer = Transformer.Builder(context)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setEncoderFactory(encoder)
            .setMaxDelayBetweenMuxerSamplesMs(30_000L)
            .addListener(object : Transformer.Listener {
                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    result.completeExceptionally(exportException)
                }
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    result.complete(Unit)
                }
            }).build()
        val label = if (format.proxy) "正在生成代理" else "正在导出副本"
        progress(ExportProgress(label))
        // Transformer must be started, polled and cancelled on its application looper.
        try {
            transformer.start(item, file.absolutePath)
            val holder = ProgressHolder()
            while (!result.isCompleted) {
                if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                    progress(ExportProgress(label, holder.progress.coerceIn(0, 99)))
                }
                delay(250)
            }
            result.await()
        } finally {
            if (!result.isCompleted) transformer.cancel()
        }
        progress(ExportProgress("校验副本"))
        withContext(Dispatchers.IO) { verifyVideo(file, plan) }
        currentCoroutineContext().ensureActive()
        progress(ExportProgress("正在保存到系统相册", publishing = true))
        withContext(Dispatchers.IO) {
            val copy = publishCopy(context, file, name, video = true)
            copy.copy(linked = VideoOrigins.save(context, copy, uri, title, plan))
        }
    } finally {
        file.delete()
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun videoError(error: Exception): String = when (error) {
    is SecurityException -> "无法读取原片，请检查相册权限"
    is FileNotFoundException -> "找不到原片，请刷新相册"
    is ExportException -> when (error.errorCode) {
        ExportException.ERROR_CODE_ENCODER_INIT_FAILED, ExportException.ERROR_CODE_ENCODING_FAILED,
        ExportException.ERROR_CODE_ENCODING_FORMAT_UNSUPPORTED -> "设备编码失败，请降低分辨率或码率"
        ExportException.ERROR_CODE_DECODING_FAILED, ExportException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        ExportException.ERROR_CODE_DECODER_INIT_FAILED -> "设备无法解码原片，请检查格式和文件完整性"
        ExportException.ERROR_CODE_AUDIO_PROCESSING_FAILED -> "音轨处理失败，请尝试静音导出"
        ExportException.ERROR_CODE_MUXING_TIMEOUT -> "写入超时，请保持应用在前台后重试"
        else -> "导出失败 · ${error.errorCodeName}"
    }
    else -> (error.message ?: "操作失败，请检查原片和可用空间").take(120)
}
