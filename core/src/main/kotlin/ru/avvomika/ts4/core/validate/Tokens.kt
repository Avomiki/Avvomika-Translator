package ru.avvomika.ts4.core.validate

/**
 * Game constructs of The Sims 4 strings.
 *  - variables:   {0.SimFirstName} {1.SimLastName} {0.String} {1.Number} {0.Money} {2.ObjectName} {0.SimPronounSubjective} ...
 *  - gender forms: {M0.he}{F0.she} — technical part "{M0." / "}" must stay, inner word is translatable.
 *  - markup:      <b>..</b> <i>..</i> <br> <font color="..">..</font> <span class="..">..</span>
 *  - line breaks: literal \n (backslash + n) stored in STBL.
 */
enum class TokenKind { VARIABLE, GENDER, TAG, LINEBREAK }

data class Token(val kind: TokenKind, val text: String, val start: Int, val end: Int) {
    /** For GENDER: "M0"/"F0"; for VARIABLE: the whole token; for TAG: normalized tag name with '/' for closing. */
    val signature: String get() = when (kind) {
        TokenKind.GENDER -> GENDER.matchEntire(text)!!.let { it.groupValues[1].uppercase() + it.groupValues[2] }
        TokenKind.TAG -> TAG_NAME.find(text)?.let { (if (text.startsWith("</")) "/" else "") + it.groupValues[1].lowercase() } ?: text
        else -> text
    }

    companion object {
        val GENDER = Regex("^\\{([MFmf])(\\d+)\\.([^{}]*)\\}$")
        val TAG_NAME = Regex("^</?\\s*([A-Za-z][A-Za-z0-9]*)")
    }
}

object Tokens {
    // Order matters: braces first (gender is a special case of a brace token), then tags, then \n.
    private val ANY = Regex("\\{[^{}\\n]*\\}|<\\s*/?\\s*[A-Za-z][^<>]*>|\\\\n")

    fun scan(s: String): List<Token> = ANY.findAll(s).map { m ->
        val t = m.value
        val kind = when {
            t == "\\n" -> TokenKind.LINEBREAK
            t.startsWith("<") -> TokenKind.TAG
            Token.GENDER.matches(t) -> TokenKind.GENDER
            else -> TokenKind.VARIABLE
        }
        Token(kind, t, m.range.first, m.range.last + 1)
    }.toList()

    fun hasVariables(s: String) = scan(s).any { it.kind == TokenKind.VARIABLE || it.kind == TokenKind.GENDER }
    fun hasTags(s: String) = scan(s).any { it.kind == TokenKind.TAG }

    /** Text with all technical constructs removed (used for language checks and fuzzy matching). */
    fun plainText(s: String): String = ANY.replace(s) { m -> if (Token.GENDER.matches(m.value)) Token.GENDER.matchEntire(m.value)!!.groupValues[3] else " " }

    /**
     * Protection for classic MT engines: variables and tags become numbered placeholders that engines keep intact.
     * Gender forms are protected entirely (MT cannot inflect them; the result is marked for review).
     */
    data class Protected(val text: String, val tokens: List<String>)

    fun protect(s: String, style: PlaceholderStyle = PlaceholderStyle.PARENS): Protected {
        val list = mutableListOf<String>()
        val out = StringBuilder()
        var last = 0
        for (t in scan(s)) {
            out.append(s, last, t.start)
            if (t.kind == TokenKind.LINEBREAK) out.append('\n') else {
                out.append(style.make(list.size)); list += t.text
            }
            last = t.end
        }
        out.append(s.substring(last))
        return Protected(out.toString(), list)
    }

    fun restore(translated: String, p: Protected, style: PlaceholderStyle = PlaceholderStyle.PARENS): String {
        var r = translated.replace("\r\n", "\n")
        for (i in p.tokens.indices.reversed()) {
            r = style.pattern(i).replace(r) { p.tokens[i] }
        }
        r = r.replace("\n", "\\n")
        // engines tend to add spaces inside tags: "<b> text </b>" -> "<b>text</b>"
        r = r.replace(Regex("(<[^/][^>]*>)\\s+"), "$1").replace(Regex("\\s+(</[^>]+>)"), "$1")
        return r
    }

    enum class PlaceholderStyle {
        PARENS { override fun make(i: Int) = "($i)"; override fun pattern(i: Int) = Regex("\\(\\s*$i\\s*\\)") },
        XML { override fun make(i: Int) = "<x id=\"$i\"/>"; override fun pattern(i: Int) = Regex("<x\\s+id=\"$i\"\\s*/>") };
        abstract fun make(i: Int): String
        abstract fun pattern(i: Int): Regex
    }
}
