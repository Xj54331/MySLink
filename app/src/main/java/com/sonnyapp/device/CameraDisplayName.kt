package com.sonnyapp.device

// 仅用于界面显示，不改变网络地址、诊断资料或缓存所用的身份信息。
private val a7r2 = Regex("""(?<![A-Za-z0-9])(?:ILCE[- ]?7RM2|[Aα]7R[ -]?(?:II|Ⅱ|2))(?![A-Za-z0-9])""", RegexOption.IGNORE_CASE)

internal fun cameraDisplayName(friendlyName: String, modelName: String): String =
    if (a7r2.containsMatchIn(modelName) || a7r2.containsMatchIn(friendlyName)) "A7R2"
    else friendlyName.ifBlank { modelName }
