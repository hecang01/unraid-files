package com.nasdrop.unraid.webdav

/** 远程路径工具：统一使用 / 分隔、无前导尾随斜杠的相对路径。 */
object DavPath {

    fun segments(path: String): List<String> =
        path.split('/').filter { it.isNotEmpty() && it != "." && it != ".." }

    fun join(vararg parts: String): String =
        parts.flatMap { segments(it) }.joinToString("/")

    fun parent(path: String): String = segments(path).dropLast(1).joinToString("/")

    fun name(path: String): String = segments(path).lastOrNull().orEmpty()

    fun display(path: String): String = if (segments(path).isEmpty()) "/" else "/" + join(path)
}
