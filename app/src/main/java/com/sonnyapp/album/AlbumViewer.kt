package com.sonnyapp.album

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.sonnyapp.preview.PhotoViewer
import com.sonnyapp.preview.ViewerAction
import com.sonnyapp.preview.ViewerCaption
import com.sonnyapp.preview.ViewerItem
import com.sonnyapp.theme.ErrorRed
import com.sonnyapp.theme.SonnyType
import com.sonnyapp.theme.ViewerText
import com.sonnyapp.ui.TopBarAction
import com.sonnyapp.util.Dates

internal fun Context.notifyAlbum(message: String) {
    Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
}

internal fun Context.sharePhotos(photos: List<LocalPhoto>) {
    try {
        startActivity(Intent.createChooser(shareIntent(photos), "分享 ${photos.size} 项"))
    } catch (_: RuntimeException) {
        notifyAlbum("无法分享，请检查文件是否可用或减少选择数量")
    }
}

@Composable
internal fun AlbumViewer(
    vm: AlbumViewModel,
    photos: List<LocalPhoto>,
    visibleKey: String?,
    onVisible: (String?) -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext
    val trashLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val photo = vm.pendingTrash ?: return@rememberLauncherForActivityResult
        vm.pendingTrash = null
        if (result.resultCode == Activity.RESULT_OK) {
            vm.finishDeletion(photo, permanent = false) { ok ->
                app.notifyAlbum(if (ok) "已移至系统回收站" else "未确认移入回收站，已保留导入记录")
            }
        } else app.notifyAlbum("已取消删除")
    }

    fun requestDelete(photo: LocalPhoto) {
        onVisible(null)
        val pending = vm.trashRequest(photo)
        if (pending != null) {
            vm.pendingTrash = photo
            try {
                trashLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
            } catch (_: RuntimeException) {
                vm.pendingTrash = null
                vm.pendingPermanent = photo
            }
        } else vm.pendingPermanent = photo
    }

    vm.pendingPermanent?.let { photo ->
        AlertDialog(
            onDismissRequest = { vm.pendingPermanent = null },
            title = { Text("永久删除文件？", style = SonnyType.sectionTitle) },
            text = { Text("「${photo.name}」所在位置没有可用的回收站，删除后无法恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    vm.pendingPermanent = null
                    vm.finishDeletion(photo, permanent = true) { ok ->
                        app.notifyAlbum(if (ok) "已永久删除" else "删除失败，请检查目录权限")
                    }
                }) { Text("永久删除", color = ErrorRed) }
            },
            dismissButton = { TextButton(onClick = { vm.pendingPermanent = null }) { Text("取消") } },
        )
    }

    if (visibleKey == null) return
    val startIndex = photos.indexOfFirst { it.key == visibleKey }
    if (startIndex < 0) return
    val byKey = remember(photos) { photos.associateBy { it.key } }
    val items = remember(photos) {
        photos.map { p ->
            ViewerItem(
                key = p.key, uri = p.uri, filePath = null, title = p.name,
                subtitle = listOfNotNull(
                    if (p.width > 0 && p.height > 0) "${p.width}×${p.height}" else null,
                    humanSize(p.size), Dates.prettyDay(Dates.dayKey(p.dateMillis)),
                    if (p.isPreview) "JPEG 预览" else null,
                ).joinToString(" · "),
                contentDescription = p.name, video = p.video, raw = p.raw,
            )
        }
    }

    fun toggleFavorite(key: String) {
        vm.updateLibrary(vm.library.toggleFavorites(setOf(key)))
    }
    Dialog(
        onDismissRequest = { onVisible(null) },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        PhotoViewer(
            items = items, startIndex = startIndex, onClose = { onVisible(null) },
            onVisible = onVisible,
            videoActions = { item ->
                var menu by remember(item.key) { mutableStateOf(false) }
                Box {
                    TopBarAction("更多", ViewerText) { menu = true }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(if (item.key in vm.library.favorites) "取消收藏" else "收藏") },
                            onClick = { menu = false; toggleFavorite(item.key) },
                        )
                        DropdownMenuItem(
                            text = { Text("删除", color = ErrorRed) },
                            onClick = { menu = false; requestDelete(byKey.getValue(item.key)) },
                        )
                    }
                }
            },
        ) { item ->
            val photo = item?.let { byKey[it.key] }
            if (item != null && photo != null) {
                ViewerCaption(item.title, item.subtitle)
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ViewerAction("分享", Modifier.weight(1f)) { context.sharePhotos(listOf(photo)) }
                    ViewerAction(if (photo.key in vm.library.favorites) "已收藏" else "收藏",
                        Modifier.weight(1f)) { toggleFavorite(photo.key) }
                    ViewerAction("删除", Modifier.weight(1f),
                        container = ErrorRed.copy(alpha = 0.20f), content = ErrorRed,
                    ) { requestDelete(photo) }
                }
            }
        }
    }
}
