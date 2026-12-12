package ru.avvomika.ts4.core.formats

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import ru.avvomika.ts4.core.dbpf.ResourceKey
import ru.avvomika.ts4.core.io.FormatException
import ru.avvomika.ts4.core.model.Entry
import ru.avvomika.ts4.core.model.EntryStatus
import ru.avvomika.ts4.core.model.Project
import ru.avvomika.ts4.core.model.TextUtil
import ru.avvomika.ts4.core.stbl.Languages
import ru.avvomika.ts4.core.stbl.StringTable

/** One string coming from an external file. instance is null when the format does not store it. */
data class ImportedString(val instance: Long?, val group: Int?, val key: Int, val source: String?, val translation: String, val comment: String = "")

private fun parseKey(s: String): Int = java.lang.Long.parseLong(s.trim().removePrefix("0x").removePrefix("0X"), 16).toInt()

/**
 * XML formats of the original Translator ("STBLXMLResources") and of DP STBL Editor ("StblData").
 */
object XmlFormats {

    fun read(bytes: ByteArray, fileName: String = ""): List<ImportedString> {
        val doc = Xml.parse(bytes)
        val root = doc.documentElement
        return when (root.tagName) {
            "StblData" -> readDp(root, fileName)
            "STBLXMLResources" -> readTranslator(root)
            else -> {
                // Some tools write TextStringDefinitions at the root, try both layouts.
                if (root.getElementsByTagName("TextStringDefinition").length > 0) readDp(root, fileName)
                else if (root.getElementsByTagName("String").length > 0) readTranslator(root)
                else throw FormatException("Неизвестный формат XML (корневой элемент <${root.tagName}>)")
            }
        }
    }

    private fun readDp(root: org.w3c.dom.Element, fileName: String): List<ImportedString> {
        val rk = ResourceKey.parse(fileName)
        val nl = root.getElementsByTagName("TextStringDefinition")
        return (0 until nl.length).map { i ->
            val e = nl.item(i) as org.w3c.dom.Element
            ImportedString(rk?.instance, rk?.group, parseKey(e.getAttribute("InstanceID")), null, TextUtil.editorToStbl(e.getAttribute("TextString")))
        }
    }

    private fun readTranslator(root: org.w3c.dom.Element): List<ImportedString> {
        val out = mutableListOf<ImportedString>()
        val tables = root.getElementsByTagName("Table")
        for (i in 0 until tables.length) {
            val t = tables.item(i) as org.w3c.dom.Element
            val inst = t.getAttribute("instance").takeIf { it.isNotBlank() }?.let { java.lang.Long.parseUnsignedLong(it, 16) }
            val group = t.getAttribute("group").takeIf { it.isNotBlank() }?.let { java.lang.Long.parseLong(it, 16).toInt() }
            for (s in Xml.children(t, "String")) {
                out += ImportedString(
                    inst, group, parseKey(s.getAttribute("id")),
                    Xml.child(s, "Source")?.textContent?.let(TextUtil::editorToStbl),
                    TextUtil.editorToStbl(Xml.child(s, "Dest")?.textContent ?: ""),
                    Xml.child(s, "Comment")?.textContent ?: "",
                )
            }
        }
        return out
    }

    /** Original Translator XML (source + translation + comment, grouped by table). */
    fun writeTranslator(project: Project, entries: List<Entry>): ByteArray {
        val doc = Xml.newDocument()
        val root = doc.createElement("STBLXMLResources"); doc.appendChild(root)
        val content = doc.createElement("Content"); root.appendChild(content)
        for ((tableId, es) in entries.groupBy { it.tableId }) {
            val t = project.table(tableId) ?: continue
            val table = doc.createElement("Table")
            table.setAttribute("instance", "%016x".format(t.targetInstance(project.targetLanguage)))
            table.setAttribute("group", "%08x".format(t.group.toLong() and 0xFFFFFFFFL))
            content.appendChild(table)
            for (e in es) {
                val s = doc.createElement("String"); s.setAttribute("id", "%08x".format(e.key.toLong() and 0xFFFFFFFFL))
                val src = doc.createElement("Source"); src.textContent = TextUtil.stblToEditor(e.source); s.appendChild(src)
                val dst = doc.createElement("Dest"); dst.textContent = TextUtil.stblToEditor(exportText(e)); s.appendChild(dst)
                if (e.comment.isNotEmpty()) { val c = doc.createElement("Comment"); c.textContent = e.comment; s.appendChild(c) }
                table.appendChild(s)
            }
        }
        return Xml.serialize(doc)
    }

