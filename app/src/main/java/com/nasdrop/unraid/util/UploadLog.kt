package com.nasdrop.unraid.util

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 上传链路的轻量日志。分享触发的上传没有界面，出问题时只能靠日志定位，
 * 因此把关键步骤与异常都落到 filesDir/upload.log，设置页可直接查看。
 */
object UploadLog {

    private const val FILE_NAME = "upload.log"
    private const val MAX_BYTES = 256 * 1024L
    private val FORMAT = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)

    @Synchronized
    fun append(context: Context, message: String) {
        runCatching {
            val file = File(context.filesDir, FILE_NAME)
            if (file.exists() && file.length() > MAX_BYTES) file.delete()
            val line = FORMAT.format(Date()) + "  " + message + "\n"
            file.appendText(line, Charsets.UTF_8)
        }
    }

    fun read(context: Context): String = runCatching {
        File(context.filesDir, FILE_NAME).takeIf { it.exists() }?.readText(Charsets.UTF_8).orEmpty()
    }.getOrDefault("")

    fun clear(context: Context) {
        runCatching { File(context.filesDir, FILE_NAME).delete() }
    }
}
