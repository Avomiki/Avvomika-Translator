package ru.avvomika.ts4.core.validate

import ru.avvomika.ts4.core.model.Entry
import ru.avvomika.ts4.core.model.EntryStatus
import ru.avvomika.ts4.core.model.Project
import ru.avvomika.ts4.core.model.TextUtil
import ru.avvomika.ts4.core.tm.Glossary

enum class Severity { ERROR, WARNING }

data class Issue(val code: String, val severity: Severity, val message: String)

/**
 * Translation quality checks. ERROR = technical damage that can break the game text; it blocks the final export.
 * WARNING = linguistic/consistency issue that the user may confirm manually.
 */
object Validator {

    private val cyrillicTargets = setOf(0x12, 0x17)

    fun check(e: Entry, targetLanguage: Int = 0x12, glossary: Glossary? = null): List<Issue> {
        val src = e.source
        if (src.isEmpty()) return emptyList()
        if (!e.isTranslated) return listOf(Issue("EMPTY", Severity.WARNING, "Строка не переведена"))
        val tr = e.translation
        val out = mutableListOf<Issue>()
        if (tr.isEmpty()) return listOf(Issue("EMPTY_TRANSLATION", Severity.WARNING, "Пустой перевод"))

        val st = Tokens.scan(src); val tt = Tokens.scan(tr)

        // variables: exact multiset
        val sv = st.filter { it.kind == TokenKind.VARIABLE }.map { it.text }.groupingBy { it }.eachCount()
        val tv = tt.filter { it.kind == TokenKind.VARIABLE }.map { it.text }.groupingBy { it }.eachCount()
        val missing = sv.keys.filter { (tv[it] ?: 0) == 0 }
        val extra = tv.keys.filter { it !in sv }
        if (missing.isNotEmpty()) out += Issue("VAR_MISSING", Severity.ERROR, "Нет переменных: ${missing.joinToString(" ")}")
        if (extra.isNotEmpty()) out += Issue("VAR_CHANGED", Severity.ERROR, "Изменённые или лишние переменные: ${extra.joinToString(" ")}")
        if (missing.isEmpty() && extra.isEmpty()) {
            val diff = sv.filter { (k, n) -> (tv[k] ?: 0) != n }.keys
            if (diff.isNotEmpty()) out += Issue("VAR_COUNT", Severity.WARNING, "Другое количество повторов: ${diff.joinToString(" ")}")
        }

        // gender forms: same set of M/F + index, each M needs its F
        val sg = st.filter { it.kind == TokenKind.GENDER }.map { it.signature }.toSet()
        val tg = tt.filter { it.kind == TokenKind.GENDER }.map { it.signature }.toSet()
        val gMissing = sg - tg
        val gExtra = tg - sg
        val unpaired = tg.filter { s -> val other = (if (s[0] == 'M') "F" else "M") + s.substring(1); sg.contains(other) && !tg.contains(other) }
        if (gMissing.isNotEmpty() || unpaired.isNotEmpty()) out += Issue("GENDER", Severity.ERROR,
            "Нарушена гендерная конструкция: нет ${(gMissing + unpaired).joinToString { "{$it.…}" }}")
        if (gExtra.isNotEmpty() && sg.isNotEmpty()) out += Issue("GENDER_INDEX", Severity.ERROR,
            "Гендерная конструкция с другим индексом: ${gExtra.joinToString { "{$it.…}" }}")
        // a gender token written with a space or wrong syntax like "{M0 .he}" or "{М0.he}" (Cyrillic M)
        if (Regex("\\{\\s*[МмFfMm]\\s*\\d+\\s*\\.").findAll(tr).count() != tt.count { it.kind == TokenKind.GENDER })
            out += Issue("GENDER_SYNTAX", Severity.ERROR, "Гендерная конструкция записана с ошибкой (пробел или кириллическая «М»)")

        // tags
        val stags = st.filter { it.kind == TokenKind.TAG }.map { it.signature }.groupingBy { it }.eachCount()
        val ttags = tt.filter { it.kind == TokenKind.TAG }.map { it.signature }.groupingBy { it }.eachCount()
        if (stags != ttags) out += Issue("TAGS", Severity.ERROR, "HTML-разметка отличается от оригинала: ${describeTags(stags)} → ${describeTags(ttags)}")
        else if (!tagsBalanced(tt)) out += Issue("TAGS_ORDER", Severity.ERROR, "Нарушен порядок открывающих/закрывающих тегов")
        if (Regex("<(?![^<>]*>)").containsMatchIn(Tokens.scan(tr).fold(tr) { acc, t -> if (t.kind == TokenKind.TAG) acc.replace(t.text, "") else acc }))
            out += Issue("TAG_BROKEN", Severity.ERROR, "Незакрытый символ < (повреждённый тег)")

        // braces
        val stripped = tt.fold(tr) { acc, t -> if (t.kind != TokenKind.LINEBREAK) acc.replace(t.text, "") else acc }
        if (stripped.count { it == '{' } != stripped.count { it == '}' } || stripped.contains('{') || stripped.contains('}'))
            out += Issue("BRACES", Severity.ERROR, "Незакрытые или лишние фигурные скобки")
        if (!bracketsBalanced(Tokens.plainText(tr), '(', ')') && bracketsBalanced(Tokens.plainText(src), '(', ')'))
            out += Issue("PARENS", Severity.WARNING, "Незакрытые круглые скобки")

        // line breaks
        val sn = st.count { it.kind == TokenKind.LINEBREAK }; val tn = tt.count { it.kind == TokenKind.LINEBREAK }
        if (sn != tn) out += Issue("LINEBREAKS", Severity.WARNING, "Переносов строк: в оригинале $sn, в переводе $tn")

        // encoding / size
        if (tr.contains('\uFFFD') || tr.any { it < ' ' && it != '\t' }) out += Issue("BAD_CHARS", Severity.ERROR, "Недопустимые управляющие символы или битая кодировка")
        if (tr.toByteArray(Charsets.UTF_8).size > 0xFFFF) out += Issue("TOO_LONG", Severity.ERROR, "Строка длиннее 65535 байт — не помещается в STBL")

        // linguistic
        if (tr == src && TextUtil.hasTranslatableText(src)) out += Issue("SAME_AS_SOURCE", Severity.WARNING, "Перевод совпадает с оригиналом")
        else if (targetLanguage in cyrillicTargets) {
            val latin = Regex("\\b[A-Za-z]{3,}\\b").findAll(Tokens.plainText(tr)).map { it.value }
                .filter { w -> glossary?.isDoNotTranslate(w) != true }.distinct().toList()
            if (latin.isNotEmpty()) out += Issue("LATIN", Severity.WARNING, "Остатки английского текста: ${latin.take(5).joinToString(", ")}")
        }
        if (src.firstOrNull()?.isWhitespace() != tr.firstOrNull()?.isWhitespace() || src.lastOrNull()?.isWhitespace() != tr.lastOrNull()?.isWhitespace())
            out += Issue("WHITESPACE", Severity.WARNING, "Пробелы в начале или конце строки отличаются от оригинала")
        if (tr.contains("  ") && !src.contains("  ")) out += Issue("DOUBLE_SPACE", Severity.WARNING, "Двойной пробел")
        val sp = Tokens.plainText(src).trimEnd().lastOrNull(); val tp = Tokens.plainText(tr).trimEnd().lastOrNull()
        val ends = setOf('.', '!', '?', ':', '…')
        if (sp != null && tp != null && (sp in ends) != (tp in ends)) out += Issue("PUNCT_END", Severity.WARNING, "Знак в конце строки отличается от оригинала")
        val sl = Tokens.plainText(src).trim().length; val tl = Tokens.plainText(tr).trim().length
        if (sl >= 12 && (tl > sl * 3 || tl * 3 < sl)) out += Issue("LENGTH", Severity.WARNING, "Длина перевода сильно отличается от оригинала ($sl → $tl)")

        glossary?.check(src, tr)?.let { out += it }
        return out.filter { it.severity == Severity.ERROR || it.code !in e.acceptedWarnings }
    }

