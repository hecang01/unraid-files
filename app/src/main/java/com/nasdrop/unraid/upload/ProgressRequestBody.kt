package com.nasdrop.unraid.upload

import okhttp3.MediaType
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.File

/**
 * 带进度回调的文件请求体。contentLength 必须准确，
 * 否则 OkHttp 会退化为 chunked 编码，而 Alist 的 WebDAV 上传对此支持不佳。
 */
class ProgressRequestBody(
    private val file: File,
    private val contentType: MediaType? = null,
    private val onProgress: (sent: Long, total: Long) -> Unit
) : RequestBody() {

    override fun contentType(): MediaType? = contentType

    override fun contentLength(): Long = file.length()

    override fun writeTo(sink: BufferedSink) {
        val total = file.length()
        var sent = 0L
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                sink.write(buffer, 0, read)
                sent += read
                onProgress(sent, total)
            }
        }
        if (total == 0L) onProgress(0, 0)
    }
}
