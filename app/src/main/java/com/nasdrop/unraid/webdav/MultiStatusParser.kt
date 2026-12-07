package com.nasdrop.unraid.webdav

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * WebDAV multistatus（207）响应解析。
 *
 * 刻意实现为纯 Kotlin、不依赖任何 Android API，以便用 JVM 单元测试覆盖真实报文。
 * 历史教训：关闭命名空间处理后 XmlPullParser.getName() 返回带前缀的限定名（D:response），
 * 若按 "response" 比较则一条都匹配不到，表现为「连接成功、目录内 0 项」。
 */
object MultiStatusParser {

    fun parse(
        xml: String,
        basePath: String,
        requestPath: String,
        skipSelf: Boolean,
        parserProvider: () -> XmlPullParser = { XmlPullParserFactory.newInstance().newPullParser() }
    ): List<DavEntry> {
        if (xml.isBlank()) return emptyList()

        val parser = parserProvider()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(xml.reader())

        val out = ArrayList<DavEntry>()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.tagName() == "response") {
                readResponse(parser, basePath, requestPath, skipSelf)?.let(out::add)
            }
            event = parser.next()
        }

        // 明明是 2xx 却不是 multistatus：多半是反代返回了登录页/错误页，给出可读提示而不是「空目录」
        if (out.isEmpty() && !xml.contains("multistatus", ignoreCase = true)) {
            throw DavException(0, "服务器未返回标准 WebDAV 响应，可能是反向代理返回了登录页或错误页")
        }
        return out
    }

    private fun readResponse(
        parser: XmlPullParser,
        basePath: String,
        requestPath: String,
        skipSelf: Boolean
    ): DavEntry? {
        var href: String? = null
        var isDirectory = false
        var size = -1L
        var modified = 0L
        var mime: String? = null
        val depth = parser.depth

        var event = parser.next()
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (parser.tagName()) {
                    "href" -> if (href == null) href = parser.nextText()
                    "collection" -> isDirectory = true
                    "getcontentlength" -> size = parser.nextText().trim().toLongOrNull() ?: -1L
                    "getcontenttype" -> mime = parser.nextText().trim().ifEmpty { null }
                    "getlastmodified" -> modified = parseHttpDate(parser.nextText().trim())
                }
            } else if (event == XmlPullParser.END_TAG &&
                parser.depth == depth && parser.tagName() == "response"
            ) {
                break
            }
            event = parser.next()
        }

        val rawHref = href ?: return null
        val relative = relativePathOf(rawHref, basePath, requestPath) ?: return null
        if (skipSelf && relative == requestPath) return null
        val name = DavPath.name(relative)
        if (name.isEmpty()) return null

        return DavEntry(
            name = name,
            path = relative,
            isDirectory = isDirectory,
            size = if (isDirectory) -1L else size,
            lastModified = modified,
            mimeType = mime
        )
    }

    /**
     * 关闭命名空间处理后 name 带前缀，这里统一剥掉再比较。
     */
    private fun XmlPullParser.tagName(): String =
        (name ?: "").substringAfter(':').lowercase(Locale.ROOT)

    /** 把服务器返回的 href 转成相对根目录的路径。 */
    private fun relativePathOf(href: String, basePath: String, requestPath: String): String? {
        val path = absolutePath(href) ?: return null

        if (path.startsWith(basePath)) {
            return decodeRelative(path.substring(basePath.length))
        }

        // 反向代理改写了路径前缀时，用请求目录做尾部对齐
        val encodedRequest = DavPath.segments(requestPath)
            .joinToString("/") { percentEncode(it) }
        if (encodedRequest.isEmpty()) return null

        val marker = "/$encodedRequest/"
        val index = path.lastIndexOf(marker)
        if (index >= 0) {
            val tail = decodeRelative(path.substring(index + marker.length))
            // 尾部对齐只拿到了子段，必须把请求目录前缀补回去，否则「unraid/appdata」会退化成「appdata」
            return DavPath.join(requestPath, tail)
        }
        if (path.endsWith("/$encodedRequest")) return DavPath.join(requestPath)
        return null
    }

    /** href 可能是绝对 URL、绝对路径或相对路径，统一取出其 encoded path 部分。 */
    private fun absolutePath(href: String): String? {
        val trimmed = href.trim()
        if (trimmed.isEmpty()) return null

        val schemeIndex = trimmed.indexOf("://")
        if (schemeIndex >= 0) {
            val afterScheme = trimmed.substring(schemeIndex + 3)
            val slash = afterScheme.indexOf('/')
            return if (slash >= 0) afterScheme.substring(slash) else "/"
        }
        return if (trimmed.startsWith("/")) trimmed else null
    }

    private fun decodeRelative(encoded: String): String {
        val tail = encoded.trim('/')
        if (tail.isEmpty()) return ""
        return tail.split('/')
            .filter { it.isNotEmpty() }
            .joinToString("/") { percentDecode(it) }
    }

    private fun percentEncode(segment: String): String {
        val builder = StringBuilder()
        for (byte in segment.toByteArray(Charsets.UTF_8)) {
            val value = byte.toInt() and 0xFF
            val char = value.toChar()
            if (char.isLetterOrDigit() || char == '-' || char == '_' || char == '.' || char == '~') {
                builder.append(char)
            } else {
                builder.append('%').append(HEX[value shr 4]).append(HEX[value and 0x0F])
            }
        }
        return builder.toString()
    }

    private fun percentDecode(input: String): String {
        if (input.indexOf('%') < 0) return input
        val out = ByteArrayOutputStream(input.length)
        var index = 0
        while (index < input.length) {
            val char = input[index]
            if (char == '%' && index + 2 < input.length) {
                val value = input.substring(index + 1, index + 3).toIntOrNull(16)
                if (value != null) {
                    out.write(value)
                    index += 3
                    continue
                }
            }
            val bytes = char.toString().toByteArray(Charsets.UTF_8)
            out.write(bytes, 0, bytes.size)
            index++
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    private fun parseHttpDate(value: String): Long {
        if (value.isEmpty()) return 0L
        return runCatching {
            SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).parse(value)?.time ?: 0L
        }.getOrDefault(0L)
    }

    private const val HEX = "0123456789ABCDEF"
}