    private fun describeTags(m: Map<String, Int>) = if (m.isEmpty()) "нет" else m.entries.joinToString(" ") { (k, n) -> "<$k>×$n" }

    private fun tagsBalanced(tokens: List<Token>): Boolean {
        val stack = ArrayDeque<String>()
        val voidTags = setOf("br", "img", "hr")
        for (t in tokens) {
            if (t.kind != TokenKind.TAG || t.text.endsWith("/>")) continue
            val sig = t.signature
            if (sig.startsWith("/")) {
                val name = sig.substring(1)
                if (name in voidTags) continue
                if (stack.isEmpty() || stack.removeLast() != name) return false
            } else if (sig !in voidTags) stack.addLast(sig)
        }
        return stack.isEmpty()
    }

    private fun bracketsBalanced(s: String, open: Char, close: Char): Boolean {
        var d = 0
        for (c in s) { if (c == open) d++ else if (c == close) { d--; if (d < 0) return false } }
        return d == 0
    }
}

/** Project-wide checks: inconsistent translations and duplicates. */
object ProjectValidator {
    data class Report(val issues: Map<Int, List<Issue>>) {
        val errors: Int get() = issues.values.sumOf { l -> l.count { it.severity == Severity.ERROR } }
        val warnings: Int get() = issues.values.sumOf { l -> l.count { it.severity == Severity.WARNING } }
        val entriesWithErrors: Int get() = issues.values.count { l -> l.any { it.severity == Severity.ERROR } }
        fun of(entryId: Int): List<Issue> = issues[entryId] ?: emptyList()
    }

