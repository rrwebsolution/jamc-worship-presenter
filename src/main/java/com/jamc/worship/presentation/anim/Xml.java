package com.jamc.worship.presentation.anim;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Small helpers for the XML inside a .pptx. Elements are matched by their local name. */
final class Xml {

    private Xml() {
    }

    static Document parse(byte[] xml) throws IOException {
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(true);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            return f.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
        } catch (Exception e) {
            throw new IOException("Unreadable part in the presentation: " + e.getMessage(), e);
        }
    }

    static byte[] write(Node node) throws IOException {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (node instanceof Document d) {
                d.setXmlStandalone(true);
            }
            TransformerFactory.newInstance().newTransformer().transform(new DOMSource(node), new StreamResult(out));
            return out.toByteArray();
        } catch (Exception e) {
            throw new IOException(e.getMessage(), e);
        }
    }

    static String name(Node n) {
        return n.getLocalName() == null ? n.getNodeName() : n.getLocalName();
    }

    static List<Element> children(Element e) {
        List<Element> out = new ArrayList<>();
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element c) {
                out.add(c);
            }
        }
        return out;
    }

    static Element child(Element e, String name) {
        for (Element c : children(e)) {
            if (name.equals(name(c))) {
                return c;
            }
        }
        return null;
    }

    static List<Element> descendants(Element e, String name) {
        List<Element> out = new ArrayList<>();
        for (Element c : children(e)) {
            if (name.equals(name(c))) {
                out.add(c);
            }
            out.addAll(descendants(c, name));
        }
        return out;
    }

    /** Null when the attribute is not there. */
    static String attribute(Element e, String name) {
        return e.hasAttribute(name) ? e.getAttribute(name) : null;
    }

    static void remove(Node n) {
        if (n != null && n.getParentNode() != null) {
            n.getParentNode().removeChild(n);
        }
    }
}
