// File names that came from somewhere else.
package com.zidarc.myfileshare.core

private const val MAX_NAME = 200 // bytes; file systems stop at 255 and Android adds " (1)"
private const val MAX_EXTENSION = 20
private val INVISIBLE = listOf('\u200b'..'\u200f', '\u202a'..'\u202e', '\u2060'..'\u2069', '\ufeff'..'\ufeff')
private val RESERVED = Regex("CON|PRN|AUX|NUL|COM\\d|LPT\\d")

/** Turns a name from the other device into one that is safe to create here. The rule is `names` in docs/protocol-vectors.json. */
fun safeName(name: String): String {
    var clean = name.substringAfterLast('/').substringAfterLast('\\')
        .filterNot { c -> INVISIBLE.any { c in it } }
        .map { if (it.isISOControl() || it in "<>:\"|?*") '_' else it }.joinToString("")
        .trimStart().trimEnd(' ', '.')
    if (clean.startsWith('.')) clean = "_" + clean.drop(1)
    if (RESERVED.matches(clean.substringBefore('.').uppercase())) clean = "_$clean"
    if (clean.isEmpty()) return "file"
    val (stem, extension) = splitExtension(clean)
    return cut(stem, MAX_NAME - extension.toByteArray().size) + extension
}

/** `photo` and `.jpg`. A very long "extension" is just part of the name. */
internal fun splitExtension(name: String): Pair<String, String> {
    val dot = name.lastIndexOf('.')
    return if (dot > 0 && name.substring(dot).toByteArray().size <= MAX_EXTENSION) name.take(dot) to name.substring(dot) else name to ""
}

/** The start of the text that fits into this many bytes, without cutting a character in half. */
private fun cut(text: String, bytes: Int): String {
    var used = 0
    var end = 0
    while (end < text.length) {
        val point = text.codePointAt(end)
        used += if (point < 0x80) 1 else if (point < 0x800) 2 else if (point < 0x10000) 3 else 4
        if (used > bytes) break
        end += Character.charCount(point)
    }
    return text.take(end)
}
