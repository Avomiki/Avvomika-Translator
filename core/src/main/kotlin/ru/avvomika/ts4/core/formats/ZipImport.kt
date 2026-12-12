package ru.avvomika.ts4.core.formats

import ru.avvomika.ts4.core.io.FormatException
import java.io.InputStream
import java.util.zip.ZipInputStream

/** Extracts supported files from a ZIP safely: no path traversal, size limits against zip bombs. */
object ZipImport {
    val supported = listOf(".package", ".stbl", ".xml", ".json", ".binary", ".dct", ".csv", ".xlsx")
    const val MAX_FILE = 1024L * 1024 * 1024
    const val MAX_TOTAL = 3L * 1024 * 1024 * 1024
    const val MAX_ENTRIES = 20_000

    data class Extracted(val name: String, val path: String, val bytes: ByteArray)

    /** Skipped entries (scripts etc.) are reported but never extracted or executed. */
    data class Result(val files: List<Extracted>, val skipped: List<String>)

    fun extract(input: InputStream, maxFile: Long = MAX_FILE): Result {
        val files = mutableListOf<Extracted>()
        val skipped = mutableListOf<String>()
        var total = 0L
        var count = 0
        try {
            ZipInputStream(input).use { z ->
                var e = z.nextEntry
                while (e != null) {
                    if (++count > MAX_ENTRIES) throw FormatException("Слишком много файлов в архиве")
                    val path = e.name.replace('\\', '/')
                    val name = path.substringAfterLast('/')
                    val bad = path.startsWith("/") || path.split('/').any { it == ".." } || path.contains(':')
                    when {
                        e.isDirectory -> {}
                        bad -> skipped += "$path (небезопасный путь)"
                        supported.none { name.lowercase().endsWith(it) } -> skipped += path
                        else -> {
                            val buf = java.io.ByteArrayOutputStream()
                            val tmp = ByteArray(64 * 1024)
                            var size = 0L
                            while (true) {
                                val n = z.read(tmp); if (n < 0) break
                                size += n; total += n
                                if (size > maxFile) throw FormatException("Файл $path в архиве слишком большой")
                                if (total > MAX_TOTAL) throw FormatException("Архив распаковывается в слишком большой объём")
                                buf.write(tmp, 0, n)
                            }
                            files += Extracted(name, path, buf.toByteArray())
                        }
                    }
                    e = z.nextEntry
                }
            }
        } catch (e: FormatException) { throw e } catch (e: Exception) {
            throw FormatException("Повреждённый или неподдерживаемый ZIP: ${e.message}", e)
        }
        return Result(files, skipped)
    }
}
