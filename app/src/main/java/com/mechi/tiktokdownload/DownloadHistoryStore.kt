package com.mechi.tiktokdownload

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

object DownloadHistoryStore {

    private const val PREFS_NAME = "mechi_history"
    private const val KEY_ITEMS = "items_json"
    private const val MAX_ITEMS = 50

    fun load(context: Context): List<DownloadedItem> {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_ITEMS, null)
            ?: return emptyList()

        return runCatching {
            val arr = JSONArray(raw)
            val result = mutableListOf<DownloadedItem>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val uriStr = obj.optString("uri")
                val fileName = obj.optString("fileName")
                val mimeType = obj.optString("mimeType")
                val sizeBytes = obj.optLong("sizeBytes", 0L)
                if (uriStr.isNotBlank() && fileName.isNotBlank()) {
                    result.add(
                        DownloadedItem(
                            uri = Uri.parse(uriStr),
                            fileName = fileName,
                            sizeBytes = sizeBytes,
                            mimeType = mimeType.ifBlank { "video/mp4" }
                        )
                    )
                }
            }
            result
        }.getOrDefault(emptyList())
    }

    fun save(context: Context, items: List<DownloadedItem>) {
        val arr = JSONArray()
        items.take(MAX_ITEMS).forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("uri", item.uri.toString())
                    put("fileName", item.fileName)
                    put("sizeBytes", item.sizeBytes)
                    put("mimeType", item.mimeType)
                }
            )
        }
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ITEMS, arr.toString())
            .apply()
    }
}
