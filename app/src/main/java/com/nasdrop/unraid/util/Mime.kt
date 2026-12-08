package com.nasdrop.unraid.util

import android.webkit.MimeTypeMap

/** 上传时按扩展名给出 Content-Type：部分网盘后端缺省类型会直接拒绝写入。 */
object Mime {

    fun of(fileName: String): String {
        val extension = fileName.substringAfterLast('.', "").lowercase()
        if (extension.isEmpty()) return "application/octet-stream"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
            ?: "application/octet-stream"
    }
}
