package ru.avvomika.ts4.core

import kotlinx.coroutines.runBlocking
import ru.avvomika.ts4.core.ai.*
import ru.avvomika.ts4.core.formats.*
import ru.avvomika.ts4.core.io.ChannelSource
import ru.avvomika.ts4.core.io.FormatException
import ru.avvomika.ts4.core.model.*
import ru.avvomika.ts4.core.report.ReportScope
import ru.avvomika.ts4.core.report.Reports
import ru.avvomika.ts4.core.tm.TmEntry
import ru.avvomika.ts4.core.tm.TranslationMemory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.*

class FormatsAndStoreTest {
    private fun project(): Project {
        val f = TestData.file("generated/BigTestMod_v1.package")
        val p = Project(id = "fmt", name = "Fmt Test", createdAt = 0, updatedAt = 0)
        ChannelSource.open(f).use { PackageImporter.addTo(p, PackageImporter.importPackage(it, f.name, f.path, 1, 1, 1, 0, 0x12)) }
        return p
    }

    private fun translated(): Project = project().also { p ->
        p.entries.filter { it.source.isNotEmpty() }.forEachIndexed { i, e -> if (i % 3 == 0) EntryEditor.setTranslation(e, "Перевод №$i\\nвторая строка «ёлка» & <тест>", EntryStatus.TRANSLATED, "t") }
    }

    private fun assertSameTranslations(a: Project, b: Project) {
        val m = a.entries.associate { it.id to it.translation }
        var n = 0
        for (e in b.entries) if (e.isTranslated && e.translation.startsWith("Перевод")) { assertEquals(m[e.id], e.translation); n++ }
        assertEquals(a.entries.count { it.translation.startsWith("Перевод") }, n)
    }

    @Test fun `DP STBL Editor XML roundtrip`() {
        val p = translated()
        val t = p.tables.first()
        val xml = XmlFormats.writeDp(p.entries.filter { it.tableId == t.id })
        assertTrue(xml.toString(Charsets.UTF_8).contains("<StblData>"))
        val items = XmlFormats.read(xml, "S4_220557DA_80000000_%016X.xml".format(t.targetInstance(0x12)))
        val fresh = project()
        TranslationApplier.apply(fresh, items)
        val expected = p.entries.filter { it.tableId == t.id && it.translation.startsWith("Перевод") }
        for (e in expected) assertEquals(e.translation, fresh.entries.first { it.id == e.id }.translation)
    }

    @Test fun `Translator XML, S4S JSON, CSV and XLSX roundtrips`() {
        val p = translated()
        val es = p.entries
        for ((name, bytes, reader) in listOf(
            Triple("translator.xml", XmlFormats.writeTranslator(p, es)) { b: ByteArray -> XmlFormats.read(b) },
            Triple("s4s.json", S4sJson.write(es, 0x12)) { b: ByteArray -> S4sJson.read(b) },
            Triple("table.csv", Reports.csv(p)) { b: ByteArray -> Csv.toImported(Csv.parse(b.toString(Charsets.UTF_8))) },
            Triple("table.xlsx", Reports.xlsx(p)) { b: ByteArray -> Csv.toImported(Xlsx.read(b)) },
        )) {
            TestData.tmp(name).writeBytes(bytes)
            val expectedApplied = p.entries.count { it.translation.startsWith("Перевод") }
            val fresh = project()
            val r = TranslationApplier.apply(fresh, reader(bytes))
            println("$name: ${bytes.size} bytes, $r")
            assertEquals(expectedApplied, r.applied, "only real translations are imported from $name")
            assertSameTranslations(p, fresh)
        }
    }

    @Test fun `xlsx opens as a valid zip with expected parts`() {
        val b = Reports.xlsx(translated(), ReportScope.ALL)
        val rows = Xlsx.read(b)
        assertEquals(listOf("Файл", "Таблица STBL", "Ключ", "Оригинал", "Перевод", "Статус", "Примечание"), rows[0])
        assertEquals(5101 + 1, rows.size)
    }

