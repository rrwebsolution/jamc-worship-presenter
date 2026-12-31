package com.jamc.worship.presentation.anim;

import org.w3c.dom.Document;
import org.w3c.dom.Element;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * The parts of a .pptx, read once, and a way to write a new .pptx made of changed copies of its slides. The original
 * file is only read.
 */
final class Deck {

    private static final String REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String SLIDE_TYPE = "application/vnd.openxmlformats-officedocument.presentationml.slide+xml";
    /** Parts that slides may share; anything else a copied slide uses (charts, SmartArt) is copied with it. */
    private static final Set<String> SHARED = Set.of("slideLayout", "image", "media", "video", "audio", "theme",
            "slideMaster", "font", "tags");

    private final Map<String, byte[]> parts = new LinkedHashMap<>();
    private final String presentation;
    private final List<String> slides = new ArrayList<>();
    final double width;
    final double height;

    Deck(Path pptx) throws IOException {
        try (ZipFile zip = new ZipFile(pptx.toFile())) {
            for (var e = zip.entries(); e.hasMoreElements(); ) {
                ZipEntry z = e.nextElement();
                if (!z.isDirectory()) {
                    parts.put(z.getName().replace('\\', '/'), zip.getInputStream(z).readAllBytes());
                }
            }
        }
        String main = null;
        for (Rel r : rels("")) {
            if (r.type.equals("officeDocument")) {
                main = r.target;
            }
        }
        if (main == null || !parts.containsKey(main)) {
            throw new IOException("Not a PowerPoint file.");
        }
        presentation = main;
        Element root = Xml.parse(parts.get(main)).getDocumentElement();
        Element size = Xml.child(root, "sldSz");
        width = size == null ? 12192000 : SlideTiming.number(size.getAttribute("cx"), 12192000);
        height = size == null ? 6858000 : SlideTiming.number(size.getAttribute("cy"), 6858000);
        Map<String, String> byId = new HashMap<>();
        for (Rel r : rels(main)) {
            byId.put(r.id, r.target);
        }
        Element list = Xml.child(root, "sldIdLst");
        for (Element s : list == null ? List.<Element>of() : Xml.children(list)) {
            slides.add(byId.get(s.getAttributeNS(REL, "id")));
        }
    }

    int slideCount() {
        return slides.size();
    }

    Document slide(int index) throws IOException {
        byte[] xml = slides.get(index) == null ? null : parts.get(slides.get(index));
        if (xml == null) {
            throw new IOException("Slide " + (index + 1) + " is missing in the file.");
        }
        return Xml.parse(xml);
    }

    /** A changed copy of slide {@code from}. */
    record Copy(int from, Document xml) {
    }

    /** Writes a presentation with only these slides, in this order. */
    void write(List<Copy> copies, Path file) throws IOException {
        Map<String, byte[]> out = new LinkedHashMap<>(parts);
        Map<String, String> types = new LinkedHashMap<>(); // new part -> content type
        Document contentTypes = Xml.parse(parts.get("[Content_Types].xml"));
        Map<String, String> known = new HashMap<>();
        for (Element e : Xml.children(contentTypes.getDocumentElement())) {
            if (Xml.name(e).equals("Override")) {
                known.put(e.getAttribute("PartName").substring(1), e.getAttribute("ContentType"));
            }
        }
        Document main = Xml.parse(parts.get(presentation));
        Element root = main.getDocumentElement();
        Element ids = Xml.child(root, "sldIdLst");
        String ns = ids.getNamespaceURI();
        String prefix = ids.getPrefix() == null ? "" : ids.getPrefix() + ":";
        Xml.children(ids).forEach(Xml::remove);
        Xml.remove(Xml.child(root, "extLst")); // sections name the old slides
        Xml.remove(Xml.child(root, "custShowLst"));
        List<Rel> mainRels = new ArrayList<>();
        for (Rel r : rels(presentation)) {
            if (!r.type.equals("slide")) {
                mainRels.add(r);
            }
        }
        for (int i = 0; i < copies.size(); i++) {
            Copy c = copies.get(i);
            String original = slides.get(c.from);
            String part = folder(original) + "livecat-" + (i + 1) + ".xml";
            byte[] xml = Xml.write(c.xml);
            String text = new String(xml, StandardCharsets.UTF_8);
            List<Rel> used = new ArrayList<>();
            for (Rel r : rels(original)) {
                if (r.type.equals("slideLayout") || (text.contains("\"" + r.id + "\"") && !r.type.equals("slide"))) {
                    used.add(r.external || SHARED.contains(r.type) ? r
                            : new Rel(r.id, r.fullType, r.type, copyPart(r.target, i + 1, out, known, types), false));
                }
            }
            out.put(part, xml);
            out.put(relsName(part), relsXml(part, used));
            types.put(part, SLIDE_TYPE);
            String id = "rIdLiveCat" + (i + 1);
            mainRels.add(new Rel(id, REL + "/slide", "slide", part, false));
            Element s = main.createElementNS(ns, prefix + "sldId");
            s.setAttribute("id", String.valueOf(1000 + i));
            s.setAttributeNS(REL, "r:id", id);
            ids.appendChild(s);
        }
        out.put(presentation, Xml.write(main));
        out.put(relsName(presentation), relsXml(presentation, mainRels));

        // only what is still used: the old slides, their notes and comments stay out
        Set<String> keep = new HashSet<>();
        Deque<String> open = new ArrayDeque<>();
        open.add("");
        while (!open.isEmpty()) {
            String p = open.pop();
            if (!keep.add(p)) {
                continue;
            }
            keep.add(relsName(p));
            for (Rel r : rels(p, out)) {
                if (!r.external && out.containsKey(r.target)) {
                    open.add(r.target);
                }
            }
        }
        for (Element e : Xml.children(contentTypes.getDocumentElement())) {
            if (Xml.name(e).equals("Override") && !keep.contains(e.getAttribute("PartName").substring(1))) {
                Xml.remove(e);
            }
        }
        types.forEach((part, type) -> {
            Element e = contentTypes.createElementNS(contentTypes.getDocumentElement().getNamespaceURI(), "Override");
            e.setAttribute("PartName", "/" + part);
            e.setAttribute("ContentType", type);
            contentTypes.getDocumentElement().appendChild(e);
        });
        try (OutputStream o = Files.newOutputStream(file); ZipOutputStream zip = new ZipOutputStream(o)) {
            zip.setLevel(1); // read once and deleted
            put(zip, "[Content_Types].xml", Xml.write(contentTypes));
            for (var e : out.entrySet()) {
                if (keep.contains(e.getKey())) {
                    put(zip, e.getKey(), e.getValue());
                }
            }
        }
    }

