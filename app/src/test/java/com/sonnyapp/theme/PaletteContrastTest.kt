package com.sonnyapp.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 配色对比度：交接文档要求「普通小字与背景达到 4.5:1」。
 * 这里把两套主题 × 五套强调色的文字/按钮组合全算一遍，
 * 以后改色值如果压线了，测试会先拦下来，而不是等用户说看不清。
 */
class PaletteContrastTest {

    private fun channel(v: Float): Double {
        val s = v.toDouble()
        return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
    }

    private fun luminance(c: Color): Double =
        0.2126 * channel(c.red) + 0.7152 * channel(c.green) + 0.0722 * channel(c.blue)

    private fun contrast(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        val hi = maxOf(la, lb)
        val lo = minOf(la, lb)
        return (hi + 0.05) / (lo + 0.05)
    }

    private fun palettes(): List<SonnyPalette> =
        AccentTheme.entries.flatMap { listOf(sonnyPalette(false, it), sonnyPalette(true, it)) }

    private fun name(p: SonnyPalette, a: AccentTheme) = "${a.label}/${if (p.dark) "深色" else "浅色"}"

    @Test
    fun `主文字在两个表面上都达到 7 比 1`() {
        for (a in AccentTheme.entries) {
            for (p in listOf(sonnyPalette(false, a), sonnyPalette(true, a))) {
                val onBg = contrast(p.textHi, p.bg)
                val onSurface = contrast(p.textHi, p.surface)
                assertTrue("${name(p, a)} 主文字/底色 = $onBg", onBg >= 7.0)
                assertTrue("${name(p, a)} 主文字/表面 = $onSurface", onSurface >= 7.0)
            }
        }
    }

    @Test
    fun `次文字与辅助文字达到 4 点 5 比 1`() {
        for (a in AccentTheme.entries) {
            for (p in listOf(sonnyPalette(false, a), sonnyPalette(true, a))) {
                assertTrue(
                    "${name(p, a)} 次文字/底色 = ${contrast(p.textMid, p.bg)}",
                    contrast(p.textMid, p.bg) >= 4.5,
                )
                assertTrue(
                    "${name(p, a)} 次文字/表面 = ${contrast(p.textMid, p.surface)}",
                    contrast(p.textMid, p.surface) >= 4.5,
                )
                assertTrue(
                    "${name(p, a)} 辅助文字/底色 = ${contrast(p.textLo, p.bg)}",
                    contrast(p.textLo, p.bg) >= 4.5,
                )
                assertTrue(
                    "${name(p, a)} 辅助文字/表面 = ${contrast(p.textLo, p.surface)}",
                    contrast(p.textLo, p.surface) >= 4.5,
                )
            }
        }
    }

    @Test
    fun `强调色按钮上的文字达到 4 点 5 比 1`() {
        for (a in AccentTheme.entries) {
            for (p in listOf(sonnyPalette(false, a), sonnyPalette(true, a))) {
                val c = contrast(p.onAccent, p.accent)
                assertTrue("${name(p, a)} 按钮文字 = $c", c >= 4.5)
            }
        }
    }

    @Test
    fun `强调色作为文字压在底色上仍然可读`() {
        for (a in AccentTheme.entries) {
            for (p in listOf(sonnyPalette(false, a), sonnyPalette(true, a))) {
                val c = contrast(p.accent, p.bg)
                assertTrue("${name(p, a)} 强调色/底色 = $c", c >= 4.5)
            }
        }
    }

    @Test
    fun `错误色可读 且与底色区分得开`() {
        for (a in AccentTheme.entries) {
            for (p in listOf(sonnyPalette(false, a), sonnyPalette(true, a))) {
                assertTrue(
                    "${name(p, a)} 错误色/底色 = ${contrast(p.error, p.bg)}",
                    contrast(p.error, p.bg) >= 4.5,
                )
            }
        }
    }

    @Test
    fun `全屏看图的固定配色在浅色主题下同样可读`() {
        for (p in palettes()) {
            assertTrue("看图主文字", contrast(p.viewerText, p.viewerCanvas) >= 7.0)
            assertTrue("看图次文字", contrast(p.viewerTextDim, p.viewerCanvas) >= 4.5)
        }
    }

    @Test
    fun `默认颜色按明暗切换且保留旧版强调色选择`() {
        assertEquals(0xFF2056EA, sonnyPalette(false, AccentTheme.AUTO).accent.toArgb().toLong() and 0xFFFFFFFFL)
        assertEquals(0xFFFF731F, sonnyPalette(true, AccentTheme.AUTO).accent.toArgb().toLong() and 0xFFFFFFFFL)
        assertEquals(AccentTheme.PINE, AccentTheme.fromId("pine"))
        for (a in AccentTheme.entries) assertEquals(a, AccentTheme.fromId(a.id))
    }

    @Test
    fun `无效偏好回落到默认值`() {
        assertEquals(AccentTheme.AUTO, AccentTheme.fromId(null))
        assertEquals(AccentTheme.AUTO, AccentTheme.fromId("不存在的色"))
        assertEquals(AccentTheme.TERRA, AccentTheme.fromId("terra"))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromId(null))
        assertEquals(ThemeMode.DARK, ThemeMode.fromId("dark"))
    }
}
