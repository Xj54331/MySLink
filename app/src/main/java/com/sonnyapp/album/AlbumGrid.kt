package com.sonnyapp.album

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.sonnyapp.core.importer.ImportBatch
import com.sonnyapp.preview.rawThumbnail
import com.sonnyapp.theme.Accent
import com.sonnyapp.theme.AccentSoft
import com.sonnyapp.theme.Ink1
import com.sonnyapp.theme.Ink2
import com.sonnyapp.theme.LocalSonnyPalette
import com.sonnyapp.theme.OnAccent
import com.sonnyapp.theme.SonnyType
import com.sonnyapp.theme.TextHi
import com.sonnyapp.theme.TextMid
import com.sonnyapp.ui.AlbumThumb
import com.sonnyapp.ui.photoShape
import com.sonnyapp.video.VideoThumb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
private fun LocalThumb(photo: LocalPhoto) {
    if (photo.video) {
        VideoThumb(photo.uri, Modifier.fillMaxSize())
    } else {
        var failed by remember(photo.key) { mutableStateOf(false) }
        AlbumThumb(photo.uri, Modifier.fillMaxSize()) { failed = true }
        if (failed) {
            val context = LocalContext.current
            var fallback by remember(photo.key) { mutableStateOf<Bitmap?>(null) }
            LaunchedEffect(photo.key) {
                if (photo.raw) {
                    fallback = withContext(Dispatchers.IO) { rawThumbnail(context, photo.uri, 320) }
                }
            }
            Box(Modifier.fillMaxSize().background(Ink2), contentAlignment = Alignment.Center) {
                val thumb = fallback
                if (thumb != null) Image(thumb.asImageBitmap(), null, Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop)
                else Text(if (photo.raw) photo.name else "文件已移走\n或无法预览",
                    style = SonnyType.meta, color = TextMid, textAlign = TextAlign.Center)
            }
        }
    }
}

private fun LocalPhoto.badge(): String? = when {
    video -> {
        val seconds = duration / 1000
        val label = if (proxy) "代理" else if (seconds > 0)
            String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60) else "视频"
        "▶ $label"
    }
    raw -> "RAW"
    isPreview -> "JPEG 预览"
    else -> null
}

@Composable
internal fun AlbumCell(
    photo: LocalPhoto, selecting: Boolean, checked: Boolean, favorite: Boolean,
    onClick: () -> Unit, onLongClick: () -> Unit,
) {
    val shape = photoShape()
    Box(
        Modifier.aspectRatio(1f).clip(shape).background(Ink2)
            .then(if (checked) Modifier.border(2.dp, Accent, shape) else Modifier)
            .semantics { contentDescription = photo.name + if (favorite) "，已收藏" else ""; selected = checked }
            .combinedClickable(onClick = onClick, onLongClickLabel = "选择", onLongClick = onLongClick),
    ) {
        LocalThumb(photo)
        if (checked) Box(Modifier.matchParentSize().background(Accent.copy(alpha = .18f)))
        if (favorite) {
            Text("♥", color = Color.White, style = SonnyType.bodyStrong, modifier = Modifier
                .align(Alignment.TopStart).padding(5.dp).clip(CircleShape)
                .background(Color.Black.copy(alpha = .55f)).padding(horizontal = 5.dp))
        }
        if (selecting) {
            Box(Modifier.align(Alignment.TopEnd).padding(5.dp).size(24.dp)
                .clip(CircleShape).background(if (checked) Accent else Color.Black.copy(alpha = .35f))
                .border(1.dp, Color.White, CircleShape), contentAlignment = Alignment.Center) {
                if (checked) Text("✓", style = SonnyType.bodyStrong, color = OnAccent)
            }
        }
        photo.badge()?.let { text ->
            Text(text, style = SonnyType.cellMeta, color = Color.White, modifier = Modifier
                .align(Alignment.BottomStart).padding(5.dp).clip(RoundedCornerShape(4.dp))
                .background(Color.Black.copy(alpha = .68f)).padding(horizontal = 5.dp, vertical = 2.dp))
        }
    }
}

/** 保持深色通栏封面、浅色左右分栏，视频与照片均能作为封面。 */
@Composable
internal fun RecentBatchCard(batch: ImportBatch, cover: LocalPhoto?, onOpen: () -> Unit) {
    val count = "${batch.successCount} 项" +
        if (batch.failedCount > 0) " · ${batch.failedCount} 项未完成" else ""
    if (LocalSonnyPalette.current.dark) {
        Box(Modifier.fillMaxWidth().padding(top = 8.dp).aspectRatio(2f)
            .background(Ink1).clickable(onClick = onOpen)) {
            if (cover != null) LocalThumb(cover)
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                listOf(Color.Transparent, Color.Black.copy(alpha = 0.80f)))))
            Row(Modifier.align(Alignment.BottomStart).padding(14.dp),
                verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f)) {
                    Text("最近一次导入", style = SonnyType.sectionTitle, color = Color.White)
                    Text(count, style = SonnyType.aux, color = Color.White)
                }
                Text("查看本次 ›", style = SonnyType.bodyStrong, color = Color.White)
            }
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(top = 10.dp)
            .clip(RoundedCornerShape(20.dp)).background(AccentSoft.copy(alpha = 0.055f))
            .clickable(onClick = onOpen).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.fillMaxWidth(.47f).aspectRatio(1.36f).clip(RoundedCornerShape(12.dp)).background(Ink2)) {
                if (cover != null) LocalThumb(cover)
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text("最近一次导入", style = SonnyType.sectionTitle, color = TextHi)
                Text(count, style = SonnyType.aux, color = TextMid)
                Spacer(Modifier.height(12.dp))
                Text("查看本次 ›", style = SonnyType.bodyStrong, color = Accent)
            }
        }
    }
}