    private static void put(ZipOutputStream zip, String name, byte[] data) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(data);
        zip.closeEntry();
    }

    /** A copy of a part and of the parts it uses, for slide copy {@code n}. */
    private String copyPart(String part, int n, Map<String, byte[]> out, Map<String, String> known,
                            Map<String, String> types) throws IOException {
        String copy = folder(part) + "lc" + n + "-" + part.substring(folder(part).length());
        if (!parts.containsKey(part) || out.containsKey(copy)) {
            return parts.containsKey(part) ? copy : part;
        }
        out.put(copy, parts.get(part));
        if (known.containsKey(part)) {
            types.put(copy, known.get(part));
        }
        List<Rel> rels = new ArrayList<>();
        for (Rel r : rels(part)) {
            rels.add(r.external || SHARED.contains(r.type) || r.type.equals("slide") ? r
                    : new Rel(r.id, r.fullType, r.type, copyPart(r.target, n, out, known, types), false));
        }
        if (!rels.isEmpty()) {
            out.put(relsName(copy), relsXml(copy, rels));
        }
        return copy;
    }

    // ------------------------------------------------------------------ relationships

    private record Rel(String id, String fullType, String type, String target, boolean external) {
    }

    private List<Rel> rels(String part) throws IOException {
        return rels(part, parts);
    }

    private static List<Rel> rels(String part, Map<String, byte[]> from) throws IOException {
        byte[] xml = from.get(relsName(part));
        List<Rel> out = new ArrayList<>();
        if (xml == null) {
            return out;
        }
        for (Element e : Xml.children(Xml.parse(xml).getDocumentElement())) {
            String type = e.getAttribute("Type");
            boolean external = "External".equals(e.getAttribute("TargetMode"));
            String target = e.getAttribute("Target");
            if (!external) {
                target = resolve(part, target);
            }
            out.add(new Rel(e.getAttribute("Id"), type, type.substring(type.lastIndexOf('/') + 1), target, external));
        }
        return out;
    }

    private static String resolve(String part, String target) {
        try {
            String path = URI.create("/" + part).resolve(target.replace(" ", "%20")).getPath();
            return path.startsWith("/") ? path.substring(1) : path;
        } catch (IllegalArgumentException e) {
            return target;
        }
    }

    private static byte[] relsXml(String part, List<Rel> rels) throws IOException {
        String ns = "http://schemas.openxmlformats.org/package/2006/relationships";
        Document d = Xml.parse(("<Relationships xmlns=\"" + ns + "\"/>").getBytes(StandardCharsets.UTF_8));
        for (Rel r : rels) {
            Element e = d.createElementNS(ns, "Relationship");
            e.setAttribute("Id", r.id);
            e.setAttribute("Type", r.fullType);
            e.setAttribute("Target", r.external ? r.target : "/" + r.target);
            if (r.external) {
                e.setAttribute("TargetMode", "External");
            }
            d.getDocumentElement().appendChild(e);
        }
        return Xml.write(d);
    }

    private static String folder(String part) {
        return part.substring(0, part.lastIndexOf('/') + 1);
    }

    private static String relsName(String part) {
        String folder = folder(part);
        return folder + "_rels/" + part.substring(folder.length()) + ".rels";
    }
}
