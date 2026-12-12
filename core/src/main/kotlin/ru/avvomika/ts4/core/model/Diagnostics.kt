package ru.avvomika.ts4.core.model

import ru.avvomika.ts4.core.dbpf.DbpfPackage
import ru.avvomika.ts4.core.io.DataSource

/**
 * Looks for player-visible text that is NOT in string tables, so the user knows why some text may stay English.
 * Read-only: scripts, executables and unknown binary resources are never modified.
 */
object Diagnostics {
    data class Finding(val title: String, val details: List<String>)

    private val hexRef = Regex("^\\s*0x[0-9A-Fa-f]{1,8}\\s*(<!--.*-->)?\\s*$")
    private val textFields = Regex("<T n=\"(display_name|name|description|tooltip|text|title|subtext|notification_text|button_text|disabled_tooltip)\"[^>]*>([^<]+)</T>")

    fun scan(source: DataSource, maxResources: Int = 4000, maxSize: Int = 2 shl 20): List<Finding> {
        val pkg = DbpfPackage.open(source)
        val out = mutableListOf<Finding>()
        val gfx = pkg.resources.count { it.key.type == 0x62ECC59A }
        if (gfx > 0) out += Finding("Интерфейсные ресурсы Gfx: $gfx", listOf("Flash/Scaleform-интерфейс может содержать встроенный текст. Такие ресурсы программа не изменяет."))
        var xmlCount = 0
        val literal = mutableListOf<String>()
        for (e in pkg.resources.take(maxResources)) {
            if (e.key.type == 0x220557DA || e.memSize > maxSize || e.memSize <= 0) continue
            val data = try { pkg.readContent(e) } catch (_: Exception) { continue }
            if (data.size < 5) continue
            val head = String(data, 0, minOf(data.size, 64), Charsets.UTF_8).trimStart('﻿', ' ', '\n', '\r')
            if (!head.startsWith("<?xml") && !head.startsWith("<I ") && !head.startsWith("<M ") && !head.startsWith("<combined")) continue
            xmlCount++
            val xml = data.toString(Charsets.UTF_8)
            for (m in textFields.findAll(xml)) {
                val v = m.groupValues[2]
                if (!hexRef.matches(v) && v.any { it.isLetter() } && v.contains(' ')) {
                    if (literal.size < 30) literal += "${e.key}: ${m.groupValues[1]} = «${v.take(80)}»"
                }
            }
        }
        if (xmlCount > 0) out += Finding("XML-ресурсы (тюнинг): $xmlCount", if (literal.isEmpty()) listOf("Текстовые поля ссылаются на строки STBL — хорошо.") else listOf("Найден текст прямо в XML (не будет переведён через STBL):") + literal)
        return out
    }

    fun zipWarnings(skipped: List<String>): List<Finding> {
        val scripts = skipped.filter { it.lowercase().endsWith(".ts4script") || it.lowercase().endsWith(".py") || it.lowercase().endsWith(".pyc") }
        return if (scripts.isEmpty()) emptyList() else listOf(Finding("Скриптовые файлы: ${scripts.size}",
            listOf("Скрипты (.ts4script/.py) могут выводить текст, который не находится в STBL. Программа их не открывает и не изменяет.") + scripts.take(10)))
    }
}
