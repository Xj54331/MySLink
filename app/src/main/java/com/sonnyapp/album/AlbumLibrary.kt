package com.sonnyapp.album

import java.util.Locale

/** 本地标识只使用完整的保存 URI，禁止用照片名、MediaStore 数字 ID 合并文件。 */
internal data class AlbumLibrary(
    val favorites: Set<String> = emptySet(),
    val groups: Map<String, Set<String>> = emptyMap(),
) {
    fun matches(key: String, favoritesOnly: Boolean, group: String?): Boolean =
        (!favoritesOnly || key in favorites) && (group == null || key in groups[group].orEmpty())

    fun nameError(input: String, previous: String? = null): String? {
        val name = input.trim()
        return when {
            name.isEmpty() -> "请输入分组名称"
            name.length > 32 -> "名称最多 32 个字符"
            name.any { it.isISOControl() } -> "名称不能包含控制字符"
            groups.keys.any { it != previous && it.equals(name, ignoreCase = true) } -> "已有同名分组"
            else -> null
        }
    }

    fun saveGroup(input: String, keys: Set<String>, previous: String? = null): AlbumLibrary {
        require(nameError(input, previous) == null)
        val retained = if (previous == null) groups else groups - previous
        return copy(groups = retained + (input.trim() to keys.toSet()))
    }

    fun toggleGroup(name: String, keys: Set<String>) =
        copy(groups = groups + (name to toggleKeys(groups.getValue(name), keys)))

    fun toggleFavorites(keys: Set<String>) = copy(favorites = toggleKeys(favorites, keys))

    fun removeFile(key: String) = copy(
        favorites = favorites - key,
        groups = groups.mapValues { (_, keys) -> if (key in keys) keys - key else keys },
    )

    fun writeChanges(old: AlbumLibrary, write: (String, Set<String>?) -> Unit) {
        if (favorites != old.favorites) write(FAVORITES, favorites)
        for (name in old.groups.keys - groups.keys) write(PREFIX + name, null)
        for ((name, keys) in groups) {
            if (keys != old.groups[name]) write(PREFIX + name, keys)
        }
    }

    companion object {
        private const val FAVORITES = "favorites"
        private const val PREFIX = "group:"

        fun read(values: Map<String, *>): AlbumLibrary {
            fun keys(value: Any?) = (value as? Set<*>)?.filterIsInstance<String>()?.toSet().orEmpty()
            val groups = values.filterKeys { it.startsWith(PREFIX) && it.length > PREFIX.length }
                .mapKeys { it.key.removePrefix(PREFIX) }.mapValues { keys(it.value) }
            return AlbumLibrary(keys(values[FAVORITES]), groups)
        }
    }
}

internal fun toggleKeys(selected: Set<String>, keys: Collection<String>): Set<String> =
    if (selected.containsAll(keys)) selected - keys.toSet() else selected + keys

internal enum class AlbumDensity(val label: String, val narrow: Int, val wide: Int) {
    LARGE("大图", 2, 4), NORMAL("标准", 3, 5), COMPACT("紧凑", 4, 7)
}

internal enum class AlbumSort(val label: String) {
    TAKEN("拍摄时间"), SAVED("导入时间"), NAME("文件名"), SIZE("文件大小")
}

internal enum class AlbumFilter(val label: String) {
    ALL("全部"), PHOTO("照片"), RAW("RAW"), VIDEO("视频"), PREVIEW("JPEG 预览"), PROXY("代理")
}

internal fun mediaMime(name: String, reported: String?): String {
    val type = reported?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
    return when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
        "arw" -> "image/x-sony-arw"
        "sr2" -> "image/x-sony-sr2"
        "srf" -> "image/x-sony-srf"
        "dng" -> "image/x-adobe-dng"
        "nef" -> "image/x-nikon-nef"
        "cr2", "cr3" -> "image/x-canon-${name.substringAfterLast('.').lowercase(Locale.ROOT)}"
        "rw2" -> "image/x-panasonic-rw2"
        "raf" -> "image/x-fuji-raf"
        "orf" -> "image/x-olympus-orf"
        "raw" -> "image/x-raw"
        "jpg", "jpeg" -> "image/jpeg"
        "heic" -> "image/heic"
        "heif", "hif" -> "image/heif"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "mp4", "m4v" -> "video/mp4"
        "mov" -> "video/quicktime"
        "mts", "m2ts", "ts" -> "video/mp2t"
        "avi" -> "video/x-msvideo"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "3gp" -> "video/3gpp"
        "mpg", "mpeg" -> "video/mpeg"
        else -> type?.takeIf { it.startsWith("video/") || it.startsWith("image/") }
            ?: "application/octet-stream"
    }
}

internal fun shareMime(types: List<String>): String {
    val first = types.firstOrNull() ?: return "*/*"
    if (types.all { it == first }) return first
    val family = first.substringBefore('/')
    return if ((family == "image" || family == "video") && types.all { it.startsWith("$family/") }) {
        "$family/*"
    } else "*/*"
}

internal fun humanSize(bytes: Long): String = when {
    bytes <= 0 -> "大小未知"
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    bytes < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
    else -> String.format(Locale.US, "%.2f GB", bytes / 1073741824.0)
}
