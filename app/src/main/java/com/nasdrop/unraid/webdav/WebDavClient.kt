package com.nasdrop.unraid.webdav

import android.net.Uri
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.IOException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

class DavException(val code: Int, msg: String) : IOException(msg)

/**
 * 极简 WebDAV 客户端，仅实现本 App 需要的 6 个动词：
 * PROPFIND / MKCOL / PUT / GET / DELETE / MOVE。
 *
 * 之所以不引入 dav4jvm、sardine 等库：Alist 暴露的 WebDAV 只需标准动词与 Basic 认证，
 * 自实现约 250 行即可覆盖，且避免额外的依赖体积与版本漂移。
 */
class WebDavClient(
    serverUrl: String,
    private val username: String,
    private val password: String,
    allowInsecure: Boolean = false
) {

    private val base: HttpUrl
    private val http: OkHttpClient

    init {
        var url = serverUrl.trim()
        require(url.isNotEmpty()) { "服务器地址为空" }
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
            url = "https://$url"
        }
        if (!url.endsWith("/")) url += "/"
        base = url.toHttpUrl()
        http = buildClient(allowInsecure)
    }

    // ---------------------------------------------------------------- 公共操作

    /** 列出目录下的一级子项（Depth: 1）。目录 URL 必须带尾斜杠，Alist 才会返回子项。 */
    fun list(path: String): List<DavEntry> {
        val request = Request.Builder()
            .url(urlFor(path, directory = true))
            .method("PROPFIND", PROPFIND_BODY.toRequestBody(XML))
            .header("Depth", "1")
            .build()
        http.newCall(request).execute().use { response ->
            ensureOk(response, "读取目录")
            val xml = response.body?.string().orEmpty()
            return parseMultiStatus(xml, DavPath.join(path))
        }
    }

    /** 查询单个路径；不存在返回 null。 */
    fun stat(path: String): DavEntry? {
        val request = Request.Builder()
            .url(urlFor(path))
            .method("PROPFIND", PROPFIND_BODY.toRequestBody(XML))
            .header("Depth", "0")
            .build()
        http.newCall(request).execute().use { response ->
            if (response.code == 404) return null
            ensureOk(response, "查询路径")
            val xml = response.body?.string().orEmpty()
            return parseMultiStatus(xml, DavPath.join(path)).firstOrNull()
        }
    }

    fun exists(path: String): Boolean = stat(path) != null

    /** 创建集合（目录）。已存在时静默通过。 */
    fun mkcol(path: String) {
        val request = Request.Builder()
            .url(urlFor(path, directory = true))
            .method("MKCOL", null)
            .build()
        http.newCall(request).execute().use { response ->
            if (response.isSuccessful || response.code == 405) return
            throw DavException(response.code, "创建目录失败（HTTP ${response.code}）")
        }
    }

    fun delete(path: String) {
        val request = Request.Builder()
            .url(urlFor(path))
            .delete()
            .build()
        http.newCall(request).execute().use { response ->
            if (response.isSuccessful || response.code == 404) return
            throw DavException(response.code, "删除失败（HTTP ${response.code}）")
        }
    }

    /** 重命名 / 移动（同服务器内 MOVE）。 */
    fun move(from: String, to: String) {
        val request = Request.Builder()
            .url(urlFor(from))
            .method("MOVE", null)
            .header("Destination", urlFor(to).toString())
            .header("Overwrite", "T")
            .build()
        http.newCall(request).execute().use { response ->
            if (response.isSuccessful) return
            throw DavException(response.code, "重命名失败（HTTP ${response.code}）")
        }
    }

    /** 上传。RequestBody 必须能给出 contentLength，Alist 不接受 chunked 上传。 */
    fun put(path: String, body: RequestBody) {
        val request = Request.Builder()
            .url(urlFor(path))
            .put(body)
            .build()
        http.newCall(request).execute().use { response ->
            if (response.isSuccessful) return
            throw DavException(response.code, "上传失败（HTTP ${response.code}）")
        }
    }

    /** 下载，调用方负责关闭 Response。 */
    fun open(path: String): Response {
        val request = Request.Builder()
            .url(urlFor(path))
            .get()
            .build()
        val response = http.newCall(request).execute()
        if (!response.isSuccessful) {
            val code = response.code
            response.close()
            throw DavException(code, "下载失败（HTTP $code）")
        }
        return response
    }

    // ---------------------------------------------------------------- 内部实现

    private fun urlFor(path: String, directory: Boolean = false): HttpUrl {
        val prefix = base.encodedPath
        val body = DavPath.segments(path).joinToString("/") { Uri.encode(it) }
        val full = when {
            body.isEmpty() -> prefix
            directory -> prefix + body + "/"
            else -> prefix + body
        }
        return base.newBuilder().encodedPath(full).build()
    }

    private fun ensureOk(response: Response, action: String) {
        if (response.isSuccessful) return
        throw when (response.code) {
            401, 403 -> DavException(401, "认证失败，请检查用户名与密码")
            404 -> DavException(404, "路径不存在")
            else -> DavException(response.code, "$action 失败（HTTP ${response.code}）")
        }
    }

    private fun buildClient(allowInsecure: Boolean): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.MINUTES)
            .callTimeout(0, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .addInterceptor { chain ->
                val original = chain.request()
                val request = original.newBuilder()
                    .header("Authorization", Credentials.basic(username, password, Charsets.UTF_8))
                    .header("User-Agent", "UnraidDrop/1.0 (Android)")
                    .build()
                chain.proceed(request)
            }

        if (allowInsecure) {
            val trustManager = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val sslContext = SSLContext.getInstance("TLS")
            sslContext.init(null, arrayOf(trustManager), SecureRandom())
            builder.sslSocketFactory(sslContext.socketFactory, trustManager)
            builder.hostnameVerifier { _, _ -> true }
        }
        return builder.build()
    }

    private fun parseMultiStatus(xml: String, dirPath: String): List<DavEntry> {
        if (xml.isBlank()) return emptyList()
        val parser = XmlPullParserFactory.newInstance().newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(xml.reader())

        val out = ArrayList<DavEntry>()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name.equals("response", true)) {
                parseResponse(parser, dirPath)?.let { out.add(it) }
            }
            event = parser.next()
        }
        return out
    }

    private fun parseResponse(parser: XmlPullParser, dirPath: String): DavEntry? {
        var href: String? = null
        var isDirectory = false
        var size = -1L
        var modified = 0L
        var mime: String? = null
        val depth = parser.depth

        var event = parser.next()
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (parser.name.lowercase(Locale.ROOT)) {
                    "href" -> if (href == null) href = parser.nextText()
                    "collection" -> isDirectory = true
                    "getcontentlength" -> size = parser.nextText().trim().toLongOrNull() ?: -1L
                    "getcontenttype" -> mime = parser.nextText().trim().ifEmpty { null }
                    "getlastmodified" -> modified = parseHttpDate(parser.nextText().trim())
                }
            } else if (event == XmlPullParser.END_TAG &&
                parser.depth == depth && parser.name.equals("response", true)
            ) {
                break
            }
            event = parser.next()
        }

        val rawHref = href ?: return null
        val rel = relativePathOf(rawHref) ?: return null
        if (rel == dirPath) return null
        val name = DavPath.name(rel)
        if (name.isEmpty()) return null
        return DavEntry(
            name = name,
            path = rel,
            isDirectory = isDirectory,
            size = if (isDirectory) -1L else size,
            lastModified = modified,
            mimeType = mime
        )
    }

    /** 把服务器返回的 href 转成相对根目录的路径。 */
    private fun relativePathOf(href: String): String? {
        val resolved = base.resolve(href) ?: return null
        val encodedFull = resolved.encodedPath
        val encodedBase = base.encodedPath
        if (!encodedFull.startsWith(encodedBase)) return null
        val tail = encodedFull.substring(encodedBase.length).trim('/')
        if (tail.isEmpty()) return ""
        return tail.split('/')
            .filter { it.isNotEmpty() }
            .joinToString("/") { Uri.decode(it) }
    }

    private fun parseHttpDate(value: String): Long {
        if (value.isEmpty()) return 0L
        return runCatching {
            SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).parse(value)?.time ?: 0L
        }.getOrDefault(0L)
    }

    companion object {
        private val XML = "application/xml; charset=utf-8".toMediaType()

        private const val PROPFIND_BODY = """<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:">
  <d:prop>
    <d:displayname/>
    <d:resourcetype/>
    <d:getcontentlength/>
    <d:getlastmodified/>
    <d:getcontenttype/>
  </d:prop>
</d:propfind>"""
    }
}