    @Test fun `zip import blocks path traversal and skips scripts`() {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            fun put(n: String, d: ByteArray) { z.putNextEntry(ZipEntry(n)); z.write(d); z.closeEntry() }
            put("Mod/MyMod.package", TestData.file("generated/BigTestMod_v1.package").readBytes())
            put("../../evil.package", byteArrayOf(1, 2, 3))
            put("Mod/script.ts4script", byteArrayOf(1))
        }
        val r = ZipImport.extract(ByteArrayInputStream(bos.toByteArray()))
        assertEquals(listOf("MyMod.package"), r.files.map { it.name })
        assertTrue(r.skipped.any { it.contains("evil") && it.contains("небезопасный") })
        assertEquals(1, Diagnostics.zipWarnings(r.skipped).size)
        assertFailsWith<FormatException> { ZipImport.extract(ByteArrayInputStream("garbage".toByteArray())).also { if (it.files.isEmpty()) throw FormatException("empty") } }
    }

    @Test fun `diagnostics finds literal text in XML tuning`() {
        val f = ChannelSource.open(TestData.file("generated/BigTestMod_v1.package")).use { Diagnostics.scan(it) }
        println(f)
        assertTrue(f.any { fi -> fi.details.any { it.contains("Literal English Name") } })
    }

    @Test fun `store saves atomically and recovers from a corrupted file`() {
        val dir = TestData.tmp("store").apply { deleteRecursively() }
        val store = ProjectStore(dir)
        val p = translated()
        store.save(p); store.save(p, backup = true)
        assertEquals(p.entries.size, store.load(p.id).entries.size)
        store.file(p.id).writeText("{ broken json")
        val back = store.load(p.id)
        assertEquals(p.entries.size, back.entries.size, "restored from .bak")
        assertEquals(1, store.summaries().size)
        val s = store.summaries().single()
        println("summary: $s")
        assertEquals(5101, s.stats.strings)
        // device transfer archive
        val arch = ByteArrayOutputStream(); store.exportArchive(arch, listOf(p.id), includeOriginals = false, includeTm = true)
        val other = ProjectStore(TestData.tmp("store2").apply { deleteRecursively() })
        val imp = other.importArchive(ByteArrayInputStream(arch.toByteArray())) {}
        assertEquals(1, imp.projects); assertEquals(p.entries.size, other.load(p.id).entries.size)
        store.closeSession()
        assertFalse(ProjectStore(dir).recoveredFromCrash)
    }

    @Test fun `translation memory exact and fuzzy`() {
        val tm = TranslationMemory(listOf(
            TmEntry("Chat with {0.SimFirstName} about hobby", "Поговорить с {0.SimFirstName} о хобби"),
            TmEntry("Ask about the weather", "Спросить о погоде"),
        ))
        assertEquals(100, tm.search("Chat with {0.SimFirstName} about hobby", 0x12).first().score)
        val fz = tm.search("Chat with {0.SimFirstName} about hobbies", 0x12)
        assertTrue(fz.isNotEmpty() && fz.first().score in 80..99, fz.toString())
        assertTrue(tm.search("Completely different text here", 0x12).isEmpty())
        // performance on a 50k memory
        val big = TranslationMemory((0 until 50_000).map { TmEntry("Interaction number $it with object ${it % 300}", "Взаимодействие $it") })
        val t0 = System.nanoTime()
        repeat(100) { assertTrue(big.search("Interaction number ${it * 7} with object 12", 0x12).isNotEmpty()) }
        val ms = (System.nanoTime() - t0) / 1e6 / 100
        println("TM fuzzy search on 50k entries: %.1f ms/query".format(ms))
    }

    @Test fun `dct dictionary of the original Translator`() {
        // build a v4 .dct exactly as storages/dictionaries.py save_standalone() does
        val json = """[[123456, "Hello {0.SimFirstName}", "Привет, {0.SimFirstName}", ""], [654321, "Bye", "Пока", "note"]]"""
        val content = ru.avvomika.ts4.core.dbpf.Compression.deflate(json.toByteArray())
        val w = ru.avvomika.ts4.core.io.ByteWriter()
        w.bytes("DCT".toByteArray()); w.u8(4); w.u32(content.size); w.u8(1); w.bytes(content)
        val items = TranslatorDct.read(w.toByteArray())
        assertEquals(2, items.size); assertEquals("Пока", items[1].translation); assertEquals(123456, items[0].key)
    }

    @Test fun `AI job applies results, respects approved strings and the spend limit`() = runBlocking {
        val p = project()
        val approved = p.entries.first { it.source.isNotEmpty() }
        EntryEditor.setTranslation(approved, "Утверждено", EntryStatus.APPROVED, "manual")
        val fake = object : MachineTranslator {
            var calls = 0
            override fun translate(items: List<AiItem>, mode: AiMode, sourceLang: Int, targetLang: Int, glossary: List<Pair<String, String>>): AiResponse {
                calls++
                // emulate an LLM answer with markdown fence
                val text = "```json\n[" + items.joinToString(",") { """{"id": ${it.id}, "translation": ${kotlinx.serialization.json.JsonPrimitive("RU " + it.text)}}""" } + "]\n```"
                return AiResponse(LlmTranslator.parse(text, items), AiUsage(100_000, 100_000))
            }
        }
        val profile = AiProfile("x", "x", AiProvider.ANTHROPIC, inputPricePerM = 4.0, outputPricePerM = 20.0, batchSize = 10)
        val entries = p.entries.filter { it.source.isNotEmpty() }.take(100)
        val est = AiJob.estimate(entries, profile, AiSettings.DEFAULT_SYSTEM_PROMPT, AiMode.TRANSLATE)
        println("estimate: $est")
        var saves = 0
        val res = AiJob(fake, profile, spendLimitUsd = 5.0).run(p, entries, AiMode.TRANSLATE, false, {}, { saves++ })
        println("job: $res, saves=$saves, calls=${fake.calls}")
        assertEquals("Утверждено", approved.translation)
        assertNotNull(res.stoppedReason) // each batch costs $2.4 → stops after the limit
        assertEquals(3, fake.calls)
        assertTrue(p.entries.count { it.machine && it.status == EntryStatus.REVIEW } > 0)
    }
}