    /** DP STBL Editor XML: one flat list of InstanceID/TextString (line breaks as \n). */
    fun writeDp(entries: List<Entry>, useSource: Boolean = false): ByteArray {
        val doc = Xml.newDocument()
        val root = doc.createElement("StblData"); doc.appendChild(root)
        val defs = doc.createElement("TextStringDefinitions"); root.appendChild(defs)
        for (e in entries) {
            val d = doc.createElement("TextStringDefinition")
            d.setAttribute("InstanceID", e.keyHex)
            d.setAttribute("TextString", if (useSource) e.source else exportText(e))
            defs.appendChild(d)
        }
        return Xml.serialize(doc)
    }

    fun exportText(e: Entry) = if (e.isTranslated && e.translation.isNotEmpty()) e.translation else e.source
}

/** Sims 4 Studio JSON string table ({"Locale": ..., "Entries": [{"Key": "0x..", "Value": ".."}]}). */
object S4sJson {
    fun read(bytes: ByteArray, fileName: String = ""): List<ImportedString> {
        val root = try { Json.parseToJsonElement(bytes.toString(Charsets.UTF_8).removePrefix("﻿")).jsonObject } catch (e: Exception) {
            throw FormatException("Некорректный JSON: ${e.message}", e)
        }
        val rk = ResourceKey.parse(fileName)
        val arr = root["Entries"] as? JsonArray ?: throw FormatException("В JSON нет массива Entries")
        return arr.map { el ->
            val o = el.jsonObject
            ImportedString(rk?.instance, rk?.group, parseKey(o["Key"]!!.jsonPrimitive.content),
                (o["Original"] as? JsonPrimitive)?.contentOrNull, o["Value"]?.jsonPrimitive?.contentOrNull ?: "")
        }
    }

    fun write(entries: List<Entry>, targetLanguage: Int): ByteArray {
        val json = buildJsonObject {
            put("Locale", Languages.byCode(targetLanguage)?.locale ?: "")
            put("Entries", buildJsonArray {
                for (e in entries) add(buildJsonObject { put("Key", e.keyHex); put("Value", XmlFormats.exportText(e)) })
            })
        }
        return Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), json).toByteArray(Charsets.UTF_8)
    }
}

object StblFile {
    fun read(bytes: ByteArray, fileName: String): List<ImportedString> {
        val rk = ResourceKey.parse(fileName)
        return StringTable.decode(bytes).entries.map { ImportedString(rk?.instance, rk?.group, it.key, null, it.value) }
    }
}

/** CSV with the same columns as the Excel report. UTF-8 with BOM, ';' separated (opens correctly in Russian Excel). */
object Csv {
    val header = listOf("Файл", "Таблица STBL", "Ключ", "Оригинал", "Перевод", "Статус", "Примечание")

