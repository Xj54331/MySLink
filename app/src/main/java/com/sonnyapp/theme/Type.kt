package com.sonnyapp.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * 字级集中定义：所有页面只从这里取字号，不在各页散写 9.5–11sp。
 *
 * 规格（交接文档第 6 节）：
 *  - 页标题 24sp，区标题 18sp，正文与按钮 16sp，辅助信息 14sp，非关键元数据 12sp
 *  - 等宽字**只**用于文件编号与传输数字，不再用来排正文
 *  - 使用 Android 系统中文字体（FontFamily.Default），不引入衬线/自定义字体
 */
object SonnyType {
    /** 一级页标题，如「相机」「已导入」。 */
    val pageTitle = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 32.sp,
    )

    /** 分区标题 / 弹层标题。 */
    val sectionTitle = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 18.sp,
        lineHeight = 26.sp,
    )

    /** 正文与按钮。 */
    val body = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
    )

    val bodyStrong = body.copy(fontWeight = FontWeight.Medium)

    /** 辅助说明（次要信息、表单帮助）。 */
    val aux = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    )

    /** 非关键元数据（数量、时间、状态）。 */
    val meta = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    )

    /** 文件编号 / 传输数字专用。 */
    val mono = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    )

    /** 网格格子上的极小角标（仅文件名/规格，允许低于正文）。 */
    val cellMeta = TextStyle(
        fontFamily = FontFamily.Default,
        fontSize = 11.sp,
        lineHeight = 14.sp,
    )
}

val Typography = Typography(
    bodyLarge = SonnyType.body,
    bodyMedium = SonnyType.aux,
    titleLarge = SonnyType.pageTitle,
    titleMedium = SonnyType.sectionTitle,
    labelLarge = SonnyType.body,
    labelMedium = SonnyType.aux,
    labelSmall = SonnyType.meta,
)
