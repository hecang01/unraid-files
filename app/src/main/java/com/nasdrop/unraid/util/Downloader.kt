package com.nasdrop.unraid.util

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.nasdrop.unraid.webdav.WebDavClient
import java.io.File

/**
 * 下载远程文件：API 29+ 走 MediaStore（免存储权限），旧系统落到公共 Downloads 目录并走 FileProvider。
 */
object Downloader {

    private const val FOLDER = "UnraidFiles"

    fun download(context: Context, client: WebDavClient, remotePath: String, name: String): Uri {
        client.open(remotePath).use { response ->
            val body = response.body ?: error("服务器返回空内容")
            val mime = response.header("Content-Type")?.substringBefore(';')?.trim()
                ?.takeIf { it.isNotEmpty() } ?: "application/octet-stream"

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: error("无法在下载目录创建文件")
                resolver.openOutputStream(uri)?.use { output ->
                    body.byteStream().use { input -> input.copyTo(output, 64 * 1024) }
                } ?: error("无法写入下载文件")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                return uri
            }

            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                FOLDER
            ).apply { mkdirs() }
            val file = File(dir, name)
            file.outputStream().use { output -> body.byteStream().use { it.copyTo(output, 64 * 1024) } }
            return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }
    }
}