    fun escape(s: String, sep: Char): String =
        if (s.any { it == sep || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s

    fun write(rows: List<List<String>>, sep: Char = ';'): ByteArray {
        val sb = StringBuilder("﻿")
        for (r in rows) { sb.append(r.joinToString(sep.toString()) { escape(it, sep) }); sb.append("\r\n") }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    fun parse(text: String): List<List<String>> {
        val t = text.removePrefix("﻿")
        val firstLine = t.substringBefore('\n')
        val sep = listOf(';', ',', '\t').maxBy { c -> firstLine.count { it == c } }
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var i = 0; var quoted = false
        while (i < t.length) {
            val c = t[i]
            if (quoted) {
                if (c == '"') { if (i + 1 < t.length && t[i + 1] == '"') { cell.append('"'); i++ } else quoted = false } else cell.append(c)
            } else when (c) {
                '"' -> quoted = true
                sep -> { row += cell.toString(); cell.clear() }
                '\r' -> {}
                '\n' -> { row += cell.toString(); cell.clear(); rows += row; row = mutableListOf() }
                else -> cell.append(c)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) { row += cell.toString(); rows += row }
        return rows
    }

    /** Reads rows produced by [write] or by the XLSX export (columns located by header names). */
    fun toImported(rows: List<List<String>>): List<ImportedString> {
        if (rows.isEmpty()) return emptyList()
        val h = rows[0].map { it.trim().lowercase() }
        fun col(vararg names: String) = h.indexOfFirst { it in names }
        val cKey = col("ключ", "key", "id"); val cSrc = col("оригинал", "source", "original")
        val cDst = col("перевод", "translation", "dest", "value"); val cTable = col("таблица stbl", "table", "instance")
        val cNote = col("примечание", "comment", "note")
        if (cKey < 0 || cDst < 0) throw FormatException("Не найдены столбцы «Ключ» и «Перевод»")
        return rows.drop(1).filter { it.size > maxOf(cKey, cDst) && it[cKey].isNotBlank() }.map { r ->
            val table = if (cTable >= 0) r.getOrNull(cTable) else null
            val rk = table?.let { tbl -> tbl.split(':').takeIf { it.size == 2 } }
            ImportedString(
                rk?.let { java.lang.Long.parseUnsignedLong(it[1], 16) }, rk?.let { java.lang.Long.parseLong(it[0], 16).toInt() },
                parseKey(r[cKey]), if (cSrc >= 0) r.getOrNull(cSrc)?.let(TextUtil::editorToStbl) else null,
                TextUtil.editorToStbl(r[cDst]), if (cNote >= 0) r.getOrNull(cNote) ?: "" else "",
            )
        }
    }
}

/** Dictionaries (*.dct) of the original Sims 4 Translator by voky: "DCT" + version + (zlib) JSON [[id, source, dest, comment], ...]. */
object TranslatorDct {
    data class Item(val key: Int, val source: String, val translation: String, val comment: String)

    fun read(bytes: ByteArray): List<Item> {
        val json: String = if (bytes.size > 4 && bytes[0] == 'D'.code.toByte() && bytes[1] == 'C'.code.toByte() && bytes[2] == 'T'.code.toByte()) {
            val r = ru.avvomika.ts4.core.io.ByteReader(bytes, 3)
            r.u8() // version
            val len = r.u32().toInt()
            val compressed = r.u8()
            val content = r.bytes(len)
            (if (compressed != 0) ru.avvomika.ts4.core.dbpf.Compression.inflate(content, 0) else content).toString(Charsets.UTF_8)
        } else {
            ru.avvomika.ts4.core.dbpf.Compression.inflate(bytes, 0).toString(Charsets.UTF_8) // version 1
        }
        val arr = try { Json.parseToJsonElement(json).jsonArray } catch (e: Exception) { throw FormatException("Повреждённый словарь .dct", e) }
        return arr.mapNotNull { el ->
            val a = el.jsonArray
            if (a.size < 3) return@mapNotNull null
            val id = a[0].jsonPrimitive.let { p -> p.contentOrNull?.let { c -> if (p.isString) parseKey(c) else c.toLong().toInt() } } ?: return@mapNotNull null
            Item(id, a[1].jsonPrimitive.content, a[2].jsonPrimitive.content, a.getOrNull(3)?.jsonPrimitive?.contentOrNull ?: "")
        }
    }
}

/** Applies strings from an external file to a project (by table+key, or by key only when the table is unknown). */
object TranslationApplier {
    data class Result(val applied: Int, val skippedApproved: Int, val notFound: Int, val sourceMismatch: Int)

    fun apply(project: Project, items: List<ImportedString>, overwriteApproved: Boolean = false, markAs: EntryStatus = EntryStatus.TRANSLATED, origin: String = "import"): Result {
        val byTableKey = HashMap<Pair<Long, Int>, Entry>()
        val byKey = HashMap<Int, MutableList<Entry>>()
        for (e in project.entries) {
            val t = project.table(e.tableId) ?: continue
            byTableKey[t.baseInstance to e.key] = e
            byKey.getOrPut(e.key) { mutableListOf() } += e
        }
        var applied = 0; var skipped = 0; var nf = 0; var mismatch = 0
        for (s in items) {
            val targets = s.instance?.let { inst -> byTableKey[Languages.baseOf(inst) to s.key]?.let { listOf(it) } } ?: byKey[s.key] ?: emptyList()
            if (targets.isEmpty()) { nf++; continue }
            for (e in targets) {
                // identical to the original = untranslated row (the original Translator exports Dest = Source for those)
                if (s.translation.isEmpty() || s.translation == e.source || s.translation == e.translation) continue
                if (e.status == EntryStatus.APPROVED && !overwriteApproved && e.translation != s.translation) { skipped++; continue }
                if (s.source != null && s.source != e.source) mismatch++
                EntryEditor.setTranslation(e, s.translation, if (s.source != null && s.source != e.source) EntryStatus.REVIEW else markAs, origin)
                if (s.comment.isNotEmpty()) e.comment = s.comment
                applied++
            }
        }
        return Result(applied, skipped, nf, mismatch)
    }
}

object EntryEditor {
    const val HISTORY_LIMIT = 30

    fun setTranslation(e: Entry, text: String, status: EntryStatus, origin: String, machine: Boolean = false) {
        if (e.translation == text && e.status == status) return
        e.history.add(ru.avvomika.ts4.core.model.HistoryItem(System.currentTimeMillis(), e.translation, e.status, origin))
        while (e.history.size > HISTORY_LIMIT) e.history.removeAt(0)
        e.translation = text
        e.status = if (text.isEmpty() && e.source.isNotEmpty()) EntryStatus.UNTRANSLATED else status
        e.machine = machine
        if (origin == "manual") e.acceptedWarnings.clear()
    }
}
