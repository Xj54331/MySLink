package com.sonnyapp.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

/*
 * 配色系统：**明暗两套 × 五套强调色**。
 *
 * 背景 / 表面 / 文字是中性色（雾白或中性墨），强调色只管主操作与选中态 ——
 * 照片始终保持原始颜色，界面不抢画面。
 *
 * 旧的 `Ink0`、`TextHi`、`Accent` 等名字仍然保留，但改成了**可组合属性**：
 * 值随主题变化，调用点无需改动。代价是它们只能在 @Composable 里读
 * （可组合函数的默认参数算），非可组合代码请显式接收 Color 参数。
 */

/** 五套强调色。浅色主题用深一档的实色，深色主题用亮一档的实色。 */
enum class AccentTheme(
    val id: String,
    val label: String,
    val light: Color,
    val dark: Color,
) {
    AUTO("auto", "默认", Color(0xFF2056EA), Color(0xFFFF731F)),
    PINE("pine", "海松绿", Color(0xFF006A60), Color(0xFF66DBBD)),
    BLUE("blue", "海蓝", Color(0xFF2759A5), Color(0xFFA9C7FF)),
    PURPLE("purple", "雾紫", Color(0xFF704789), Color(0xFFDCB1F3)),
    TERRA("terra", "赤陶", Color(0xFF8C481F), Color(0xFFFFB58A));

    companion object {
        fun fromId(id: String?): AccentTheme = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

/** 显示模式。手动选择不随系统变化；「跟随系统」实时跟随。 */
enum class ThemeMode(val id: String, val label: String) {
    SYSTEM("system", "跟随系统"),
    LIGHT("light", "浅色"),
    DARK("dark", "深色");

    companion object {
        fun fromId(id: String?): ThemeMode = entries.firstOrNull { it.id == id } ?: SYSTEM
    }
}

/**
 * 一整套语义颜色。
 *
 * 页面只读语义名，不直接写十六进制 —— 加一套主题只需要在这里补一段。
 */
@Immutable
data class SonnyPalette(
    val dark: Boolean,
    /** 页面底色。 */
    val bg: Color,
    /** 卡片 / 底栏表面。 */
    val surface: Color,
    /** 次级表面（未选中胶囊、缩略图占位）。 */
    val surfaceAlt: Color,
    /** 描边 / 分隔。 */
    val outline: Color,
    val textHi: Color,
    val textMid: Color,
    val textLo: Color,
    /** 主操作与选中态。 */
    val accent: Color,
    /** 压在强调色底上的文字。 */
    val onAccent: Color,
    val accentPressed: Color,
    val ok: Color,
    val warn: Color,
    val error: Color,
    /** 强调色的极浅衬底（错误提示、选中底色）。 */
    val errorSoft: Color,
    val accentSoft: Color,
    /** 照片上的浮层：始终暗色，与主题无关，保证在高亮白照片上也看得清。 */
    val scrimTop: Color,
    val scrimBottom: Color,
    /** 全屏看图的中性近黑画布。 */
    val viewerCanvas: Color,
    /** 全屏看图上的按钮衬底与文字。 */
    val viewerChip: Color,
    val viewerText: Color,
    val viewerTextDim: Color,
)

/** 明暗两套中性色 + 传入的强调色。 */
fun sonnyPalette(dark: Boolean, accentTheme: AccentTheme): SonnyPalette {
    val accent = if (dark) accentTheme.dark else accentTheme.light
    val onAccent = if (dark) Color(0xFF0D0D10) else Color.White
    return if (dark) {
        SonnyPalette(
            dark = true,
            bg = Color(0xFF0B0C0E),
            surface = Color(0xFF141518),
            surfaceAlt = Color(0xFF202226),
            outline = Color(0xFF34363B),
            textHi = Color(0xFFF7F8FA),
            textMid = Color(0xFFC4C6CD),
            textLo = Color(0xFFA0A4AE),
            accent = accent,
            onAccent = onAccent,
            accentPressed = lerp(accent, Color.Black, 0.22f),
            ok = Color(0xFF7BC96F),
            warn = Color(0xFFD9A441),
            error = Color(0xFFE2574C),
            errorSoft = Color(0xFFE2574C).copy(alpha = 0.13f),
            accentSoft = accent.copy(alpha = 0.14f),
            scrimTop = Color(0xCC000000),
            scrimBottom = Color(0xB3000000),
            viewerCanvas = Color(0xFF08080A),
            viewerChip = Color(0x66000000),
            viewerText = Color(0xFFF2F4F3),
            viewerTextDim = Color(0xFFA8B2AE),
        )
    } else {
        SonnyPalette(
            dark = false,
            bg = Color(0xFFF9FAFE),
            surface = Color(0xFFFFFFFF),
            surfaceAlt = Color(0xFFEEF1F8),
            outline = Color(0xFFDDE2EF),
            textHi = Color(0xFF101932),
            textMid = Color(0xFF46516A),
            textLo = Color(0xFF606B81),
            accent = accent,
            onAccent = onAccent,
            accentPressed = lerp(accent, Color.Black, 0.18f),
            ok = Color(0xFF2E7D4F),
            warn = Color(0xFF8A5A00),
            error = Color(0xFFB3261E),
            errorSoft = Color(0xFFB3261E).copy(alpha = 0.10f),
            accentSoft = accent.copy(alpha = 0.12f),
            scrimTop = Color(0xCC000000),
            scrimBottom = Color(0xB3000000),
            viewerCanvas = Color(0xFF08080A),
            viewerChip = Color(0x66000000),
            viewerText = Color(0xFFF2F4F3),
            viewerTextDim = Color(0xFFA8B2AE),
        )
    }
}

internal val LocalSonnyPalette = staticCompositionLocalOf {
    sonnyPalette(dark = true, accentTheme = AccentTheme.AUTO)
}

/* ------------------------------------------------------------------ *
 * 兼容层：页面里原来的 Ink0 / TextHi / Accent 等名字继续可用。
 * 只能在 @Composable 上下文读取（默认参数也算）。
 * ------------------------------------------------------------------ */

/** 页面底色。 */
val Ink0: Color
    @Composable @ReadOnlyComposable get() = LocalSonnyPalette.current.bg

/** 卡片 / 底栏表面。 */
val Ink1: Color
    @Composable @ReadOnlyComposable get() = LocalSonnyPalette.current.surface

/** 次级表面。 */
val Ink2: Color
    @Composable @ReadOnlyComposable get() = LocalSonnyPalette.current.surfaceAlt

/** 描边 / 占位底色。 */
val Ink3: Color
    @Composable @ReadOnlyComposable get() = LocalSonnyPalette.current.outline

val TextHi: Color
    @Composable @ReadOnlyComposable get() = LocalSonnyPalette.current.textHi

val TextMid: Color
    @Composable @ReadOnlyComposable get() = LocalSonnyPalette.current.textMid

val TextLo: Color
    @Composable @ReadOnlyComposable get() = LocalSonnyPalette.current.textLo

/** 主操作与选中态。 */
val Accent: Color
    @Composable @ReadOnlyComposable get() = LocalSonnyPalette.current.accent

/** 压在强调色底上的文字（浅色主题白字，深色主题墨绿黑字）。 */
val OnAccent: Color
    @Composable @ReadOnlyComposable get() = LocalSonnyPalette.current.onAccent

val AccentPressed: Color
    @Composable @ReadOnlyComposable get() = LocalSonnyPalette.current.accentPressed

val AccentSoft: Color
    @Composable @ReadOnlyComposable get() = LocalSonnyPalette.current.accentSoft

val OkGreen: Color
    @Composable @ReadOnlyComposable get() = LocalSonnyPalette.current.ok

val WarnAmber: Color
    @Composable @ReadOnlyComposable get() = LocalSonnyPalette.current.warn

val ErrorRed: Color
    @Composable @ReadOnlyComposable get() = LocalSonnyPalette.current.error

val ErrorSoft: Color
    @Composable @ReadOnlyComposable get() = LocalSonnyPalette.current.errorSoft

/** 照片顶部压暗层（始终暗色）。 */
val ScrimTop: Color
    @Composable @ReadOnlyComposable get() = LocalSonnyPalette.current.scrimTop

/** 照片底部压暗层（始终暗色）。 */
val ScrimBottom: Color
    @Composable @ReadOnlyComposable get() = LocalSonnyPalette.current.scrimBottom

/** 全屏看图的中性近黑画布。 */
val ViewerCanvas: Color
    @Composable @ReadOnlyComposable get() = LocalSonnyPalette.current.viewerCanvas

/** 全屏看图上的按钮衬底。 */
val ViewerChip: Color
    @Composable @ReadOnlyComposable get() = LocalSonnyPalette.current.viewerChip

/** 全屏看图上的主文字。 */
val ViewerText: Color
    @Composable @ReadOnlyComposable get() = LocalSonnyPalette.current.viewerText

/** 全屏看图上的次文字。 */
val ViewerTextDim: Color
    @Composable @ReadOnlyComposable get() = LocalSonnyPalette.current.viewerTextDim