    fun run(project: Project, glossary: Glossary? = null): Report {
        val map = HashMap<Int, MutableList<Issue>>()
        for (e in project.entries) {
            val l = Validator.check(e, project.targetLanguage, glossary)
            if (l.isNotEmpty()) map[e.id] = l.toMutableList()
        }
        // same source translated differently
        val bySource = project.entries.filter { it.isTranslated && it.source.isNotEmpty() && it.translation.isNotEmpty() }.groupBy { it.source }
        for ((_, list) in bySource) {
            val variants = list.map { it.translation }.distinct()
            if (variants.size > 1) for (e in list) {
                if ("INCONSISTENT" in e.acceptedWarnings) continue
                map.getOrPut(e.id) { mutableListOf() } += Issue("INCONSISTENT", Severity.WARNING, "Одинаковый оригинал переведён по-разному (${variants.size} вариантов)")
            }
        }
        // duplicate keys inside one table
        for ((_, list) in project.entries.groupBy { it.tableId to it.key }) if (list.size > 1) for (e in list)
            map.getOrPut(e.id) { mutableListOf() } += Issue("DUP_KEY", Severity.ERROR, "Ключ ${e.keyHex} повторяется в таблице")
        return Report(map)
    }

    /** Entries that block final export. */
    fun blocking(report: Report): List<Int> = report.issues.filterValues { l -> l.any { it.severity == Severity.ERROR } }.keys.toList()
}

fun Project.computeStats(report: ProjectValidator.Report? = null): ru.avvomika.ts4.core.model.ProjectStats {
    val real = entries.filter { it.source.isNotEmpty() }
    return ru.avvomika.ts4.core.model.ProjectStats(
        files = files.size, tables = tables.size, strings = real.size,
        translated = real.count { it.isTranslated }, approved = real.count { it.status == EntryStatus.APPROVED },
        review = real.count { it.status == EntryStatus.REVIEW }, errors = report?.entriesWithErrors ?: 0,
        warnings = report?.warnings ?: 0,
        changed = real.count { it.updateMark == ru.avvomika.ts4.core.model.UpdateMark.CHANGED && it.status != EntryStatus.APPROVED },
        added = real.count { it.updateMark == ru.avvomika.ts4.core.model.UpdateMark.NEW && it.status != EntryStatus.APPROVED },
    )
}

fun projectStatus(s: ru.avvomika.ts4.core.model.ProjectStats): ru.avvomika.ts4.core.model.ProjectStatus = when {
    s.strings == 0 || s.translated == 0 -> ru.avvomika.ts4.core.model.ProjectStatus.NEW
    s.changed + s.added > 0 -> ru.avvomika.ts4.core.model.ProjectStatus.NEEDS_UPDATE
    s.review > 0 || s.errors > 0 -> ru.avvomika.ts4.core.model.ProjectStatus.NEEDS_REVIEW
    s.translated == s.strings -> ru.avvomika.ts4.core.model.ProjectStatus.READY
    else -> ru.avvomika.ts4.core.model.ProjectStatus.IN_PROGRESS
}
