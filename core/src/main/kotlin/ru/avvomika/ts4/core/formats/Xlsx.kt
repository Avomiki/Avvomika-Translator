package ru.avvomika.ts4.core.formats

import ru.avvomika.ts4.core.io.FormatException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Minimal dependency-free XLSX writer/reader (works identically on Android and desktop). */
object Xlsx {
    private fun esc(s: String): String {
        val sb = StringBuilder(s.length + 16)
        for (ch in s) when {
            ch == '&' -> sb.append("&amp;")
            ch == '<' -> sb.append("&lt;")
            ch == '>' -> sb.append("&gt;")
            ch == '"' -> sb.append("&quot;")
            ch == '\t' || ch == '\n' || ch == '\r' -> sb.append(ch)
            ch < ' ' || ch == '￾' || ch == '￿' -> {}
            else -> sb.append(ch)
        }
        return sb.toString()
    }

    private fun colName(i: Int): String { var n = i + 1; val sb = StringBuilder(); while (n > 0) { val m = (n - 1) % 26; sb.insert(0, ('A' + m)); n = (n - 1) / 26 }; return sb.toString() }

    fun write(sheetName: String, rows: List<List<String>>, widths: List<Int> = emptyList()): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            fun put(name: String, text: String) { z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray(Charsets.UTF_8)); z.closeEntry() }
            put("[Content_Types].xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/><Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/></Types>""")
            put("_rels/.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>""")
            put("xl/workbook.xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="${esc(sheetName.take(31))}" sheetId="1" r:id="rId1"/></sheets></workbook>""")
            put("xl/_rels/workbook.xml.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>""")
            put("xl/styles.xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><fonts count="2"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="11"/><name val="Calibri"/></font></fonts><fills count="3"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill><fill><patternFill patternType="solid"><fgColor rgb="FFD6E9E1"/><bgColor indexed="64"/></patternFill></fill></fills><borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders><cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs><cellXfs count="3"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/><xf numFmtId="0" fontId="1" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1"/><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0" applyAlignment="1"><alignment vertical="top" wrapText="1"/></xf></cellXfs></styleSheet>""")
            z.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
            val w = z.bufferedWriter(Charsets.UTF_8)
            w.write("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetViews><sheetView workbookViewId="0"><pane ySplit="1" topLeftCell="A2" activePane="bottomLeft" state="frozen"/></sheetView></sheetViews>""")
            if (widths.isNotEmpty()) {
                w.write("<cols>")
                widths.forEachIndexed { i, wd -> w.write("<col min=\"${i + 1}\" max=\"${i + 1}\" width=\"$wd\" customWidth=\"1\"/>") }
                w.write("</cols>")
            }
            w.write("<sheetData>")
            rows.forEachIndexed { r, row ->
                w.write("<row r=\"${r + 1}\">")
                row.forEachIndexed { c, v ->
                    val style = if (r == 0) 1 else 2
                    w.write("<c r=\"${colName(c)}${r + 1}\" t=\"inlineStr\" s=\"$style\"><is><t xml:space=\"preserve\">${esc(v.take(32767))}</t></is></c>")
                }
                w.write("</row>")
            }
            w.write("</sheetData>")
            if (rows.isNotEmpty()) w.write("<autoFilter ref=\"A1:${colName(rows[0].size - 1)}${rows.size}\"/>")
            w.write("</worksheet>")
            w.flush()
            z.closeEntry()
        }
        return bos.toByteArray()
    }

    /** Reads the first worksheet (shared or inline strings). */
    fun read(bytes: ByteArray): List<List<String>> {
        val files = HashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            var e = z.nextEntry
            var total = 0L
            while (e != null) {
                if (e.name == "xl/sharedStrings.xml" || e.name.startsWith("xl/worksheets/sheet") || e.name == "xl/workbook.xml") {
                    val data = z.readBytes(); total += data.size
                    if (total > 200L * 1024 * 1024) throw FormatException("XLSX слишком большой")
                    files[e.name] = data
                }
                e = z.nextEntry
            }
        }
        val shared = files["xl/sharedStrings.xml"]?.let { sb ->
            val d = Xml.parse(sb); val sis = d.getElementsByTagName("si")
            (0 until sis.length).map { i -> val ts = (sis.item(i) as org.w3c.dom.Element).getElementsByTagName("t"); (0 until ts.length).joinToString("") { ts.item(it).textContent } }
        } ?: emptyList()
        val sheet = files["xl/worksheets/sheet1.xml"] ?: files.entries.firstOrNull { it.key.startsWith("xl/worksheets/sheet") }?.value
            ?: throw FormatException("В XLSX нет листов")
        val doc = Xml.parse(sheet)
        val rowsNl = doc.getElementsByTagName("row")
        val out = mutableListOf<List<String>>()
        for (i in 0 until rowsNl.length) {
            val row = rowsNl.item(i) as org.w3c.dom.Element
            val cells = Xml.children(row, "c")
            val list = ArrayList<String>()
            for (c in cells) {
                val ref = c.getAttribute("r")
                val col = ref.takeWhile { it.isLetter() }.fold(0) { acc, ch -> acc * 26 + (ch - 'A' + 1) } - 1
                while (list.size < col) list += ""
                val type = c.getAttribute("t")
                val v = when (type) {
                    "inlineStr" -> c.getElementsByTagName("t").let { ts -> (0 until ts.length).joinToString("") { ts.item(it).textContent } }
                    "s" -> Xml.child(c, "v")?.textContent?.toIntOrNull()?.let { shared.getOrNull(it) } ?: ""
                    else -> Xml.child(c, "v")?.textContent ?: ""
                }
                list += v
            }
            out += list
        }
        return out
    }
}
