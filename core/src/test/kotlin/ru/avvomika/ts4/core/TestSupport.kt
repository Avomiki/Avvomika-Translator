package ru.avvomika.ts4.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.concurrent.TimeUnit

object TestData {
    val dir = File(System.getProperty("testdata.dir") ?: "testdata")
    val root: File get() = dir.parentFile
    fun file(rel: String) = File(dir, rel)
    fun tmp(name: String): File = File(root, "build/test-tmp").apply { mkdirs() }.resolve(name)
}

/** Runs the independent readers (S4TK in Node.js, original Translator parser in Python). null if the tool is missing. */
object ExternalVerifiers {
    /** table instance (hex16) -> list of (keyHex8, value) */
    data class Tables(val tables: Map<String, List<Pair<String, String>>>, val groups: Map<String, String>)

    private fun run(vararg cmd: String): String? = try {
        val p = ProcessBuilder(*cmd).redirectErrorStream(false).start()
        val out = p.inputStream.readBytes().toString(Charsets.UTF_8)
        val err = p.errorStream.readBytes().toString(Charsets.UTF_8)
        if (!p.waitFor(120, TimeUnit.SECONDS) || p.exitValue() != 0) { System.err.println("verifier failed: $err"); null } else out
    } catch (e: Exception) { null }

    private fun parse(json: String): Tables {
        val o = Json.parseToJsonElement(json).jsonObject
        val t = LinkedHashMap<String, List<Pair<String, String>>>(); val g = HashMap<String, String>()
        for (el in o["tables"]!!.jsonArray) {
            val tt = el.jsonObject
            val strings = tt["strings"] ?: continue
            val inst = tt["instance"]!!.jsonPrimitive.content.lowercase()
            t[inst] = strings.jsonArray.map { s -> s.jsonObject["key"]!!.jsonPrimitive.content.lowercase() to s.jsonObject["value"]!!.jsonPrimitive.content }
            g[inst] = tt["group"]!!.jsonPrimitive.content.lowercase()
        }
        return Tables(t, g)
    }

    fun s4tk(pkg: File): Tables? = run("node", File(TestData.root, "tools/verify/verify.js").path, pkg.absolutePath)?.let(::parse)
    fun voky(pkg: File): Tables? = run("python3", "-I", File(TestData.root, "tools/verify/voky/read_with_voky.py").path, pkg.absolutePath)?.let(::parse)
}
