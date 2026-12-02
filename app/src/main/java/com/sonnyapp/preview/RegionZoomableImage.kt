package com.sonnyapp.preview

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * 相机端「查看原图」：整图缩放浏览。
 *
 * 已下载原图落盘在私有缓存里，这里直接走文件路径 —— 与相册查看器共用
 * 同一套手势和区域解码（[ZoomablePhoto]），所以两边放大、平移、双击的手感一致。
 *
 * 保留这个入口只是为了让 [PreviewScreen] 的调用点保持简单，
 * 实现上没有任何独立逻辑。
 */
@Composable
fun RegionZoomableImage(
    filePath: String,
    modifier: Modifier = Modifier,
) {
    ZoomablePhoto(source = PhotoSource.ofFile(filePath), modifier = modifier)
}
