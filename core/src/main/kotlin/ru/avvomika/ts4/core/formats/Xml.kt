package ru.avvomika.ts4.core.formats

import org.w3c.dom.Document
import org.w3c.dom.Element
import ru.avvomika.ts4.core.io.FormatException
import java.io.ByteArrayInputStream
import java.io.StringWriter
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

internal object Xml {
    /** Safe parser: no DTDs, no external entities (protects against XXE in downloaded files). */
    fun parse(bytes: ByteArray): Document {
        val f = DocumentBuilderFactory.newInstance()
        try {
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        } catch (_: Exception) {}
        try {
            f.setFeature("http://xml.org/sax/features/external-general-entities", false)
            f.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        } catch (_: Exception) {}
        f.isExpandEntityReferences = false
        f.isNamespaceAware = false
        return try {
            f.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
        } catch (e: Exception) {
            throw FormatException("Некорректный XML: ${e.message}", e)
        }
    }

    fun newDocument(): Document = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument()

    fun serialize(doc: Document): ByteArray {
        val t = TransformerFactory.newInstance().newTransformer()
        t.setOutputProperty(OutputKeys.ENCODING, "utf-8")
        t.setOutputProperty(OutputKeys.INDENT, "yes")
        t.setOutputProperty("{http://xml.apache.org/xslt}indent-amount", "2")
        doc.xmlStandalone = true
        val w = StringWriter()
        t.transform(DOMSource(doc), StreamResult(w))
        return w.toString().toByteArray(Charsets.UTF_8)
    }

    fun children(e: Element, name: String): List<Element> {
        val out = mutableListOf<Element>()
        val nl = e.childNodes
        for (i in 0 until nl.length) { val n = nl.item(i); if (n is Element && n.tagName == name) out += n }
        return out
    }

    fun child(e: Element, name: String): Element? = children(e, name).firstOrNull()
}
