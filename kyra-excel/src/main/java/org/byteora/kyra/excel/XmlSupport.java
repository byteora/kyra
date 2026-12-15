package org.byteora.kyra.excel;

import java.io.IOException;
import java.io.InputStream;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Objects;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

final class XmlSupport {
    private static final HexFormat HEX = HexFormat.of().withUpperCase();
    private static final String RELATIONSHIPS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String STRICT_RELATIONSHIPS = "http://purl.oclc.org/ooxml/officeDocument/relationships";

    private XmlSupport() {
    }

    static Element parse(InputStream input, boolean namespaceAware) throws IOException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(namespaceAware);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler());
            return builder.parse(input).getDocumentElement();
        } catch (ParserConfigurationException | SAXException ex) {
            throw new IllegalArgumentException("Invalid xlsx XML part", ex);
        }
    }

    // Walk siblings directly: don't allocate a list of all rows or a list for every row.
    static Iterable<Element> children(Element element, String name) {
        return () -> new Iterator<>() {
            private Element next = child(element, name);

            @Override public boolean hasNext() {
                return next != null;
            }

            @Override public Element next() {
                if (next == null) throw new NoSuchElementException();
                Element result = next;
                next = find(result.getNextSibling(), element.getNamespaceURI(), name);
                return result;
            }
        };
    }

    static Element child(Element element, String name) {
        return find(element.getFirstChild(), element.getNamespaceURI(), name);
    }

    private static Element find(Node start, String namespace, String name) {
        for (Node node = start; node != null; node = node.getNextSibling()) {
            if (node instanceof Element child && tagName(child).equals(name)
                    && Objects.equals(namespace, child.getNamespaceURI())) {
                return child;
            }
        }
        return null;
    }

    /** Inline and shared strings contain either a plain t or rich runs. rPh is a pronunciation guide. */
    static String cellText(Element string) {
        Element plain = child(string, "t");
        if (plain != null) return decodeCellText(text(plain));
        var result = new StringBuilder();
        for (Element run : children(string, "r")) {
            Element content = child(run, "t");
            if (content != null) result.append(decodeCellText(text(content)));
        }
        return result.toString();
    }

    static String text(Element element) {
        return element == null ? null : element.getTextContent();
    }

    static String attr(Element element, String name) {
        return element == null ? "" : element.getAttribute(name);
    }

    static String relationshipId(Element sheet) {
        if (sheet.getLocalName() == null) return sheet.getAttribute("r:id");
        if (sheet.hasAttributeNS(RELATIONSHIPS, "id")) return sheet.getAttributeNS(RELATIONSHIPS, "id");
        return sheet.getAttributeNS(STRICT_RELATIONSHIPS, "id");
    }

    static String escape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;")
                .replace("\r", "&#13;");
    }

    // Formula XML is plain text: SpreadsheetML's _xHHHH_ cell escapes would change the formula.
    static void validateFormulaText(String formula) {
        for (int i = 0; i < formula.length(); i++) {
            if (needsExcelEscape(formula, i)) {
                throw new IllegalArgumentException("Invalid XML character in formula at index " + i);
            }
            if (Character.isHighSurrogate(formula.charAt(i))) i++;
        }
    }

    /** SpreadsheetML escapes XML-forbidden UTF-16 units as _xHHHH_ and literal escapes as _x005F_xHHHH_. */
    static void appendCellText(StringBuilder xml, String text) {
        appendText(xml, text, false);
    }

    static void appendStringAttribute(StringBuilder xml, String text) {
        appendText(xml, text, true);
    }

    private static void appendText(StringBuilder xml, String text, boolean attribute) {
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            String replacement = switch (ch) {
                case '&' -> "&amp;";
                case '<' -> "&lt;";
                case '>' -> "&gt;";
                case '"' -> "&quot;";
                case '\'' -> "&apos;";
                case '\r' -> "&#13;"; // Raw CR and CRLF are normalized to LF by XML parsers.
                case '\n' -> attribute ? "&#10;" : null;
                case '\t' -> attribute ? "&#9;" : null;
                // Encoding the next control character can supply the final '_' of _xHHHH_.
                case '_' -> hasEscapePrefix(text, i)
                        && (text.charAt(i + 6) == '_' || needsExcelEscape(text, i + 6)) ? "_x005F_" : null;
                default -> null;
            };
            if (Character.isHighSurrogate(ch) && i + 1 < text.length() && Character.isLowSurrogate(text.charAt(i + 1))) {
                i++;
                continue;
            }
            if (replacement == null && needsExcelEscape(text, i)) {
                replacement = "_x" + HEX.toHexDigits(ch) + "_";
            }
            if (replacement != null) {
                xml.append(text, start, i).append(replacement);
                start = i + 1;
            }
        }
        xml.append(text, start, text.length());
    }

    private static boolean needsExcelEscape(String text, int i) {
        char ch = text.charAt(i);
        if (Character.isHighSurrogate(ch)) {
            return i + 1 == text.length() || !Character.isLowSurrogate(text.charAt(i + 1));
        }
        return ch < ' ' && ch != '\n' && ch != '\t' && ch != '\r'
                || ch >= '\uFFFE' || Character.isLowSurrogate(ch);
    }

    static String decodeCellText(String text) {
        int start = 0;
        StringBuilder decoded = null;
        for (int i = text.indexOf('_'); i >= 0; i = text.indexOf('_', i + 1)) {
            if (!hasEscapePrefix(text, i) || text.charAt(i + 6) != '_') continue;
            if (decoded == null) decoded = new StringBuilder(text.length());
            decoded.append(text, start, i).append((char) HexFormat.fromHexDigits(text, i + 2, i + 6));
            i += 6;
            start = i + 1;
        }
        return decoded == null ? text : decoded.append(text, start, text.length()).toString();
    }

    private static boolean hasEscapePrefix(String text, int i) {
        if (i + 6 >= text.length() || text.charAt(i + 1) != 'x') return false;
        for (int j = i + 2; j < i + 6; j++) {
            if (!HexFormat.isHexDigit(text.charAt(j))) return false;
        }
        return true;
    }

    private static String tagName(Element element) {
        return element.getLocalName() == null ? element.getTagName() : element.getLocalName();
    }
}
