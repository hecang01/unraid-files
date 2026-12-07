package com.nasdrop.unraid.webdav

import android.content.Context
import com.nasdrop.unraid.data.Prefs

/**
 * 依据当前配置提供 WebDavClient 单例；配置变化时自动重建。
 */
object DavRepo {

    @Volatile
    private var cached: WebDavClient? = null

    @Volatile
    private var signature: String = ""

    fun invalidate() {
        cached = null
        signature = ""
    }

    fun client(context: Context): WebDavClient {
        val cfg = Prefs.load(context)
        require(cfg.configured) { "尚未配置服务器地址" }
        val key = listOf(cfg.serverUrl, cfg.username, cfg.password, cfg.allowInsecure.toString())
            .joinToString("\u0000")
        cached?.let { if (signature == key) return it }
        val built = WebDavClient(cfg.serverUrl, cfg.username, cfg.password, cfg.allowInsecure)
        cached = built
        signature = key
        return built
    }

    /** 当前界面的「远程根目录」。 */
    fun root(context: Context): String = DavPath.join(Prefs.load(context).rootPath)

    /** 把 UI 中的相对路径拼接为实际远程路径。 */
    fun absolute(context: Context, relative: String): String = DavPath.join(root(context), relative)
}
