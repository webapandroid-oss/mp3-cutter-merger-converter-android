package com.abdullah.mp3.cutter.data

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.abdullah.mp3.cutter.model.ExportedAudio
import com.abdullah.mp3.cutter.model.OperationType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class ExportsRepository(private val context: Context) {

    private val indexFile: File
        get() = File(context.filesDir, "exports_index.json")

    suspend fun loadAll(): List<ExportedAudio> = withContext(Dispatchers.IO) {
        if (!indexFile.exists()) return@withContext emptyList()
        runCatching {
            val arr = JSONArray(indexFile.readText())
            val list = mutableListOf<ExportedAudio>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val internalPath = obj.getString("internalFilePath")
                val file = File(internalPath)
                if (file.exists()) {
                    list += ExportedAudio(
                        id = obj.getString("id"),
                        fileName = obj.getString("fileName"),
                        internalFilePath = internalPath,
                        mediaStoreUri = obj.optString("mediaStoreUri").takeIf { it.isNotBlank() },
                        formatLabel = obj.getString("formatLabel"),
                        mimeType = obj.getString("mimeType"),
                        durationMs = obj.getLong("durationMs"),
                        sizeBytes = file.length(),
                        createdAtMs = obj.getLong("createdAtMs"),
                        operationType = OperationType.valueOf(obj.getString("operationType"))
                    )
                }
            }
            list.sortedByDescending { it.createdAtMs }
        }.getOrDefault(emptyList())
    }

    suspend fun addExports(newItems: List<ExportedAudio>): List<ExportedAudio> = withContext(Dispatchers.IO) {
        val current = loadAll().toMutableList()
        current.addAll(0, newItems)
        saveIndex(current)
        current
    }

    suspend fun deleteExport(item: ExportedAudio): List<ExportedAudio> = withContext(Dispatchers.IO) {
        runCatching { File(item.internalFilePath).delete() }
        item.mediaStoreUri?.let { uriStr ->
            runCatching {
                context.contentResolver.delete(Uri.parse(uriStr), null, null)
            }
        }
        val updated = loadAll().filterNot { it.id == item.id }
        saveIndex(updated)
        updated
    }

    private fun saveIndex(items: List<ExportedAudio>) {
        val arr = JSONArray()
        items.forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("fileName", item.fileName)
                    put("internalFilePath", item.internalFilePath)
                    put("mediaStoreUri", item.mediaStoreUri ?: "")
                    put("formatLabel", item.formatLabel)
                    put("mimeType", item.mimeType)
                    put("durationMs", item.durationMs)
                    put("sizeBytes", item.sizeBytes)
                    put("createdAtMs", item.createdAtMs)
                    put("operationType", item.operationType.name)
                }
            )
        }
        indexFile.writeText(arr.toString())
    }
}
