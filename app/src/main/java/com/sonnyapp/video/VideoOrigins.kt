package com.sonnyapp.video

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Keep the source URI private. No device-specific links are embedded in the MP4. */
internal data class VideoOrigin(
    val uri: Uri, val title: String, val startMs: Long, val endMs: Long, val proxy: Boolean,
)

internal object VideoOrigins {
    private fun records(context: Context) =
        context.getSharedPreferences("video_origins", Context.MODE_PRIVATE)

    fun save(context: Context, copy: SavedCopy, uri: Uri, title: String, plan: VideoPlan): Boolean =
        runCatching {
            val data = JSONObject().put("uri", uri.toString()).put("title", title)
                .put("name", copy.name).put("start", plan.startMs).put("end", plan.endMs)
                .put("proxy", plan.format.proxy)
            records(context).edit().putString(copy.uri.toString(), data.toString()).commit()
        }.getOrDefault(false)

    suspend fun find(context: Context, uri: Uri, name: String): VideoOrigin? = withContext(Dispatchers.IO) {
        runCatching {
            val raw = records(context).getString(uri.toString(), null) ?: return@withContext null
            val data = JSONObject(raw)
            if (data.getString("name") != name) return@withContext null
            val source = Uri.parse(data.getString("uri"))
            require(source.scheme == "content" && source != uri)
            VideoOrigin(source, data.getString("title"), data.getLong("start"), data.getLong("end"), data.getBoolean("proxy"))
        }.getOrNull()
    }
}
