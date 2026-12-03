/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.file

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.util.Base64

/**
 * Android Binary XML ("ABX", AOSP BinaryXmlSerializer/BinaryXmlPullParser), the format of
 * /data/system files since Android 12. Pure Kotlin, no abx2xml: read into a tree that keeps
 * each value's type, shown as XML, and written back byte for byte the same.
 *
 * Wire format: magic "ABX\0", then tokens. A token byte holds the event in its low nibble and
 * the value type in its high nibble. Strings are DataOutput.writeUTF (big-endian u16 length and
 * modified UTF-8); interned strings are a u16 index into the pool, or 0xFFFF and the string,
 * which is then added to the pool. Numbers are big-endian.
 */
object AbxXml {

    val MAGIC = byteArrayOf(0x41, 0x42, 0x58, 0x00)

    // Events (XmlPullParser's numbers) and ABX's attribute token.
    private const val START_DOCUMENT = 0
    private const val END_DOCUMENT = 1
    private const val START_TAG = 2
    private const val END_TAG = 3
    private const val TEXT = 4
    private const val CDSECT = 5
    private const val ENTITY_REF = 6
    private const val IGNORABLE_WHITESPACE = 7
    private const val PROCESSING_INSTRUCTION = 8
    private const val COMMENT = 9
    private const val DOCDECL = 10
    private const val ATTRIBUTE = 15

    const val TYPE_NULL = 1 shl 4
    const val TYPE_STRING = 2 shl 4
    const val TYPE_STRING_INTERNED = 3 shl 4
    const val TYPE_BYTES_HEX = 4 shl 4
    const val TYPE_BYTES_BASE64 = 5 shl 4
    const val TYPE_INT = 6 shl 4
    const val TYPE_INT_HEX = 7 shl 4
    const val TYPE_LONG = 8 shl 4
    const val TYPE_LONG_HEX = 9 shl 4
    const val TYPE_FLOAT = 10 shl 4
    const val TYPE_DOUBLE = 11 shl 4
    const val TYPE_BOOLEAN_TRUE = 12 shl 4
    const val TYPE_BOOLEAN_FALSE = 13 shl 4

    private const val MAX_UNSIGNED_SHORT = 0xFFFF

    /** A value as stored: its ABX type and the value itself (String, ByteArray, Int, Long…). */
    class Attribute(val name: String, val type: Int, val value: Any?) {
        /** The value as abx2xml prints it. */
        val text: String
            get() = when (type) {
                // Lower case, as abx2xml prints it (checked on Android 12).
                TYPE_BYTES_HEX -> (value as ByteArray).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
                TYPE_BYTES_BASE64 -> Base64.getEncoder().encodeToString(value as ByteArray)
                TYPE_INT_HEX -> Integer.toHexString(value as Int)
                TYPE_LONG_HEX -> java.lang.Long.toHexString(value as Long)
                TYPE_BOOLEAN_TRUE -> "true"
                TYPE_BOOLEAN_FALSE -> "false"
                else -> value.toString()
            }
    }

    sealed class Node
    class Element(val name: String) : Node() {
        val attributes = mutableListOf<Attribute>()
        val children = mutableListOf<Node>()

        fun attribute(name: String): Attribute? = attributes.firstOrNull { it.name == name }
        fun elements(name: String): List<Element> = children.filterIsInstance<Element>().filter { it.name == name }
    }

    /** Text, CDATA, comments and the like: [event] and [type] are kept to write them back. */
    class Other(val event: Int, val type: Int, val text: String) : Node()

    class Document(val nodes: MutableList<Node>) {
        val root: Element? get() = nodes.filterIsInstance<Element>().firstOrNull()
    }

    /**
     * u16 length and the string as ART's FastDataOutput writes it: modified UTF-8 (NUL as C0 80)
     * but code points past U+FFFF in 4 bytes, not as two 3-byte surrogates (Java's readUTF fails).
     */
    private fun readUtf(input: DataInputStream): String {
        val bytes = ByteArray(input.readUnsignedShort()).also { input.readFully(it) }
        val sb = StringBuilder(bytes.size)
        var i = 0
        while (i < bytes.size) {
            val b = bytes[i].toInt() and 0xFF
            fun next(k: Int): Int {
                if (i + k >= bytes.size) throw IOException("Truncated UTF-8 string")
                return bytes[i + k].toInt() and 0x3F
            }
            when {
                b < 0x80 -> { sb.append(b.toChar()); i += 1 }
                b < 0xE0 -> { sb.append((((b and 0x1F) shl 6) or next(1)).toChar()); i += 2 }
                b < 0xF0 -> { sb.append((((b and 0x0F) shl 12) or (next(1) shl 6) or next(2)).toChar()); i += 3 }
                else -> {
                    sb.appendCodePoint(((b and 0x07) shl 18) or (next(1) shl 12) or (next(2) shl 6) or next(3))
                    i += 4
                }
            }
        }
        return sb.toString()
    }

