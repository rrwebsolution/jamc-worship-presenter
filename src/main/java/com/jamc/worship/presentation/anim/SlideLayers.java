package com.jamc.worship.presentation.anim;

import com.jamc.worship.presentation.PresentationRenderer;
import com.jamc.worship.presentation.anim.SlideTiming.Bounds;
import com.jamc.worship.presentation.anim.SlideTiming.Target;
import com.jamc.worship.util.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import javax.imageio.ImageIO;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/**
 * Prepares a presentation's animations at import. Each animated object (and each animated paragraph) of a slide becomes
 * a transparent picture of its own, so {@link SlideAnimation} can move it while the slide is live, without PowerPoint.
 *
 * <p>The pictures are made by the same program that made the slides, so they look exactly the same: a temporary
 * presentation is written in which every slide holds one object, once on black and once on white. Where the two
 * pictures differ the object is transparent.
 */
public final class SlideLayers {

    private static final Logger log = LoggerFactory.getLogger(SlideLayers.class);
    /** More objects than this on one slide: it stays a still picture. */
    private static final int MAX_LAYERS = 60;
    private static final Set<String> FILLS = Set.of("noFill", "solidFill", "gradFill", "blipFill", "pattFill", "grpFill");

    /** What the import should know about a slide. {@code animation} is null for a slide without animations. */
    public record SlideMotion(Path animation, String transition, int transitionMs, Set<String> notPlayed) {
    }

    /** One transparent picture: which objects of the slide it shows. */
    private record Layer(Target target, Set<Integer> objects, Set<Integer> hiddenParagraphs, boolean textOnly, Bounds bounds) {
    }

    private record Plan(int slide, Element timing, List<Layer> layers) {
    }

    private SlideLayers() {
    }

