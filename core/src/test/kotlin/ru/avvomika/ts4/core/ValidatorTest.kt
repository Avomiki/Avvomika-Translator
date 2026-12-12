package ru.avvomika.ts4.core

import ru.avvomika.ts4.core.model.Entry
import ru.avvomika.ts4.core.model.EntryStatus
import ru.avvomika.ts4.core.tm.Glossary
import ru.avvomika.ts4.core.tm.GlossaryTerm
import ru.avvomika.ts4.core.validate.Severity
import ru.avvomika.ts4.core.validate.TokenKind
import ru.avvomika.ts4.core.validate.Tokens
import ru.avvomika.ts4.core.validate.Validator
import kotlin.test.*

class ValidatorTest {
    private fun e(src: String, tr: String) = Entry(1, 1, 1, src, tr, EntryStatus.TRANSLATED)
    private fun codes(src: String, tr: String, g: Glossary? = null) = Validator.check(e(src, tr), 0x12, g).map { it.code }
    private fun errors(src: String, tr: String) = Validator.check(e(src, tr)).filter { it.severity == Severity.ERROR }.map { it.code }

    @Test fun tokens() {
        val t = Tokens.scan("{0.SimFirstName} sees {M1.him}{F1.her}.\\n<b>Hi</b> {0.Number}")
        assertEquals(listOf(TokenKind.VARIABLE, TokenKind.GENDER, TokenKind.GENDER, TokenKind.LINEBREAK, TokenKind.TAG, TokenKind.TAG, TokenKind.VARIABLE), t.map { it.kind })
        assertEquals(listOf("M1", "F1"), t.filter { it.kind == TokenKind.GENDER }.map { it.signature })
    }

    @Test fun `correct translation has no errors`() {
        assertEquals(emptyList(), errors("{0.SimFirstName} likes {M0.him}{F0.her}self.\\n<b>Nice</b>", "{0.SimFirstName} нравится {M0.сам себе}{F0.сама себе}.\\n<b>Отлично</b>"))
    }

    @Test fun `variables`() {
        assertTrue("VAR_MISSING" in errors("Hello {0.SimFirstName}", "Привет"))
        assertTrue("VAR_CHANGED" in errors("Hello {0.SimFirstName}", "Привет {0.SimFirstname} {0.SimFirstName}"))
        assertTrue("VAR_CHANGED" in errors("{0.String}", "{1.String}"))
    }

    @Test fun `gender constructions`() {
        assertTrue("GENDER" in errors("{M0.He}{F0.She} is here", "{M0.Он} здесь"))
        assertTrue("GENDER_SYNTAX" in errors("{M0.He}{F0.She} is here", "{М0.Он}{F0.Она} здесь"), "Cyrillic М")
        assertTrue("GENDER_INDEX" in errors("{M0.He}{F0.She}", "{M1.Он}{F1.Она}"))
    }

    @Test fun `tags and braces`() {
        assertTrue("TAGS" in errors("<b>Warning</b>", "Внимание"))
        assertTrue("TAGS_ORDER" in errors("<b><i>X</i></b>", "<b><i>X</b></i>"))
        assertTrue("BRACES" in errors("{0.Number} items", "{0.Number} предметов}"))
        assertTrue("TAG_BROKEN" in errors("A < B", "A <b B") || "TAGS" in errors("A < B", "A <b B"))
    }

    @Test fun warnings() {
        assertTrue("LINEBREAKS" in codes("A\\nB", "А Б"))
        assertTrue("LATIN" in codes("Open the fridge", "Открыть fridge"))
        assertTrue("SAME_AS_SOURCE" in codes("Open the fridge", "Open the fridge"))
        assertTrue("PUNCT_END" in codes("Done.", "Готово"))
        assertTrue("WHITESPACE" in codes("Done ", "Готово"))
        val g = Glossary(listOf(GlossaryTerm("Moodlet", "мудлет"), GlossaryTerm("WooHoo", doNotTranslate = true)))
        assertTrue("GLOSSARY" in codes("Gain a Moodlet", "Получить эмоцию", g))
        assertFalse("GLOSSARY" in codes("Gain a Moodlet", "Получить мудлета", g), "inflected forms are accepted")
        assertFalse("LATIN" in codes("Try WooHoo now", "Попробуйте WooHoo сейчас", g))
    }

    @Test fun `accepted warnings are hidden, errors never`() {
        val x = e("Open the fridge", "Открыть fridge"); x.acceptedWarnings += "LATIN"
        assertTrue(Validator.check(x).none { it.code == "LATIN" })
        val y = e("Hi {0.SimFirstName}", "Привет"); y.acceptedWarnings += "VAR_MISSING"
        assertTrue(Validator.check(y).any { it.code == "VAR_MISSING" })
    }

    @Test fun `placeholder protection for machine translation`() {
        val src = "{0.SimFirstName} gets <b>{1.Money}</b>\\nNext line"
        val p = Tokens.protect(src)
        assertEquals("(0) gets (1)(2)(3)\nNext line", p.text)
        val back = Tokens.restore("(0) получает (1) (2) (3)\nСледующая строка", p)
        assertEquals("{0.SimFirstName} получает <b>{1.Money}</b>\\nСледующая строка", back)
        val x = Tokens.protect(src, Tokens.PlaceholderStyle.XML)
        assertEquals(src.replace("Next line", "Дальше"), Tokens.restore(x.text.replace("Next line", "Дальше").replace("gets", "gets"), x, Tokens.PlaceholderStyle.XML))
    }
}