    private fun writeUtf(out: DataOutputStream, s: String) {
        val bytes = ByteArrayOutputStream(s.length)
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            when {
                cp in 1..0x7F -> bytes.write(cp)
                cp <= 0x7FF -> { bytes.write(0xC0 or (cp shr 6)); bytes.write(0x80 or (cp and 0x3F)) }
                cp <= 0xFFFF -> {
                    bytes.write(0xE0 or (cp shr 12)); bytes.write(0x80 or ((cp shr 6) and 0x3F))
                    bytes.write(0x80 or (cp and 0x3F))
                }
                else -> {
                    bytes.write(0xF0 or (cp shr 18)); bytes.write(0x80 or ((cp shr 12) and 0x3F))
                    bytes.write(0x80 or ((cp shr 6) and 0x3F)); bytes.write(0x80 or (cp and 0x3F))
                }
            }
            i += Character.charCount(cp)
        }
        if (bytes.size() > MAX_UNSIGNED_SHORT) throw IOException("String too long for ABX (${bytes.size()} bytes)")
        out.writeShort(bytes.size())
        bytes.writeTo(out)
    }

    fun isAbx(bytes: ByteArray): Boolean =
        bytes.size >= 4 && bytes[0] == MAGIC[0] && bytes[1] == MAGIC[1] && bytes[2] == MAGIC[2] &&
            bytes[3] == MAGIC[3]

    @Throws(IOException::class)
    fun parse(bytes: ByteArray): Document {
        if (!isAbx(bytes)) throw IOException("Not Android Binary XML (no ABX header)")
        val input = DataInputStream(ByteArrayInputStream(bytes, 4, bytes.size - 4))
        val pool = ArrayList<String>()
        fun interned(): String {
            val ref = input.readUnsignedShort()
            if (ref == MAX_UNSIGNED_SHORT) return readUtf(input).also { pool += it }
            if (ref >= pool.size) throw IOException("Interned string $ref out of range (${pool.size})")
            return pool[ref]
        }
        fun bytes(): ByteArray = ByteArray(input.readUnsignedShort()).also { input.readFully(it) }

        val top = mutableListOf<Node>()
        val stack = ArrayDeque<Element>()
        fun add(node: Node) {
            (stack.lastOrNull()?.children ?: top) += node
        }
        while (true) {
            val token = try {
                input.readUnsignedByte()
            } catch (_: EOFException) {
                break
            }
            val event = token and 0x0F
            val type = token and 0xF0
            when (event) {
                START_DOCUMENT, END_DOCUMENT -> if (event == END_DOCUMENT) break
                START_TAG -> {
                    val element = Element(interned())
                    add(element)
                    stack.addLast(element)
                }
                END_TAG -> {
                    val name = interned()
                    val open = stack.removeLastOrNull() ?: throw IOException("</$name> without a start tag")
                    if (open.name != name) throw IOException("</$name> closes <${open.name}>")
                }
                ATTRIBUTE -> {
                    val element = stack.lastOrNull() ?: throw IOException("Attribute outside a tag")
                    val name = interned()
                    val value: Any? = when (type) {
                        TYPE_STRING -> readUtf(input)
                        TYPE_STRING_INTERNED -> interned()
                        TYPE_BYTES_HEX, TYPE_BYTES_BASE64 -> bytes()
                        TYPE_INT, TYPE_INT_HEX -> input.readInt()
                        TYPE_LONG, TYPE_LONG_HEX -> input.readLong()
                        TYPE_FLOAT -> input.readFloat()
                        TYPE_DOUBLE -> input.readDouble()
                        TYPE_BOOLEAN_TRUE -> true
                        TYPE_BOOLEAN_FALSE -> false
                        else -> throw IOException("Unknown attribute type ${type shr 4}")
                    }
                    element.attributes += Attribute(name, type, value)
                }
                TEXT, CDSECT, ENTITY_REF, IGNORABLE_WHITESPACE, PROCESSING_INSTRUCTION, COMMENT, DOCDECL -> {
                    val text = when (type) {
                        TYPE_NULL -> ""
                        TYPE_STRING -> readUtf(input)
                        TYPE_STRING_INTERNED -> interned()
                        else -> throw IOException("Unknown text type ${type shr 4}")
                    }
                    add(Other(event, type, text))
                }
                else -> throw IOException("Unknown token $token")
            }
        }
        if (stack.isNotEmpty()) throw IOException("<${stack.last().name}> is not closed")
        return Document(top)
    }

    /** The same bytes back for a file read with [parse] (strings are interned in the same order). */
    fun write(document: Document): ByteArray {
        val buffer = ByteArrayOutputStream()
        val out = DataOutputStream(buffer)
        val pool = HashMap<String, Int>()
        fun interned(s: String) {
            val ref = pool[s]
            if (ref != null) {
                out.writeShort(ref)
            } else {
                out.writeShort(MAX_UNSIGNED_SHORT)
                writeUtf(out, s)
                if (pool.size < MAX_UNSIGNED_SHORT) pool[s] = pool.size
            }
        }
        fun bytes(b: ByteArray) {
            out.writeShort(b.size)
            out.write(b)
        }
        fun node(n: Node) {
            when (n) {
                is Element -> {
                    out.writeByte(START_TAG or TYPE_STRING_INTERNED)
                    interned(n.name)
                    for (a in n.attributes) {
                        out.writeByte(ATTRIBUTE or a.type)
                        interned(a.name)
                        when (a.type) {
                            TYPE_STRING -> writeUtf(out, a.value as String)
                            TYPE_STRING_INTERNED -> interned(a.value as String)
                            TYPE_BYTES_HEX, TYPE_BYTES_BASE64 -> bytes(a.value as ByteArray)
                            TYPE_INT, TYPE_INT_HEX -> out.writeInt(a.value as Int)
                            TYPE_LONG, TYPE_LONG_HEX -> out.writeLong(a.value as Long)
                            TYPE_FLOAT -> out.writeFloat(a.value as Float)
                            TYPE_DOUBLE -> out.writeDouble(a.value as Double)
                            TYPE_BOOLEAN_TRUE, TYPE_BOOLEAN_FALSE -> Unit
                        }
                    }
                    n.children.forEach(::node)
                    out.writeByte(END_TAG or TYPE_STRING_INTERNED)
                    interned(n.name)
                }
                is Other -> {
                    out.writeByte(n.event or n.type)
                    when (n.type) {
                        TYPE_STRING -> writeUtf(out, n.text)
                        TYPE_STRING_INTERNED -> interned(n.text)
                    }
                }
            }
        }
        out.write(MAGIC)
        out.writeByte(START_DOCUMENT or TYPE_NULL)
        document.nodes.forEach(::node)
        out.writeByte(END_DOCUMENT or TYPE_NULL)
        out.flush()
        return buffer.toByteArray()
    }

    /** Indented text XML, as abx2xml would print it, for the editor (read only). */
    fun toXml(document: Document): String {
        val sb = StringBuilder("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>\n")
        fun escape(s: String, attribute: Boolean): String {
            val out = StringBuilder(s.length)
            for (c in s) {
                when {
                    c == '&' -> out.append("&amp;")
                    c == '<' -> out.append("&lt;")
                    c == '>' -> out.append("&gt;")
                    attribute && c == '"' -> out.append("&quot;")
                    attribute && c == '\n' -> out.append("&#10;")
                    c.code < 0x20 && c != '\n' && c != '\t' && c != '\r' -> out.append("&#${c.code};")
                    else -> out.append(c)
                }
            }
            return out.toString()
        }
        fun node(n: Node, depth: Int) {
            val indent = "    ".repeat(depth)
            when (n) {
                is Element -> {
                    sb.append(indent).append('<').append(n.name)
                    for (a in n.attributes) {
                        sb.append(' ').append(a.name).append("=\"").append(escape(a.text, true)).append('"')
                    }
                    val visible = n.children.filter { it !is Other || it.event != TEXT || it.text.isNotBlank() }
                    when {
                        visible.isEmpty() -> sb.append(" />\n")
                        visible.size == 1 && visible[0].let { it is Other && it.event == TEXT } ->
                            sb.append('>').append(escape((visible[0] as Other).text, false))
                                .append("</").append(n.name).append(">\n")
                        else -> {
                            sb.append(">\n")
                            visible.forEach { node(it, depth + 1) }
                            sb.append(indent).append("</").append(n.name).append(">\n")
                        }
                    }
                }
                is Other -> when (n.event) {
                    COMMENT -> sb.append(indent).append("<!--").append(n.text).append("-->\n")
                    CDSECT -> sb.append(indent).append("<![CDATA[").append(n.text).append("]]>\n")
                    PROCESSING_INSTRUCTION -> sb.append(indent).append("<?").append(n.text).append("?>\n")
                    DOCDECL -> sb.append(indent).append("<!DOCTYPE").append(n.text).append(">\n")
                    ENTITY_REF -> sb.append(indent).append('&').append(n.text).append(";\n")
                    else -> if (n.text.isNotBlank()) sb.append(indent).append(escape(n.text.trim(), false)).append('\n')
                }
            }
        }
        document.nodes.forEach { node(it, 0) }
        return sb.toString()
    }

    fun decodeToXml(bytes: ByteArray): String = toXml(parse(bytes))
}
