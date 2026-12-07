package com.nasdrop.unraid.webdav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kxml2.io.KXmlParser

/**
 * 用 Alist（Go x/net/webdav）真实报文形态验证解析：
 * - 元素带 D: 前缀
 * - href 为百分号编码的绝对路径
 * - Depth:1 需跳过自身，Depth:0 必须返回自身
 */
class MultiStatusParserTest {

    private fun parser() = KXmlParser()

    private val alistListing = """<?xml version="1.0" encoding="UTF-8"?>
<D:multistatus xmlns:D="DAV:">
  <D:response>
    <D:href>/dav/unraid/</D:href>
    <D:propstat>
      <D:prop>
        <D:displayname>unraid</D:displayname>
        <D:resourcetype><D:collection/></D:resourcetype>
        <D:getlastmodified>Tue, 02 Dec 2025 10:00:00 GMT</D:getlastmodified>
      </D:prop>
      <D:status>HTTP/1.1 200 OK</D:status>
    </D:propstat>
  </D:response>
  <D:response>
    <D:href>/dav/unraid/appdata/</D:href>
    <D:propstat>
      <D:prop>
        <D:displayname>appdata</D:displayname>
        <D:resourcetype><D:collection/></D:resourcetype>
      </D:prop>
      <D:status>HTTP/1.1 200 OK</D:status>
    </D:propstat>
  </D:response>
  <D:response>
    <D:href>/dav/unraid/%E5%BE%AE%E4%BF%A1%E5%9B%BE%E7%89%87.jpg</D:href>
    <D:propstat>
      <D:prop>
        <D:displayname>微信图片.jpg</D:displayname>
        <D:resourcetype/>
        <D:getcontentlength>12345</D:getcontentlength>
        <D:getcontenttype>image/jpeg</D:getcontenttype>
        <D:getlastmodified>Tue, 02 Dec 2025 10:00:00 GMT</D:getlastmodified>
      </D:prop>
      <D:status>HTTP/1.1 200 OK</D:status>
    </D:propstat>
  </D:response>
</D:multistatus>"""

    @Test
    fun `列出目录时跳过自身并解析出子项`() {
        val entries = MultiStatusParser.parse(alistListing, "/dav/", "unraid", skipSelf = true, parserProvider = ::parser)

        assertEquals(2, entries.size)
        assertEquals(listOf("appdata", "微信图片.jpg"), entries.map { it.name }.sorted())
        assertEquals(listOf("unraid/appdata", "unraid/微信图片.jpg"), entries.map { it.path }.sorted())
    }

    @Test
    fun `目录与文件属性识别正确`() {
        val entries = MultiStatusParser.parse(alistListing, "/dav/", "unraid", skipSelf = true, parserProvider = ::parser)
        val dir = entries.first { it.name == "appdata" }
        val file = entries.first { it.name == "微信图片.jpg" }

        assertTrue(dir.isDirectory)
        assertEquals(-1L, dir.size)

        assertFalse(file.isDirectory)
        assertEquals(12345L, file.size)
        assertEquals("image/jpeg", file.mimeType)
        assertTrue(file.lastModified > 0L)
    }

    @Test
    fun `Depth为0时必须返回自身`() {
        val entries = MultiStatusParser.parse(alistListing, "/dav/", "unraid", skipSelf = false, parserProvider = ::parser)

        assertEquals(3, entries.size)
        assertTrue(entries.any { it.path == "unraid" && it.isDirectory })
    }

    @Test
    fun `反代改写前缀时按请求目录尾部对齐`() {
        val entries = MultiStatusParser.parse(alistListing, "/alist/dav/", "unraid", skipSelf = true, parserProvider = ::parser)

        assertEquals(2, entries.size)
        assertEquals(listOf("unraid/appdata", "unraid/微信图片.jpg"), entries.map { it.path }.sorted())
    }

    @Test
    fun `根目录列表`() {
        val xml = """<?xml version="1.0"?>
<D:multistatus xmlns:D="DAV:">
  <D:response><D:href>/dav/</D:href><D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>
  <D:response><D:href>/dav/unraid/</D:href><D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>
</D:multistatus>"""

        val entries = MultiStatusParser.parse(xml, "/dav/", "", skipSelf = true, parserProvider = ::parser)
        assertEquals(1, entries.size)
        assertEquals("unraid", entries.first().name)
    }

    @Test
    fun `非 multistatus 响应给出明确错误`() {
        val html = "<html><body>login required</body></html>"
        val error = assertThrows(DavException::class.java) {
            MultiStatusParser.parse(html, "/dav/", "", skipSelf = true, parserProvider = ::parser)
        }
        assertTrue(error.message.orEmpty().contains("WebDAV"))
    }
}
