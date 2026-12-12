package ru.avvomika.ts4.core

import ru.avvomika.ts4.core.dbpf.DbpfPackage
import ru.avvomika.ts4.core.dbpf.ResourceKey
import ru.avvomika.ts4.core.io.ChannelSource
import ru.avvomika.ts4.core.io.FormatException
import ru.avvomika.ts4.core.stbl.Fnv
import ru.avvomika.ts4.core.stbl.Languages
import ru.avvomika.ts4.core.stbl.StringTable
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Reading real package/STBL files from the S4TK test suite (made with Sims 4 Studio / S4PE / the game). */
class DbpfStblTest {
    private fun open(name: String) = DbpfPackage.open(ChannelSource.open(TestData.file("s4tk/$name")))

    @Test fun `zlib STBL in real package matches S4TK`() {
        open("CompleteTrait.package").use { p ->
            val st = p.stblEntries().single()
            val table = StringTable.decode(p.readContent(st))
            val ref = ExternalVerifiers.s4tk(TestData.file("s4tk/CompleteTrait.package"))
            println("CompleteTrait STBL ${st.key}: ${table.entries.map { it.keyHex to it.value }}")
            if (ref != null) {
                val r = ref.tables["%016x".format(st.key.instance)]!!
                assertEquals(r, table.entries.map { "%08x".format(it.key.toLong() and 0xFFFFFFFFL) to it.value })
            }
        }
    }

    @Test fun `RefPack internal compression is decoded`() {
        open("InternalCompression.package").use { p ->
            val e = p.stblEntries().single()
            assertEquals(0xFFFF, e.compression)
            val t = StringTable.decode(p.readContent(e))
            assertTrue(t.entries.isNotEmpty())
            val ref = ExternalVerifiers.s4tk(TestData.file("s4tk/InternalCompression.package"))
            if (ref != null) assertEquals(ref.tables.values.single().map { it.second }, t.entries.map { it.value })
            println("RefPack STBL: ${t.entries.size} strings, first='${t.entries.first().value}'")
        }
    }

    @Test fun `deleted records are skipped`() {
        open("DeletedRecord.package").use { p -> assertEquals(1, p.entries.size); assertEquals(0, p.resources.size) }
    }

    @Test fun `empty package`() { open("Empty.package").use { assertEquals(0, it.resources.size) } }

    @Test fun `corrupt packages give a clear error instead of a crash`() {
        assertFailsWith<FormatException> { open("Corrupt.package") }
        assertFailsWith<FormatException> { open("CorruptHeader.package") }
        assertFailsWith<FormatException> { DbpfPackage.open(ru.avvomika.ts4.core.io.ByteArraySource(ByteArray(10))) }
        assertFailsWith<FormatException> { DbpfPackage.open(ru.avvomika.ts4.core.io.ByteArraySource("not a package at all, just text that is long enough to have a header........................................".toByteArray())) }
    }

    @Test fun `STBL files decode and re-encode byte-identically`() {
        for (n in listOf("Normal.stbl", "SpecialChars.stbl", "RepeatedStrings.stbl", "Empty.stbl")) {
            val bytes = TestData.file("s4tk/$n").readBytes()
            val t = StringTable.decode(bytes)
            assertContentEquals(bytes, t.encode(), "roundtrip $n")
            println("$n: ${t.entries.map { it.value }}")
        }
        assertFailsWith<FormatException> { StringTable.decode(TestData.file("s4tk/Corrupt.stbl").readBytes()) }
        assertFailsWith<FormatException> { StringTable.decode(TestData.file("s4tk/CorruptHeader.stbl").readBytes()) }
    }

    @Test fun `language byte handling keeps the other 56 bits`() {
        val inst = 0x00A1B2C3D4E5F6L or (0x08L shl 56)
        assertEquals(0x08, Languages.codeOf(inst))
        assertEquals(0x1200A1B2C3D4E5F6L, Languages.withLanguage(inst, 0x12))
        assertEquals(0x00A1B2C3D4E5F6L, Languages.baseOf(inst))
    }

    @Test fun `FNV hashes match known values`() {
        // reference values computed with the original Translator's fnv32/fnv64 (utils/functions.py)
        assertEquals(0x050C5D7E, Fnv.fnv32("a"))
        assertEquals(0xAF63BD4C8601B7BEuL.toLong(), Fnv.fnv64("a"))
    }

    @Test fun `resource key name parsing`() {
        assertEquals(ResourceKey(0x220557DA, 0x80000000.toInt(), 0x12000000ABCDEF01L), ResourceKey.parse("S4_220557DA_80000000_12000000ABCDEF01.stbl"))
        assertEquals(ResourceKey(0x220557DA, 0, 0x0011223344556677L), ResourceKey.parse("00000000!0011223344556677.220557da"))
    }
}
