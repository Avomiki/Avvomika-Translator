package ru.avvomika.ts4.core.report

import ru.avvomika.ts4.core.model.Entry
import ru.avvomika.ts4.core.model.EntryStatus
import ru.avvomika.ts4.core.model.Project
import ru.avvomika.ts4.core.model.TextUtil
import ru.avvomika.ts4.core.model.UpdateMark
import ru.avvomika.ts4.core.validate.ProjectValidator
import ru.avvomika.ts4.core.validate.Severity
import ru.avvomika.ts4.core.validate.computeStats
import ru.avvomika.ts4.core.formats.Xlsx
import ru.avvomika.ts4.core.formats.Csv
import java.text.SimpleDateFormat
import java.util.Date

enum class ReportScope(val title: String) { ALL("Все строки"), CHANGED("Изменённые"), NEW("Новые"), PROBLEMS("Проблемные") }

fun statusTitle(s: EntryStatus) = when (s) {
    EntryStatus.UNTRANSLATED -> "Не переведено"
    EntryStatus.TRANSLATED -> "Переведено"
    EntryStatus.REVIEW -> "Требует вычитки"
    EntryStatus.APPROVED -> "Проверено"
}

object Reports {
    fun select(project: Project, scope: ReportScope, report: ProjectValidator.Report): List<Entry> = project.entries.filter { e ->
        e.source.isNotEmpty() && when (scope) {
            ReportScope.ALL -> true
            ReportScope.CHANGED -> e.updateMark == UpdateMark.CHANGED
            ReportScope.NEW -> e.updateMark == UpdateMark.NEW
            // untranslated strings are listed by the "all" report; "problems" means issues in existing translations
            ReportScope.PROBLEMS -> e.isTranslated && report.of(e.id).any { it.code != "EMPTY" }
        }
    }

    fun rows(project: Project, entries: List<Entry>, report: ProjectValidator.Report): List<List<String>> {
        val header = Csv.header
        return listOf(header) + entries.map { e ->
            val t = project.table(e.tableId)
            val notes = (listOfNotNull(e.comment.ifBlank { null }, e.previousSource?.let { "Было: " + TextUtil.stblToEditor(it) }) + report.of(e.id).map { (if (it.severity == Severity.ERROR) "Ошибка: " else "Предупреждение: ") + it.message }).joinToString("\n")
            listOf(project.file(t?.fileId ?: -1)?.name ?: "", t?.label ?: "", e.keyHex, TextUtil.stblToEditor(e.source), TextUtil.stblToEditor(e.translation), statusTitle(e.status), notes)
        }
    }

    fun xlsx(project: Project, scope: ReportScope = ReportScope.ALL): ByteArray {
        val report = ProjectValidator.run(project)
        return Xlsx.write(project.name, rows(project, select(project, scope, report), report), listOf(28, 28, 13, 60, 60, 18, 40))
    }

    fun csv(project: Project, scope: ReportScope = ReportScope.ALL): ByteArray {
        val report = ProjectValidator.run(project)
        return Csv.write(rows(project, select(project, scope, report), report))
    }
}

/** Abstract drawing surface for PDF: implemented with android.graphics.pdf on Android and PDFBox on desktop. */
interface PdfCanvas {
    val pageWidth: Float
    val pageHeight: Float
    fun newPage()
    fun text(x: Float, y: Float, s: String, size: Float, bold: Boolean = false, color: Int = 0x222222)
    fun rect(x: Float, y: Float, w: Float, h: Float, color: Int)
    fun measure(s: String, size: Float, bold: Boolean = false): Float
    fun finish(): ByteArray
}

/** PDF report layout (A4, points). y grows downward from the top. */
object PdfReport {
    private const val M = 40f

