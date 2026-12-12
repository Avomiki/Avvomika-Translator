package ru.avvomika.ts4.core.ai

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class HttpException(val code: Int, message: String) : IOException(message)

/** Tiny blocking HTTP client (java.net) — identical behaviour on Android and desktop; call from a background dispatcher. */
object Http {
    var connectTimeoutMs = 20_000
    var readTimeoutMs = 180_000

    fun post(url: String, body: String, headers: Map<String, String>, contentType: String = "application/json"): String =
        request("POST", url, body.toByteArray(Charsets.UTF_8), headers + ("Content-Type" to "$contentType; charset=utf-8"))

    fun get(url: String, headers: Map<String, String> = emptyMap()): String = request("GET", url, null, headers)

    fun form(params: Map<String, String>): String = params.entries.joinToString("&") { (k, v) -> enc(k) + "=" + enc(v) }
    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun request(method: String, url: String, body: ByteArray?, headers: Map<String, String>): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = connectTimeoutMs
            c.readTimeout = readTimeoutMs
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("User-Agent", "AVVOMIKA-TS4-Translator/1.0")
            for ((k, v) in headers) c.setRequestProperty(k, v)
            if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body) } }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            if (code !in 200..299) throw HttpException(code, "HTTP $code: ${text.take(500)}")
            return text
        } finally {
            c.disconnect()
        }
    }
}