    /**
     * Makes the layers of every animated slide in {@code pptx}.
     *
     * @param dir      where the pictures go
     * @param progress called with 0..100
     * @return per slide index what moves; slides without animation and transition are left out
     */
    public static Map<Integer, SlideMotion> create(Path pptx, PresentationRenderer renderer, Path dir, int maxWidth,
                                                   int maxHeight, IntConsumer progress, BooleanSupplier cancelled) throws IOException {
        Deck deck = new Deck(pptx);
        Map<Integer, SlideMotion> out = new TreeMap<>();
        List<Plan> plans = new ArrayList<>();
        for (int i = 0; i < deck.slideCount(); i++) {
            Element root = deck.slide(i).getDocumentElement();
            SlideTransition tr = SlideTransition.of(root);
            Set<String> notPlayed = new HashSet<>();
            Plan plan = null;
            List<Element> timings = Xml.descendants(root, "timing"); // may sit in an AlternateContent: the first one is for PowerPoint
            if (!timings.isEmpty()) {
                SlideTiming timing = SlideTiming.parse(timings.getFirst());
                if (timing != null) {
                    notPlayed.addAll(timing.notPlayed());
                    plan = plan(i, root, timings.getFirst(), timing, deck);
                }
                if (plan != null && plan.layers.size() > MAX_LAYERS) {
                    notPlayed.add("animations (too many objects on this slide)");
                    plan = null;
                }
            }
            if (plan != null) {
                plans.add(plan);
            }
            if (plan != null || tr != null || !notPlayed.isEmpty()) {
                out.put(i, new SlideMotion(plan == null ? null : json(dir, i), tr == null ? null : tr.name(),
                        tr == null ? 0 : tr.ms(), notPlayed));
            }
        }
        if (plans.isEmpty()) {
            return out;
        }
        Files.createDirectories(dir);
        Path temp = Files.createTempFile("livecat-layers", ".pptx");
        try {
            List<Deck.Copy> copies = new ArrayList<>();
            for (Plan p : plans) {
                copies.add(new Deck.Copy(p.slide, only(deck, p.slide, p.layers.getFirst(), null)));
                for (Layer l : p.layers.subList(1, p.layers.size())) {
                    copies.add(new Deck.Copy(p.slide, only(deck, p.slide, l, "000000")));
                    copies.add(new Deck.Copy(p.slide, only(deck, p.slide, l, "FFFFFF")));
                }
            }
            deck.write(copies, temp);
            try (PresentationRenderer.Document doc = renderer.open(temp)) {
                if (doc.slideCount() != copies.size()) {
                    throw new IOException("Unexpected number of layers");
                }
                int n = 0;
                for (Plan p : plans) {
                    BufferedImage base = doc.render(n++, maxWidth, maxHeight, new ArrayList<>());
                    String name = "slide-%03d-".formatted(p.slide + 1);
                    write(base, dir.resolve(name + "0.png"));
                    List<SlideAnimation.LayerData> data = new ArrayList<>();
                    for (Layer l : p.layers.subList(1, p.layers.size())) {
                        if (cancelled.getAsBoolean()) {
                            throw new CancellationException("Import cancelled");
                        }
                        BufferedImage black = doc.render(n++, maxWidth, maxHeight, new ArrayList<>());
                        BufferedImage white = doc.render(n++, maxWidth, maxHeight, new ArrayList<>());
                        progress.accept(n * 100 / copies.size());
                        BufferedImage cut = transparent(black, white);
                        Rectangle r = contents(cut);
                        if (r == null) {
                            continue; // e.g. the empty frame of a text box
                        }
                        String file = name + (data.size() + 1) + ".png";
                        write(cut.getSubimage(r.x, r.y, r.width, r.height), dir.resolve(file));
                        Bounds b = l.bounds != null ? l.bounds : new Bounds((r.x + r.width / 2.0) / cut.getWidth(),
                                (r.y + r.height / 2.0) / cut.getHeight(), r.width / (double) cut.getWidth(),
                                r.height / (double) cut.getHeight());
                        data.add(new SlideAnimation.LayerData(file, r.x, r.y, r.width, r.height, l.target, b));
                    }
                    SlideAnimation.Data d = new SlideAnimation.Data(1, base.getWidth(), base.getHeight(), name + "0.png",
                            new String(Xml.write(p.timing), StandardCharsets.UTF_8), data);
                    Files.writeString(json(dir, p.slide), Json.write(d), StandardCharsets.UTF_8);
                }
            }
        } finally {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException e) {
                log.debug("Could not delete {}", temp); // still held for a moment by the program that drew it
                temp.toFile().deleteOnExit();
            }
        }
        return out;
    }

    private static Path json(Path dir, int slide) {
        return dir.resolve("slide-%03d.json".formatted(slide + 1));
    }

    private static void write(BufferedImage img, Path file) throws IOException {
        if (!ImageIO.write(img, "png", file.toFile())) {
            throw new IOException("Could not save " + file);
        }
    }

    // ------------------------------------------------------------------ what goes on which layer

    /** The slide's objects from back to front, still ones together, animated ones each alone. First: the still back. */
    private static Plan plan(int index, Element root, Element timing, SlideTiming motion, Deck deck) {
        List<Element> objects = objects(root);
        List<Layer> layers = new ArrayList<>();
        Set<Integer> still = new HashSet<>();
        boolean moving = false;
        for (int i = 0; i < objects.size(); i++) {
            Element o = objects.get(i);
            List<Element> names = Xml.descendants(o, "cNvPr");
            String id = names.isEmpty() ? "" : names.getFirst().getAttribute("id");
            List<Target> targets = motion.targets().stream().filter(t -> t.shape().equals(id)).toList();
            if (targets.isEmpty()) {
                still.add(i);
                continue;
            }
            if (!moving || !still.isEmpty()) { // the first layer is always there, also when it is only the background
                layers.add(new Layer(null, still, Set.of(), false, null));
                still = new HashSet<>();
            }
            moving = true;
            Bounds place = place(o, deck);
            List<Target> texts = targets.stream().filter(Target::paragraphs)
                    .sorted(java.util.Comparator.comparingInt(Target::first)).toList();
            Target frame = targets.stream().filter(t -> t.first() == Target.BACKGROUND).findFirst().orElse(null);
            if (texts.isEmpty()) {
                layers.add(new Layer(Target.whole(id), Set.of(i), Set.of(), false, place));
                continue;
            }
            Set<Integer> animated = new HashSet<>();
            texts.forEach(t -> java.util.stream.IntStream.rangeClosed(t.first(), t.last()).forEach(animated::add));
            // the frame (and the lines that do not move); whole-object effects move it with its lines
            layers.add(new Layer(frame != null ? frame : new Target(id, Integer.MIN_VALUE, Integer.MIN_VALUE), Set.of(i), animated, false, place));
            int count = paragraphs(o).size();
            for (Target t : texts) {
                Set<Integer> others = new HashSet<>();
                for (int k = 0; k < count; k++) {
                    if (k < t.first() || k > t.last()) {
                        others.add(k);
                    }
                }
                layers.add(new Layer(t, Set.of(i), others, true, null));
            }
        }
        if (!moving) {
            return null; // the animated objects are not on the slide any more
        }
        if (!still.isEmpty()) {
            layers.add(new Layer(null, still, Set.of(), false, null));
        }
        return new Plan(index, timing, layers);
    }

    private static Element tree(Element root) {
        Element slide = Xml.child(root, "cSld");
        return slide == null ? null : Xml.child(slide, "spTree");
    }

    private static List<Element> objects(Element root) {
        Element tree = tree(root);
        return tree == null ? List.of() : Xml.children(tree).stream()
                .filter(e -> !Set.of("nvGrpSpPr", "grpSpPr", "extLst").contains(Xml.name(e))).toList();
    }

    private static List<Element> paragraphs(Element object) {
        Element body = Xml.child(object, "txBody");
        return body == null ? List.of() : Xml.children(body).stream().filter(e -> Xml.name(e).equals("p")).toList();
    }

    /** Where the file says the object is; null when it comes from the layout or is turned (its picture tells then). */
    private static Bounds place(Element object, Deck deck) {
        Element holder = Xml.child(object, "spPr") != null ? Xml.child(object, "spPr")
                : Xml.child(object, "grpSpPr") != null ? Xml.child(object, "grpSpPr") : object;
        Element x = Xml.child(holder, "xfrm");
        Element off = x == null ? null : Xml.child(x, "off");
        Element ext = x == null ? null : Xml.child(x, "ext");
        if (off == null || ext == null || SlideTiming.number(x.getAttribute("rot"), 0) != 0) {
            return null;
        }
        double w = SlideTiming.number(ext.getAttribute("cx"), 0) / deck.width;
        double h = SlideTiming.number(ext.getAttribute("cy"), 0) / deck.height;
        if (w <= 0 || h <= 0) {
            return null; // a straight line
        }
        return new Bounds(SlideTiming.number(off.getAttribute("x"), 0) / deck.width + w / 2,
                SlideTiming.number(off.getAttribute("y"), 0) / deck.height + h / 2, w, h);
    }

    // ------------------------------------------------------------------ a slide with one layer only

    /** @param background the color behind the layer, or null for the slide's own background and master */
    private static Document only(Deck deck, int slide, Layer layer, String background) throws IOException {
        Document d = deck.slide(slide);
        Element root = d.getDocumentElement();
        root.removeAttribute("show"); // a hidden slide is drawn too
        for (Element e : Xml.children(root)) {
            if (!Xml.name(e).equals("cSld") && !Xml.name(e).equals("clrMapOvr")) {
                Xml.remove(e); // timing, transition
            }
        }
        for (String link : List.of("hlinkClick", "hlinkHover", "hlinkMouseOver")) {
            Xml.descendants(root, link).stream().filter(e -> !Xml.name(e.getParentNode()).equals("rPr")).forEach(Xml::remove);
        }
        List<Element> objects = objects(root);
        for (int i = 0; i < objects.size(); i++) {
            if (!layer.objects.contains(i)) {
                Xml.remove(objects.get(i));
            } else if (!layer.hiddenParagraphs.isEmpty()) {
                List<Element> paragraphs = paragraphs(objects.get(i));
                for (int k = 0; k < paragraphs.size(); k++) {
                    if (layer.hiddenParagraphs.contains(k)) {
                        hide(paragraphs.get(k));
                    }
                }
            }
            if (layer.textOnly && layer.objects.contains(i)) {
                hideFrame(objects.get(i));
            }
        }
        if (background != null) {
            root.setAttribute("showMasterSp", "0");
            Element slideData = Xml.child(root, "cSld");
            Xml.remove(Xml.child(slideData, "bg"));
            Element bg = p(d, root, "bg");
            Element pr = p(d, root, "bgPr");
            pr.appendChild(solid(d, background, false));
            pr.appendChild(a(d, "effectLst"));
            bg.appendChild(pr);
            slideData.insertBefore(bg, slideData.getFirstChild());
        }
        return d;
    }

    private static final String A = "http://schemas.openxmlformats.org/drawingml/2006/main";

    private static Element a(Document d, String name) {
        return d.createElementNS(A, "a:" + name);
    }

    private static Element p(Document d, Element root, String name) {
        String prefix = root.getPrefix() == null ? "" : root.getPrefix() + ":";
        return d.createElementNS(root.getNamespaceURI(), prefix + name);
    }

    private static Element solid(Document d, String color, boolean invisible) {
        Element fill = a(d, "solidFill");
        fill.appendChild(color(d, color, invisible));
        return fill;
    }

    private static Element color(Document d, String color, boolean invisible) {
        Element c = a(d, "srgbClr");
        c.setAttribute("val", color);
        if (invisible) {
            Element alpha = a(d, "alpha");
            alpha.setAttribute("val", "0");
            c.appendChild(alpha);
        }
        return c;
    }

    /** Keeps a paragraph's place but draws nothing of it. */
    private static void hide(Element paragraph) {
        Document d = paragraph.getOwnerDocument();
        Element props = Xml.child(paragraph, "pPr");
        if (props == null) {
            props = a(d, "pPr");
            paragraph.insertBefore(props, paragraph.getFirstChild());
        }
        Xml.remove(Xml.child(props, "buClr"));
        Xml.remove(Xml.child(props, "buClrTx"));
        Element bullet = a(d, "buClr");
        bullet.appendChild(color(d, "000000", true));
        org.w3c.dom.Node before = props.getFirstChild();
        while (before != null && !(before instanceof Element e && !Set.of("lnSpc", "spcBef", "spcAft").contains(Xml.name(e)))) {
            before = before.getNextSibling();
        }
        props.insertBefore(bullet, before);
        for (Element run : Xml.children(paragraph)) {
            String name = Xml.name(run);
            if (!name.equals("r") && !name.equals("fld") && !name.equals("br")) {
                continue;
            }
            Element rp = Xml.child(run, "rPr");
            if (rp == null) {
                rp = a(d, "rPr");
                run.insertBefore(rp, run.getFirstChild());
            }
            for (Element e : Xml.children(rp)) {
                String n = Xml.name(e);
                if (FILLS.contains(n) || Set.of("ln", "effectLst", "effectDag", "highlight", "uLn", "uLnTx", "uFill", "uFillTx",
                        "hlinkClick", "hlinkMouseOver").contains(n)) {
                    Xml.remove(e);
                }
            }
            rp.setAttribute("u", "none");
            rp.setAttribute("strike", "noStrike");
            Element line = a(d, "ln");
            line.appendChild(a(d, "noFill"));
            org.w3c.dom.Node first = rp.getFirstChild();
            rp.insertBefore(line, first);
            rp.insertBefore(solid(d, "000000", true), first);
            rp.insertBefore(a(d, "effectLst"), first);
        }
    }

    /** Only the text stays: no fill, line or shadow of its shape. */
    private static void hideFrame(Element object) {
        Element props = Xml.child(object, "spPr");
        if (props == null) {
            return;
        }
        Document d = object.getOwnerDocument();
        for (Element e : Xml.children(props)) {
            if (FILLS.contains(Xml.name(e)) || Set.of("ln", "effectLst", "effectDag", "scene3d", "sp3d").contains(Xml.name(e))) {
                Xml.remove(e);
            }
        }
        Element after = Xml.child(props, "custGeom") != null ? Xml.child(props, "custGeom")
                : Xml.child(props, "prstGeom") != null ? Xml.child(props, "prstGeom") : Xml.child(props, "xfrm");
        org.w3c.dom.Node before = after == null ? props.getFirstChild() : after.getNextSibling();
        Element line = a(d, "ln");
        line.appendChild(a(d, "noFill"));
        props.insertBefore(a(d, "noFill"), before);
        props.insertBefore(line, before);
        props.insertBefore(a(d, "effectLst"), before);
    }

    // ------------------------------------------------------------------ pictures

    /** The object cut out: the same pixel on black and on white tells how much of the background comes through. */
    static BufferedImage transparent(BufferedImage black, BufferedImage white) {
        int w = Math.min(black.getWidth(), white.getWidth());
        int h = Math.min(black.getHeight(), white.getHeight());
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        int[] b = new int[w];
        int[] v = new int[w];
        for (int y = 0; y < h; y++) {
            black.getRGB(0, y, w, 1, b, 0, w);
            white.getRGB(0, y, w, 1, v, 0, w);
            for (int x = 0; x < w; x++) {
                int r = b[x] >> 16 & 255;
                int g = b[x] >> 8 & 255;
                int u = b[x] & 255;
                int through = ((v[x] >> 16 & 255) - r + (v[x] >> 8 & 255) - g + (v[x] & 255) - u) / 3;
                int alpha = Math.clamp(255 - through, 0, 255);
                if (alpha < 3) { // rounding of the two pictures
                    v[x] = 0;
                } else {
                    v[x] = alpha << 24 | Math.min(255, r * 255 / alpha) << 16 | Math.min(255, g * 255 / alpha) << 8
                            | Math.min(255, u * 255 / alpha);
                }
            }
            out.setRGB(0, y, w, 1, v, 0, w);
        }
        return out;
    }

    /** The smallest area with something in it, or null. */
    static Rectangle contents(BufferedImage img) {
        int w = img.getWidth();
        int left = w;
        int right = -1;
        int top = -1;
        int bottom = -1;
        int[] row = new int[w];
        for (int y = 0; y < img.getHeight(); y++) {
            img.getRGB(0, y, w, 1, row, 0, w);
            for (int x = 0; x < w; x++) {
                if (row[x] >>> 24 > 0) {
                    left = Math.min(left, x);
                    right = Math.max(right, x);
                    top = top < 0 ? y : top;
                    bottom = y;
                }
            }
        }
        return right < 0 ? null : new Rectangle(left, top, right - left + 1, bottom - top + 1);
    }
}
