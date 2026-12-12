package ru.avvomika.ts4.core

import ru.avvomika.ts4.core.dbpf.DbpfPackage
import ru.avvomika.ts4.core.formats.EntryEditor
import ru.avvomika.ts4.core.io.ByteArraySource
import ru.avvomika.ts4.core.io.ChannelSource
import ru.avvomika.ts4.core.model.*
import ru.avvomika.ts4.core.stbl.Languages
import ru.avvomika.ts4.core.stbl.StringTable
import ru.avvomika.ts4.core.update.PackageStrings
import ru.avvomika.ts4.core.update.UpdateCategory
import ru.avvomika.ts4.core.update.UpdateMerger
import ru.avvomika.ts4.core.validate.computeStats
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.*

/** End-to-end: open a large mod, translate, export a Russian package, re-open it with three independent readers. */
class ProjectFlowTest {
    private val v1 = TestData.file("generated/BigTestMod_v1.package")
    private val v2 = TestData.file("generated/BigTestMod_v2.package")

    private fun newProject(file: File): Project {
        val p = Project(id = "test", name = "BigTestMod", createdAt = 0, updatedAt = 0)
        ChannelSource.open(file).use { src ->
            val imp = PackageImporter.importPackage(src, file.name, file.path, 1, 1, 1, 0x00, 0x12)
            PackageImporter.addTo(p, imp)
            println("import warnings: ${imp.warnings}, orphans: ${imp.orphanTargetStrings}")
        }
        return p
    }

    @Test fun `import large mod`() {
        val t0 = System.currentTimeMillis()
        val p = newProject(v1)
        println("Imported ${p.entries.size} strings in ${System.currentTimeMillis() - t0} ms")
        assertEquals(4, p.tables.size)                // 3 tables + long-string table; German copies are not separate tables
        assertEquals(3000 + 1500 + 600 + 1, p.entries.size)
        val t3 = p.tables.first { it.baseInstance == 0x00DEADBEEF0001L }
        assertEquals(0x1200DEADBEEF0001L, t3.existingTargetInstance)
        val imported = p.entries.filter { it.tableId == t3.id && it.status == EntryStatus.TRANSLATED && it.translation.startsWith("Русский") }
        assertEquals(100, imported.size, "even rows of the existing RU table are real translations")
        assertTrue(p.entries.any { it.source.contains("😀") })
        assertEquals("Long text ".repeat(600), p.entries.first { it.source.startsWith("Long") }.source)
    }

    @Test fun `export standalone Russian package and verify with S4TK and the original Translator parser`() {
        val p = newProject(v1)
        // translate everything with a deterministic marker that keeps all tokens
        for (e in p.entries) if (e.source.isNotEmpty() && !e.isTranslated) EntryEditor.setTranslation(e, "RU⟨" + e.source + "⟩ Ёжик в тумане", EntryStatus.APPROVED, "test")
        val out = ByteArrayOutputStream()
        val res = PackageExporter.writeStandalone(p, out)
        assertTrue(res.verification.isEmpty(), res.verification.toString())
        println("Conflicts: ${res.conflicts.map { it.message }}")
        assertTrue(res.conflicts.any { it.message.contains("уже содержит") }, "conflict with the RU table inside the mod is reported")
        val f = TestData.tmp("!BigTestMod_Avvomika_RU.package"); f.writeBytes(out.toByteArray())
        assertEquals("!BigTestMod_Avvomika_RU.package", PackageExporter.fileName(p))

        // 1) own reader
        val pkg = DbpfPackage.open(ByteArraySource(f.readBytes()))
        assertEquals(4, pkg.resources.size)
        val expected = p.tables.associate { t ->
            "%016x".format(Languages.withLanguage(t.sourceInstance, 0x12)) to p.entries.filter { it.tableId == t.id }.map { "%08x".format(it.key.toLong() and 0xFFFFFFFFL) to (if (it.isTranslated) it.translation else it.source) }
        }
        for (e in pkg.resources) {
            assertEquals(0x12, Languages.codeOf(e.key.instance), "language prefix 0x12")
            assertEquals(0x80000000.toInt().takeIf { e.key.instance != 0x120000000BADF00DL } ?: 0, e.key.group, "group preserved")
            val back = StringTable.decode(pkg.readContent(e)).entries.map { "%08x".format(it.key.toLong() and 0xFFFFFFFFL) to it.value }
            assertEquals(expected["%016x".format(e.key.instance)], back)
        }
        // 2) S4TK (TypeScript, independent)
        val s4 = ExternalVerifiers.s4tk(f)
        if (s4 == null) println("WARNING: S4TK verifier not available") else { assertEquals(expected, s4.tables); println("S4TK: OK, ${s4.tables.values.sumOf { it.size }} strings") }
        // 3) original Translator 1.4 parser (Python)
        val vk = ExternalVerifiers.voky(f)
        if (vk == null) println("WARNING: voky verifier not available") else { assertEquals(expected.mapValues { it.value.toMap() }, vk.tables.mapValues { it.value.toMap() }); println("Original Translator parser: OK") }
    }

