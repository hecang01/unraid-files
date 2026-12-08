package com.nasdrop.unraid.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.nasdrop.unraid.webdav.DavRepo

data class Config(
    val serverUrl: String = "",
    val username: String = "",
    val password: String = "",
    val rootPath: String = "",
    val uploadDir: String = "wechat-in",
    val allowInsecure: Boolean = false
) {
    val configured: Boolean get() = serverUrl.isNotBlank()
}

/**
 * 配置存储：普通字段放 SharedPreferences，密码放 Keystore 支持的 EncryptedSharedPreferences。
 * 若设备 Keystore 异常，退化为普通存储以保证 App 可用（会在设置页提示风险）。
 */
object Prefs {

    private const val NAME = "unraiddrop"
    private const val SECURE_NAME = "unraiddrop_secure"
    private const val KEY_PASSWORD = "password"

    @Volatile
    private var securePrefs: SharedPreferences? = null

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    private fun secure(context: Context): SharedPreferences? {
        securePrefs?.let { return it }
        return try {
            val masterKey = MasterKey.Builder(context.applicationContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context.applicationContext,
                SECURE_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            ).also { securePrefs = it }
        } catch (t: Throwable) {
            null
        }
    }

    fun load(context: Context): Config {
        val p = prefs(context)
        val password = secure(context)?.getString(KEY_PASSWORD, null)
            ?: p.getString("password_fallback", "").orEmpty()
        return Config(
            serverUrl = p.getString("server", "").orEmpty(),
            username = p.getString("user", "").orEmpty(),
            password = password,
            rootPath = p.getString("root", "").orEmpty(),
            uploadDir = p.getString("upload_dir", "wechat-in").orEmpty(),
            allowInsecure = p.getBoolean("insecure", false)
        )
    }

    fun save(context: Context, config: Config) {        prefs(context).edit()
            .putString("server", config.serverUrl)
            .putString("user", config.username)
            .putString("root", config.rootPath)
            .putString("upload_dir", config.uploadDir)
            .putBoolean("insecure", config.allowInsecure)
            .apply()

        val secure = secure(context)
        if (secure != null) {
            secure.edit().putString(KEY_PASSWORD, config.password).apply()
        } else {
            prefs(context).edit().putString("password_fallback", config.password).apply()
        }
        DavRepo.invalidate()
    }

    /** 只改「默认转发保存目录」，不动服务器与账号。 */
    fun updateUploadDir(context: Context, dir: String) {
        val current = load(context)
        if (current.uploadDir == dir) return
        save(context, current.copy(uploadDir = dir))
    }

    /**
     * 严格 WAF（如 Coraza/CRS 920420）会拒绝非表单类型的请求体，导致 WebDAV PUT 403。
     * 一旦探测到，就长期改用表单类型发送，避免每次上传都先失败一轮。
     */
    fun forceFormContentType(context: Context): Boolean =
        prefs(context).getBoolean("force_form_ct", false)

    fun setForceFormContentType(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("force_form_ct", value).apply()
    }
}
