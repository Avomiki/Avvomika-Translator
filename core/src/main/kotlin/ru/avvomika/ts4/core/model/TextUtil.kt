package ru.avvomika.ts4.core.model

object TextUtil {
    /** Any letter outside of game tokens/tags means there is something to translate. */
    fun hasTranslatableText(s: String): Boolean {
        val stripped = s.replace(Regex("\\{[^{}]*\\}"), " ").replace(Regex("<[^<>]*>"), " ").replace("\\n", " ")
        return stripped.any { it.isLetter() }
    }

    /** STBL stores line breaks as the two characters backslash + n. Editor shows real line breaks. */
    fun stblToEditor(s: String): String = s.replace("\\n", "\n")
    fun editorToStbl(s: String): String = s.replace("\r\n", "\n").replace("\r", "\n").replace("\n", "\\n")
}
