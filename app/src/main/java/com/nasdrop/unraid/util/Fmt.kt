package com.nasdrop.unraid.util

import com.nasdrop.unraid.webdav.DavException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.net.ssl.SSLException

object Fmt {

    fun size(bytes: Long): String {
        if (bytes < 0) return ""
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble() / 1024.0
        var index = 0
        while (value >= 1024 && index < units.size - 1) {
            value /= 1024.0
            index++
        }
        return if (value >= 100) String.format(Locale.US, "%.0f %s", value, units[index])
        else String.format(Locale.US, "%.1f %s", value, units[index])
    }

    fun date(timestamp: Long): String {
        if (timestamp <= 0L) return ""
        val pattern = if (isSameYear(timestamp)) "MM-dd HH:mm" else "yyyy-MM-dd"
        return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(timestamp))
    }

    private fun isSameYear(timestamp: Long): Boolean {
        val now = SimpleDateFormat("yyyy", Locale.US).format(Date())
        val then = SimpleDateFormat("yyyy", Locale.US).format(Date(timestamp))
        return now == then
    }

    fun subtitle(isDirectory: Boolean, size: Long, modified: Long): String {
        val parts = mutableListOf<String>()
        if (!isDirectory) size(size).takeIf { it.isNotEmpty() }?.let(parts::add)
        if (isDirectory) parts.add("文件夹")
        date(modified).takeIf { it.isNotEmpty() }?.let(parts::add)
        return parts.joinToString(" · ")
    }
}

fun Throwable.friendly(): String = when (this) {
    is DavException -> when (code) {
        401 -> "认证失败，请检查用户名与密码"
        403 -> "服务器拒绝写入（403）：该 Alist 存储可能是只读，或此账号没有该目录的上传权限"
        404 -> "路径不存在"
        405 -> "服务器不允许该操作（405）"
        507 -> "服务器空间不足"
        else -> message ?: "HTTP $code"
    }
    is UnknownHostException -> "域名无法解析，请检查地址或网络"
    is SocketTimeoutException -> "连接超时，请检查网络或反向代理"
    is SSLException -> "证书校验失败，可在设置中开启「允许自签名证书」"
    is ConnectException -> "无法连接服务器"
    is IllegalArgumentException -> message ?: "参数错误"
    else -> message ?: javaClass.simpleName
}
