package com.nasdrop.unraid.util

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 把外部 App（微信、QQ、浏览器…）分享进来的 content:// 转成本地临时文件。
 *
 * 采用「先落盘再上传」的原因：share intent 授予的 URI 读权限随接收 Activity 生命周期结束而失效，
 * 直接在后台上传服务里读会偶发 SecurityException，落盘后行为稳定且可重试。
 */
object Ingest {

    data class Payload(val file: File, val name: String)

    fun fromUris(context: Context, uris: List<Uri>, onProgress: (Int, Int) -> Unit = { _, _ -> }): List<Payload> {
        if (uris.isEmpty()) return emptyList()
        val batchDir = File(context.cacheDir, "incoming/" + System.currentTimeMillis())
        batchDir.mkdirs()
        val result = ArrayList<Payload>()
        uris.forEachIndexed { index, uri ->
            onProgress(index, uris.size)
            runCatching { copyOne(context, uri, batchDir) }.getOrNull()?.let(result::add)
        }
        onProgress(uris.size, uris.size)
        return result
    }

    fun fromText(context: Context, text: String): Payload? {
        if (text.isBlank()) return null
        val batchDir = File(context.cacheDir, "incoming/" + System.currentTimeMillis()).apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(batchDir, "分享文本_$stamp.txt")
        file.writeText(text, Charsets.UTF_8)
        return Payload(file, file.name)
    }

    private fun copyOne(context: Context, uri: Uri, dir: File): Payload? {
        val resolver = context.contentResolver
        val name = sanitize(displayName(resolver, uri))
        var target = File(dir, name)
        var index = 1
        while (target.exists()) {
            val dot = name.lastIndexOf('.')
            val base = if (dot > 0) name.substring(0, dot) else name
            val ext = if (dot > 0) name.substring(dot) else ""
            target = File(dir, "${base}_${index++}$ext")
        }
        resolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
        } ?: return null
        return if (target.length() > 0) Payload(target, target.name) else null
    }

    private fun displayName(resolver: ContentResolver, uri: Uri): String {
        var name: String? = null
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && cursor.columnCount > 0) name = cursor.getString(0)
            }
        }
        return name?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: "shared_file"
    }

    fun sanitize(name: String): String {
        val cleaned = name.replace(Regex("""[\\/:*?"<>|\r\n\t]"""), "_").trim()
        val trimmed = if (cleaned.length > 180) cleaned.takeLast(180) else cleaned
        return trimmed.ifBlank { "shared_file" }
    }
}
