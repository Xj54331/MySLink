package com.sonnyapp.video

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.view.TextureView
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import com.sonnyapp.theme.ViewerCanvas
import com.sonnyapp.theme.ViewerText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal fun sendVideo(context: Context, uri: Uri, title: String, open: Boolean = false) {
    try {
        val mime = context.contentResolver.getType(uri)?.takeIf { it.startsWith("video/") } ?: "video/*"
        val action = if (open) Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
        else Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
        action.clipData = ClipData.newRawUri(title, uri)
        action.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(action, if (open) "打开视频" else "分享视频"))
    } catch (_: Exception) {
        Toast.makeText(context, "无法打开视频，请检查文件和接收应用", Toast.LENGTH_LONG).show()
    }
}

@Composable
fun VideoPlayerPage(
    uri: Uri, title: String, active: Boolean, onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
) {
    key(uri) {
        if (active) {
            val context = LocalContext.current
            val origin by produceState<VideoOrigin?>(null, uri, title) {
                value = VideoOrigins.find(context, uri, title)
            }
            var original by remember { mutableStateOf(false) }
            var copyTime by remember { mutableLongStateOf(0L) }
            val source = origin
            if (original && source != null) {
                LocalPlayback(source.uri, source.title, { original = false }, {},
                    initialMs = (source.startMs + copyTime).coerceAtMost(source.endMs - 1),
                    switchLabel = "返回副本", switchVideo = { original = false })
            } else {
                val link = source?.let {
                    val kind = if (it.proxy) "代理" else "副本"
                    "$kind · ${clock(it.startMs)}–${clock(it.endMs)} · 查看原片"
                }
                LocalPlayback(uri, title, onBack, actions, copyTime, link) { at ->
                    copyTime = at
                    original = true
                }
            }
        } else {
            // Adjacent pages should not instantiate a decoder, acquire audio focus or keep playing.
            Box(Modifier.fillMaxSize().background(ViewerCanvas))
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun LocalPlayback(
    uri: Uri, title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit,
    initialMs: Long, switchLabel: String?, switchVideo: (Long) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val activity = LocalActivity.current
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val player = remember(lifecycle) { ExoPlayer.Builder(context).build() }
    var playing by remember { mutableStateOf(false) }
    var rendered by remember { mutableStateOf(false) }
    var ratio by remember { mutableFloatStateOf(16f / 9f) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var seek by remember { mutableStateOf<Float?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var show by remember { mutableStateOf(true) }
    var capturing by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var muted by remember { mutableStateOf(false) }
    val texture = remember { TextureView(context) }

    DisposableEffect(player, lifecycle) {
        val initialOrientation = activity?.requestedOrientation
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
                texture.keepScreenOn = isPlaying
                if (!isPlaying) show = true
            }
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.height > 0 && videoSize.width > 0) {
                    ratio = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                }
            }
            override fun onRenderedFirstFrame() { rendered = true }
            override fun onPlayerError(error: PlaybackException) {
                failure = "播放失败 · ${error.errorCodeName}"
            }
            override fun onTracksChanged(tracks: Tracks) {
                if (tracks.groups.isNotEmpty() && !tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) {
                    failure = "本机不支持该视频编码"
                }
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) player.pause()
        }
        lifecycle.addObserver(observer)
        player.addListener(listener)
        player.setAudioAttributes(AudioAttributes.DEFAULT, true)
        player.setHandleAudioBecomingNoisy(true)
        player.setVideoTextureView(texture)
        player.setMediaItem(MediaItem.fromUri(uri), initialMs)
        player.prepare()
        player.playWhenReady = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        onDispose {
            lifecycle.removeObserver(observer)
            player.removeListener(listener)
            player.clearVideoTextureView(texture)
            player.release()
            if (activity != null && initialOrientation != null && activity.requestedOrientation != initialOrientation) {
                activity.requestedOrientation = initialOrientation
            }
        }
    }

    LaunchedEffect(player, failure, editing) {
        if (failure != null) player.pause()
        if (failure != null || editing) return@LaunchedEffect
        while (isActive) {
            position = player.currentPosition.coerceAtLeast(0L)
            duration = player.duration.coerceAtLeast(0L)
            delay(200)
        }
    }
    LaunchedEffect(rendered, failure, editing) {
        if (!rendered && failure == null && !editing) {
            delay(12_000)
            if (!rendered) failure = "未能读取视频画面"
        }
    }
    LaunchedEffect(playing, show, seek, failure, editing) {
        if (playing && show && seek == null && failure == null && !editing) {
            delay(3000)
            show = false
        }
    }

    Box(Modifier.fillMaxSize().background(ViewerCanvas), contentAlignment = Alignment.Center) {
        if (failure == null) {
            AndroidView(factory = { texture }, modifier = Modifier.aspectRatio(ratio))
            if (!rendered && !editing) CircularProgressIndicator()
            Box(Modifier.matchParentSize().clickable(
                interactionSource = remember { MutableInteractionSource() }, indication = null,
                onClickLabel = if (show) "隐藏视频控件" else "显示视频控件",
            ) { show = !show })
        } else {
            Column(Modifier.padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(failure.orEmpty(), color = ViewerText)
                Button(onClick = { sendVideo(context, uri, title, open = true) }) { Text("使用外部播放器") }
            }
        }
        if (show || failure != null) {
            val shade = Color.Black.copy(alpha = 0.84f)
            Row(
                Modifier.align(Alignment.TopCenter).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(shade, Color.Transparent)))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VideoButton("返回", onClick = onBack)
                Text(title, Modifier.weight(1f), color = ViewerText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                VideoButton("分享") {
                    player.pause()
                    sendVideo(context, uri, title)
                }
                actions()
            }

            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, shade, shade)))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 10.dp),
            ) {
                if (switchLabel != null) {
                    VideoButton(switchLabel, enabled = !capturing) { switchVideo(player.currentPosition.coerceAtLeast(0)) }
                }
                if (failure == null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        VideoButton(if (playing) "暂停" else "播放", enabled = !capturing) {
                            if (playing) player.pause() else {
                                if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                                player.play()
                            }
                        }
                        Text(clock(seek?.toLong() ?: position), color = ViewerText, style = MaterialTheme.typography.labelSmall)
                        Slider(
                            value = seek ?: position.coerceAtMost(duration).toFloat(),
                            onValueChange = { seek = it }, enabled = duration > 0,
                            valueRange = 0f..duration.coerceAtLeast(1L).toFloat(),
                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                            onValueChangeFinished = {
                                seek?.let { position = it.toLong(); player.seekTo(position) }
                                seek = null
                            },
                        )
                        Text(clock(duration), color = ViewerText, style = MaterialTheme.typography.labelSmall)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    if (failure == null) {
                        VideoButton(if (muted) "开声音" else "静音") {
                            muted = !muted
                            player.volume = if (muted) 0f else 1f
                        }
                        if (activity != null) {
                            VideoButton(if (landscape) "竖屏" else "横屏") {
                                activity.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                                    else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                            }
                        }
                        VideoButton(if (capturing) "保存中" else "截帧", rendered && !capturing && seek == null) {
                            player.pause()
                            val at = player.currentPosition.coerceAtLeast(0L)
                            position = at
                            capturing = true
                            scope.launch {
                                try {
                                    val copy = saveStill(context, uri, title, at)
                                    Toast.makeText(context, "已保存到 Pictures/SonnyLink · ${copy.name}", Toast.LENGTH_LONG).show()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    Toast.makeText(context, "截帧失败 · ${videoError(e)}", Toast.LENGTH_LONG).show()
                                } finally {
                                    capturing = false
                                }
                            }
                        }
                    }
                    VideoButton("剪裁导出", enabled = !capturing) {
                        player.pause()
                        position = player.currentPosition.coerceAtLeast(0L)
                        // Free the decoder for Transformer on devices with limited codec instances.
                        player.stop()
                        editing = true
                    }
                }
            }
        }
        if (editing) {
            VideoEditor(uri, title, position) {
                editing = false
                if (failure == null) {
                    player.seekTo(position)
                    player.prepare()
                }
            }
        }
    }
}

@Composable
private fun VideoButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(
        onClick, enabled = enabled, contentPadding = PaddingValues(horizontal = 6.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = ViewerText, disabledContentColor = ViewerText.copy(alpha = .5f)),
    ) { Text(label, maxLines = 1) }
}
