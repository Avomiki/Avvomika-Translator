package ru.avvomika.ts4.core.tm

import kotlinx.serialization.Serializable
import ru.avvomika.ts4.core.dbpf.DbpfPackage
import ru.avvomika.ts4.core.io.DataSource
import ru.avvomika.ts4.core.stbl.Languages
import ru.avvomika.ts4.core.stbl.StringTable
import ru.avvomika.ts4.core.validate.Issue
import ru.avvomika.ts4.core.validate.Severity
import ru.avvomika.ts4.core.validate.Tokens

@Serializable
enum class TmKind { PERSONAL, MOD, COMMON, OFFICIAL, IMPORTED }

@Serializable
data class TmEntry(
    val source: String,
    val target: String,
    val kind: TmKind = TmKind.PERSONAL,
    val mod: String = "",
    val author: String = "",
    /** Free context label (e.g. "interaction", "trait") — several contextual variants can coexist. */
    val context: String = "",
    val key: Int? = null,
    val targetLanguage: Int = 0x12,
    val updatedAt: Long = 0,
    var uses: Int = 0,
)

data class TmMatch(val entry: TmEntry, val score: Int)

/**
 * Local translation memory with exact and fuzzy search.
 * Fuzzy score = 100 * (1 - Levenshtein / maxLength) on text without game tokens; candidates come from a word index.
 */
class TranslationMemory(entries: List<TmEntry> = emptyList()) {
    private val list = ArrayList<TmEntry>()
    private val exact = HashMap<String, MutableList<Int>>()
    private val words = HashMap<String, MutableList<Int>>()

    init { entries.forEach { add(it) } }

    val size: Int get() = list.size
    fun all(): List<TmEntry> = list

    private fun norm(s: String) = s.trim().replace(Regex("\\s+"), " ")
    private fun wordsOf(s: String) = Regex("[\\p{L}]{3,}").findAll(Tokens.plainText(s).lowercase()).map { it.value }.toSet()

    /** Adds or updates (same source + target language + kind + mod + context replaces the old target). */
    fun add(e: TmEntry) {
        val k = norm(e.source)
        if (k.isEmpty() || e.target.isEmpty()) return
        val ids = exact[k]
        if (ids != null) {
            for (i in ids) {
                val o = list[i]
                if (o.targetLanguage == e.targetLanguage && o.kind == e.kind && o.mod == e.mod && o.context == e.context) {
                    list[i] = e; return
                }
            }
        }
        val idx = list.size
        list += e
        exact.getOrPut(k) { mutableListOf() } += idx
        for (w in wordsOf(e.source)) words.getOrPut(w) { mutableListOf() } += idx
    }

    fun remove(e: TmEntry) {
        val i = list.indexOf(e); if (i < 0) return
        val copy = list.filterIndexed { j, _ -> j != i }
        list.clear(); exact.clear(); words.clear()
        copy.forEach { add(it) }
    }

    fun exactMatches(source: String, targetLanguage: Int): List<TmEntry> =
        exact[norm(source)]?.map { list[it] }?.filter { it.targetLanguage == targetLanguage }
            ?.sortedWith(compareBy({ kindRank(it.kind) }, { -it.updatedAt })) ?: emptyList()

    private fun kindRank(k: TmKind) = when (k) { TmKind.MOD -> 0; TmKind.PERSONAL -> 1; TmKind.OFFICIAL -> 2; TmKind.COMMON -> 3; TmKind.IMPORTED -> 4 }

    fun search(source: String, targetLanguage: Int, minScore: Int = 60, limit: Int = 8): List<TmMatch> {
        val result = LinkedHashMap<TmEntry, Int>()
        for (e in exactMatches(source, targetLanguage)) result[e] = 100
        val qw = wordsOf(source)
        val plainQ = Tokens.plainText(source).lowercase().trim()
        if (qw.isNotEmpty()) {
            // rarest words first; frequent words are still used but the total work is capped
            val counter = HashMap<Int, Int>()
            var visited = 0
            for (ids in qw.mapNotNull { words[it] }.sortedBy { it.size }) {
                for (i in ids) { counter[i] = (counter[i] ?: 0) + 1; if (++visited > 150_000) break }
                if (visited > 150_000) break
            }
            val qLen = plainQ.length
            val cands = counter.entries.asSequence()
                .filter { val l = list[it.key].source.length; l >= qLen / 2 && l <= qLen * 2 + 10 }
                .sortedByDescending { it.value }.take(400).toList()
            for ((i, _) in cands) {
                val e = list[i]
                if (e.targetLanguage != targetLanguage || e in result) continue
                val s = similarity(plainQ, Tokens.plainText(e.source).lowercase().trim())
                if (s >= minScore) result[e] = s
            }
        }
        return result.map { TmMatch(it.key, it.value) }.sortedWith(compareBy({ -it.score }, { kindRank(it.entry.kind) })).take(limit)
    }

