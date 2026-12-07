package com.nasdrop.unraid.webdav

/**
 * WebDAV 条目。path 为相对「远程根目录」的路径，使用 / 分隔，且不带前导/尾随斜杠。
 */
data class DavEntry(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val size: Long,
    val lastModified: Long,
    val mimeType: String?
)
