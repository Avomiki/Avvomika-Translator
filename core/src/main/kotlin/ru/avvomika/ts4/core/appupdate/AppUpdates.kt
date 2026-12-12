package ru.avvomika.ts4.core.appupdate

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest

/** One file attached to a GitHub release. */
@Serializable
data class ReleaseAsset(
    val name: String,
    val size: Long = 0,
    @SerialName("browser_download_url") val url: String,
)

/** The parts of the GitHub "latest release" answer the app needs. */
@Serializable
data class AppRelease(
    @SerialName("tag_name") val tag: String,
    val name: String? = null,
    val body: String? = null,
    @SerialName("html_url") val pageUrl: String = "",
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    val assets: List<ReleaseAsset> = emptyList(),
) {
    val version: String get() = tag.removePrefix("v").removePrefix("V")
}

sealed interface UpdateCheck {
    data class Available(val release: AppRelease) : UpdateCheck
    data class UpToDate(val latest: String) : UpdateCheck
    data class Failed(val message: String) : UpdateCheck
}

/**
 * Checks the project's public GitHub releases for a newer version and downloads its files.
 * Nothing is sent except an anonymous request for the latest release; no account or token is involved.
 */
object AppUpdates {
    const val REPO = "Avomiki/Avvomika-Translator"
    const val RELEASES_PAGE = "https://github.com/$REPO/releases/latest"
    private const val API = "https://api.github.com/repos/$REPO/releases/latest"
    const val SUMS_FILE = "SHA256SUMS.txt"

    private val json = Json { ignoreUnknownKeys = true }

    /** Compares dotted versions numerically: "1.10.0" > "1.9.3". Non-numeric parts count as 0. */
    fun compare(a: String, b: String): Int {
        fun parts(v: String) = v.trim().removePrefix("v").substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val x = parts(a); val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        return 0
    }

    fun parseRelease(text: String): AppRelease = json.decodeFromString(AppRelease.serializer(), text)

    fun evaluate(release: AppRelease, currentVersion: String): UpdateCheck =
        if (!release.draft && !release.prerelease && compare(release.version, currentVersion) > 0) UpdateCheck.Available(release)
        else UpdateCheck.UpToDate(release.version)

    fun check(currentVersion: String, apiUrl: String = API): UpdateCheck {
        val c = try { open(apiUrl, accept = "application/vnd.github+json") } catch (e: IOException) {
            return UpdateCheck.Failed("Нет связи с GitHub: ${e.message ?: e.javaClass.simpleName}")
        }
        try {
            return when (val code = c.responseCode) {
                200 -> evaluate(parseRelease(c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }), currentVersion)
                404 -> UpdateCheck.Failed("Релизы не найдены. Репозиторий должен быть публичным, и в нём должен быть хотя бы один опубликованный релиз.")
                403, 429 -> UpdateCheck.Failed("GitHub временно ограничил число проверок с этого адреса. Попробуйте через час.")
                else -> UpdateCheck.Failed("GitHub ответил кодом $code.")
            }
        } catch (e: Exception) {
            return UpdateCheck.Failed("Не удалось прочитать ответ GitHub: ${e.message ?: e.javaClass.simpleName}")
        } finally { c.disconnect() }
    }

    /** `SHA256SUMS.txt` (sha256sum format) → file name to lowercase hex digest. */
    fun parseSums(text: String): Map<String, String> = text.lineSequence().mapNotNull { line ->
        val m = Regex("^([0-9a-fA-F]{64})\\s+\\*?(.+)$").find(line.trim()) ?: return@mapNotNull null
        m.groupValues[2].trim() to m.groupValues[1].lowercase()
    }.toMap()

    fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Downloads [asset] into [dir] and checks it against the release's SHA256SUMS.txt when the release has one.
     * Writes to a temporary file first, so a broken download never looks like a finished one.
     */
    fun download(release: AppRelease, asset: ReleaseAsset, dir: File, progress: (done: Long, total: Long) -> Unit = { _, _ -> }, cancelled: () -> Boolean = { false }): File {
        dir.mkdirs()
        dir.listFiles()?.filter { it.name != asset.name }?.forEach { it.delete() } // keep only the newest download
        val target = File(dir, asset.name)
        val expected = release.assets.firstOrNull { it.name == SUMS_FILE }?.let { s ->
            val c = open(s.url)
            try {
                if (c.responseCode != 200) throw IOException("Не удалось скачать контрольные суммы (код ${c.responseCode})")
                parseSums(c.inputStream.bufferedReader().use { it.readText() })[asset.name]
            } finally { c.disconnect() }
        }
        if (target.isFile && expected != null && target.length() == asset.size && sha256(target) == expected) return target

        val tmp = File(dir, asset.name + ".part")
        val c = open(asset.url)
        try {
            if (c.responseCode != 200) throw IOException("Сервер ответил кодом ${c.responseCode}")
            val total = c.contentLengthLong.takeIf { it > 0 } ?: asset.size
            c.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16); var done = 0L; var last = 0L
                    while (true) {
                        if (cancelled()) throw InterruptedException("Загрузка отменена")
                        val n = input.read(buf); if (n < 0) break
                        out.write(buf, 0, n); done += n
                        if (done - last > 256 * 1024) { progress(done, total); last = done }
                    }
                    progress(done, total)
                }
            }
        } catch (e: Throwable) { tmp.delete(); throw e } finally { c.disconnect() }

        if (asset.size > 0 && tmp.length() != asset.size) { tmp.delete(); throw IOException("Файл скачался не полностью (${tmp.length()} из ${asset.size} байт)") }
        if (expected != null) {
            val actual = sha256(tmp)
            if (actual != expected) { tmp.delete(); throw IOException("Контрольная сумма не совпала — файл повреждён или подменён. Установка отменена.") }
        }
        target.delete()
        if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
        return target
    }

    private fun open(url: String, accept: String = "application/octet-stream"): HttpURLConnection {
        var u = url
        repeat(5) {
            val c = URI(u).toURL().openConnection() as HttpURLConnection
            c.connectTimeout = 15_000; c.readTimeout = 60_000
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", "AVVOMIKA-Updater")
            c.setRequestProperty("Accept", accept)
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location") ?: return c
                c.disconnect()
                val next = URI(u).resolve(loc)
                if (next.scheme != "https") throw IOException("Небезопасное перенаправление: $next")
                u = next.toString(); return@repeat
            }
            return c
        }
        throw IOException("Слишком много перенаправлений")
    }
}
