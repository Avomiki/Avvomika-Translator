package ru.avvomika.ts4.core

import ru.avvomika.ts4.core.appupdate.AppUpdates
import ru.avvomika.ts4.core.appupdate.UpdateCheck
import kotlin.test.*

class AppUpdatesTest {
    @Test fun versionsCompareNumerically() {
        assertTrue(AppUpdates.compare("1.10.0", "1.9.3") > 0)
        assertTrue(AppUpdates.compare("v1.0.1", "1.0.0") > 0)
        assertEquals(0, AppUpdates.compare("1.0", "1.0.0"))
        assertTrue(AppUpdates.compare("1.0.0", "1.0.1") < 0)
        assertTrue(AppUpdates.compare("2.0.0-beta", "1.99.99") > 0)
    }

    // the shape of a real GitHub /releases/latest answer (trimmed)
    private val sample = """
        {"url":"x","html_url":"https://github.com/Avomiki/Avvomika-Translator/releases/tag/v1.0.1","id":1,"tag_name":"v1.0.1",
         "name":"AVVOMIKA 1.0.1","draft":false,"prerelease":false,"body":"Что нового:\r\n- автообновление",
         "author":{"login":"someone"},
         "assets":[
          {"name":"AVVOMIKA-1.0.1.apk","size":1600000,"content_type":"application/vnd.android.package-archive","browser_download_url":"https://github.com/Avomiki/Avvomika-Translator/releases/download/v1.0.1/AVVOMIKA-1.0.1.apk"},
          {"name":"AVVOMIKA-Setup-1.0.1.exe","size":98980045,"browser_download_url":"https://github.com/Avomiki/Avvomika-Translator/releases/download/v1.0.1/AVVOMIKA-Setup-1.0.1.exe"},
          {"name":"SHA256SUMS.txt","size":300,"browser_download_url":"https://github.com/Avomiki/Avvomika-Translator/releases/download/v1.0.1/SHA256SUMS.txt"}]}
    """.trimIndent()

    @Test fun parsesLatestRelease() {
        val r = AppUpdates.parseRelease(sample)
        assertEquals("1.0.1", r.version)
        assertEquals(3, r.assets.size)
        assertEquals(98980045, r.assets[1].size)
        assertTrue(AppUpdates.evaluate(r, "1.0.0") is UpdateCheck.Available)
        assertTrue(AppUpdates.evaluate(r, "1.0.1") is UpdateCheck.UpToDate)
        assertTrue(AppUpdates.evaluate(r.copy(prerelease = true), "1.0.0") is UpdateCheck.UpToDate)
    }

    @Test fun parsesSha256Sums() {
        val h = "a".repeat(64); val g = "B".repeat(64)
        val m = AppUpdates.parseSums("$h  AVVOMIKA-1.0.1.apk\n$g *AVVOMIKA-Setup-1.0.1.exe\n\ngarbage line\n")
        assertEquals(h, m["AVVOMIKA-1.0.1.apk"])
        assertEquals("b".repeat(64), m["AVVOMIKA-Setup-1.0.1.exe"])
        assertEquals(2, m.size)
    }
}