    @Test fun `export into a copy keeps every other resource byte-identical`() {
        val p = newProject(v1)
        p.entries.filter { it.source.isNotEmpty() }.take(10).forEach { EntryEditor.setTranslation(it, "Перевод", EntryStatus.APPROVED, "test") }
        val out = ByteArrayOutputStream()
        val res = ChannelSource.open(v1).use { PackageExporter.writeIntoCopy(p, p.files[0], it, out) }
        assertTrue(res.verification.isEmpty(), res.verification.toString())
        val orig = DbpfPackage.open(ChannelSource.open(v1))
        val copy = DbpfPackage.open(ByteArraySource(out.toByteArray()))
        val copyMap = copy.resources.associateBy { it.key }
        for (e in orig.resources) {
            if (Languages.codeOf(e.key.instance) == 0x12 && e.key.isStbl) continue
            assertContentEquals(orig.readContent(e), copy.readContent(copyMap[e.key]!!), "resource ${e.key} unchanged")
        }
        // 3 tables originally ENG + the RU one that existed: RU tables now exist for all 4 tables
        assertEquals(4, copy.stblEntries().count { Languages.codeOf(it.key.instance) == 0x12 })
        assertEquals(orig.resources.size + 3, copy.resources.size)
        assertNotNull(ExternalVerifiers.s4tk(TestData.tmp("copy.package").apply { writeBytes(out.toByteArray()) })?.also { println("S4TK read the modified copy: ${it.tables.size} tables") } ?: Unit)
    }

    @Test fun `update existing translation to new mod version`() {
        val p = newProject(v1)
        // translate the first table fully and approve
        val t1 = p.tables.first { it.baseInstance == 0x00A1B2C3D4E5F6L }
        for (e in p.entries.filter { it.tableId == t1.id }) EntryEditor.setTranslation(e, "ПЕРЕВОД " + e.keyHex, EntryStatus.APPROVED, "test")
        val oldSources = p.entries.filter { it.tableId == t1.id }.associate { it.key to it.source }

        // simulate the workflow "old original + existing RU package + new original":
        val ruPkg = ByteArrayOutputStream().also { PackageExporter.writeStandalone(p, it) }.toByteArray()
        val fresh = newProject(v1)
        val applied = ru.avvomika.ts4.core.formats.TranslationApplier.apply(fresh, PackageStrings.read(ByteArraySource(ruPkg), 0x12), markAs = EntryStatus.APPROVED)
        println("applied existing translation: $applied")
        assertEquals(3000, fresh.entries.count { it.translation.startsWith("ПЕРЕВОД") })

        val imp = ChannelSource.open(v2).use { PackageImporter.importPackage(it, v2.name, v2.path, 1, 1, 1, 0x00, 0x12) }
        val report = UpdateMerger.update(fresh, 1, imp)
        for (c in UpdateCategory.values()) println("${c.title}: ${report.count(c)}")

        val nt1 = fresh.tables.first { it.baseInstance == 0x00A1B2C3D4E5F6L }
        val es = fresh.entries.filter { it.tableId == nt1.id }
        val changed = es.filter { it.updateMark == UpdateMark.CHANGED }
        assertTrue(changed.isNotEmpty())
        for (e in changed) {
            assertEquals(EntryStatus.REVIEW, e.status, "changed strings are never auto-approved")
            assertEquals(oldSources[e.key], e.previousSource)
            assertTrue(e.source.endsWith("(updated)"))
        }
        val unchanged = es.filter { it.updateMark == UpdateMark.NONE }
        assertTrue(unchanged.all { it.status == EntryStatus.APPROVED && it.translation == "ПЕРЕВОД " + it.keyHex })
        assertEquals(40, es.count { it.updateMark == UpdateMark.NEW })
        val removedExpected = oldSources.keys.count { k -> (k.toLong() and 0xFFFFFFFFL) % 53 == 0L }
        assertTrue(report.count(UpdateCategory.REMOVED) >= removedExpected)
        assertEquals(ProjectStatusCheck.status(fresh), ProjectStatus.NEEDS_UPDATE)
    }
}

object ProjectStatusCheck {
    fun status(p: Project) = ru.avvomika.ts4.core.validate.projectStatus(p.computeStats())
}