    fun render(c: PdfCanvas, project: Project, scope: ReportScope = ReportScope.ALL) {
        val report = ProjectValidator.run(project)
        val st = project.computeStats(report)
        var y = M
        c.newPage()
        fun ensure(h: Float) { if (y + h > c.pageHeight - M) { c.newPage(); y = M } }
        fun wrap(s: String, size: Float, width: Float): List<String> {
            val out = mutableListOf<String>()
            for (para in s.split('\n')) {
                var line = StringBuilder()
                for (word in para.split(' ')) {
                    val cand = if (line.isEmpty()) word else "$line $word"
                    if (c.measure(cand, size) <= width) { line = StringBuilder(cand) } else {
                        if (line.isNotEmpty()) out += line.toString()
                        var w = word
                        while (c.measure(w, size) > width && w.length > 1) {
                            var n = w.length
                            while (n > 1 && c.measure(w.take(n), size) > width) n--
                            out += w.take(n); w = w.drop(n)
                        }
                        line = StringBuilder(w)
                    }
                }
                out += line.toString()
            }
            return out
        }

        c.rect(0f, 0f, c.pageWidth, 70f, 0x0F4C3A)
        c.text(M, 30f, "AVVOMIKA — TS4 Translator", 11f, false, 0xC9E4D8)
        c.text(M, 52f, "Отчёт о переводе: ${project.name}", 16f, true, 0xFFFFFF)
        y = 95f
        val info = listOf(
            "Мод" to project.name, "Автор" to project.author.ifBlank { "—" }, "Версия" to project.modVersion.ifBlank { "—" },
            "Дата отчёта" to SimpleDateFormat("dd.MM.yyyy HH:mm").format(Date()),
            "Файлов" to st.files.toString(), "Таблиц STBL" to st.tables.toString(), "Строк" to st.strings.toString(),
            "Переведено" to "${st.translated} (${st.percent}%)", "Проверено" to st.approved.toString(),
            "Требует вычитки" to st.review.toString(),
            "Критических ошибок" to report.errors.toString(), "Предупреждений" to report.warnings.toString(),
            "Строк в отчёте" to scope.title,
        )
        for ((k, v) in info) { ensure(16f); c.text(M, y, k, 10f, true, 0x4A4458); c.text(M + 150, y, v, 10f); y += 15f }
        y += 8f
        ensure(20f)
        c.text(M, y, "Техническая проверка: " + if (report.errors == 0) "критических ошибок нет" else "${report.errors} критических ошибок — финальный экспорт заблокирован", 11f, true, if (report.errors == 0) 0x0F6B4F else 0xB3261E)
        y += 22f

        val entries = Reports.select(project, scope, report)
        val colW = (c.pageWidth - 2 * M - 10) / 2
        for (e in entries) {
            val t = project.table(e.tableId)
            val src = wrap(TextUtil.stblToEditor(e.source), 9f, colW - 6)
            val dst = wrap(TextUtil.stblToEditor(e.translation.ifEmpty { "—" }), 9f, colW - 6)
            val issues = report.of(e.id).flatMap { wrap((if (it.severity == Severity.ERROR) "⛔ " else "⚠ ") + it.message, 8f, c.pageWidth - 2 * M) }
            val h = 14f + maxOf(src.size, dst.size) * 11.5f + issues.size * 10f + 6f
            ensure(minOf(h, c.pageHeight - 2 * M))
            c.rect(M, y - 10f, c.pageWidth - 2 * M, 13f, 0xEFEBF3)
            c.text(M + 3, y, "${e.keyHex}   ${t?.label ?: ""}   ${statusTitle(e.status)}", 8f, true, 0x4A4458)
            y += 13f
            val lines = maxOf(src.size, dst.size)
            for (i in 0 until lines) {
                ensure(12f)
                src.getOrNull(i)?.let { c.text(M + 3, y, it, 9f) }
                dst.getOrNull(i)?.let { c.text(M + colW + 13, y, it, 9f, false, 0x0F4C3A) }
                y += 11.5f
            }
            for (l in issues) { ensure(11f); c.text(M + 3, y, l, 8f, false, if (l.startsWith("⛔")) 0xB3261E else 0x8A5A00); y += 10f }
            y += 6f
        }
        if (entries.isEmpty()) { ensure(14f); c.text(M, y, "Нет строк для выбранного фильтра.", 10f) }
    }
}