    /** Concordance search inside source and target texts. */
    fun concordance(query: String, limit: Int = 200): List<TmEntry> {
        val q = query.lowercase()
        return list.asSequence().filter { it.source.lowercase().contains(q) || it.target.lowercase().contains(q) }.take(limit).toList()
    }

    companion object {
        fun similarity(a: String, b: String): Int {
            if (a == b) return 100
            val max = maxOf(a.length, b.length)
            if (max == 0) return 100
            if (minOf(a.length, b.length) * 100 / max < 40) return 0
            return ((1.0 - levenshtein(a, b).toDouble() / max) * 100).toInt()
        }

        fun levenshtein(a: String, b: String): Int {
            if (a.length < b.length) return levenshtein(b, a)
            var prev = IntArray(b.length + 1) { it }
            var cur = IntArray(b.length + 1)
            for (i in 1..a.length) {
                cur[0] = i
                for (j in 1..b.length) {
                    val c = if (a[i - 1] == b[j - 1]) 0 else 1
                    cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + c)
                }
                val t = prev; prev = cur; cur = t
            }
            return prev[b.length]
        }

        /**
         * Builds an "official terminology" memory from the user's own game files: a package with source-language
         * string tables and a package with target-language tables (e.g. Strings_ENG_US.package + Strings_RUS_RU.package
         * or any package that contains both). Strings are paired by instance (without language byte) + key.
         */
        fun fromPackagePair(src: DataSource, tgt: DataSource?, sourceLang: Int, targetLang: Int, label: String, maxLength: Int = 400): List<TmEntry> {
            fun tables(ds: DataSource, lang: Int): Map<Pair<Long, Int>, String> {
                val pkg = DbpfPackage.open(ds)
                val m = HashMap<Pair<Long, Int>, String>()
                for (e in pkg.stblEntries()) {
                    if (Languages.codeOf(e.key.instance) != lang) continue
                    val st = try { StringTable.decode(pkg.readContent(e)) } catch (_: Exception) { continue }
                    val base = Languages.baseOf(e.key.instance)
                    for (s in st.entries) m[base to s.key] = s.value
                }
                return m
            }
            val a = tables(src, sourceLang)
            val b = tables(tgt ?: src, targetLang)
            val now = System.currentTimeMillis()
            return a.mapNotNull { (k, s) ->
                val t = b[k] ?: return@mapNotNull null
                if (s.isBlank() || t.isBlank() || s == t || s.length > maxLength) null
                else TmEntry(s, t, TmKind.OFFICIAL, label, "EA", "", k.second, targetLang, now)
            }
        }
    }
}

@Serializable
data class GlossaryTerm(
    val source: String,
    val target: String = "",
    val note: String = "",
    /** Term must stay as is (names, brand words like "WooHoo"). */
    val doNotTranslate: Boolean = false,
    val caseSensitive: Boolean = false,
)

/** User terminology. Used by the validator (consistency) and passed to AI prompts. */
class Glossary(val terms: List<GlossaryTerm>) {
    private val dnt = terms.filter { it.doNotTranslate }.map { it.source.lowercase() }.toSet()

    fun isDoNotTranslate(word: String) = word.lowercase() in dnt

    fun relevant(source: String): List<GlossaryTerm> {
        val plain = Tokens.plainText(source)
        return terms.filter { t ->
            Regex("(?<![\\p{L}])" + Regex.escape(t.source) + "(?![\\p{L}])", if (t.caseSensitive) emptySet() else setOf(RegexOption.IGNORE_CASE)).containsMatchIn(plain)
        }
    }

    fun check(source: String, translation: String): List<Issue> {
        val out = mutableListOf<Issue>()
        val tl = translation.lowercase()
        for (t in relevant(source)) {
            if (t.doNotTranslate) {
                if (!translation.contains(t.source, ignoreCase = !t.caseSensitive))
                    out += Issue("GLOSSARY_DNT", Severity.WARNING, "Термин «${t.source}» по словарю не переводится")
            } else if (t.target.isNotBlank()) {
                // compare stems so that Russian inflection is tolerated: first 70% of each word, min 3 letters
                val ok = t.target.lowercase().split(Regex("\\s+")).all { w -> val stem = w.take(maxOf(3, (w.length * 0.7).toInt())); tl.contains(stem) }
                if (!ok) out += Issue("GLOSSARY", Severity.WARNING, "Термин «${t.source}» по словарю: «${t.target}»")
            }
        }
        return out
    }
}
