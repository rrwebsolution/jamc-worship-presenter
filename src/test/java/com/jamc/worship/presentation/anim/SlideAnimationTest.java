package com.jamc.worship.presentation.anim;

import com.jamc.worship.presentation.PoiPresentationRenderer;
import com.jamc.worship.presentation.PresentationRenderer;
import com.jamc.worship.presentation.anim.SlideTiming.Bounds;
import com.jamc.worship.presentation.anim.SlideTiming.State;
import com.jamc.worship.presentation.anim.SlideTiming.Target;
import com.jamc.worship.service.PresentationService;
import com.jamc.worship.util.Json;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFAutoShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** PowerPoint animations: read from the file, played click by click, ending as the slide was designed. */
class SlideAnimationTest {

    private static final String NS = "xmlns:p=\"http://schemas.openxmlformats.org/presentationml/2006/main\"";
    private static final Target BOX = Target.whole("5");
    private static final Bounds PLACE = new Bounds(0.5, 0.4, 0.2, 0.1);

    private static String timing(String... steps) {
        StringBuilder s = new StringBuilder("<p:timing " + NS + "><p:tnLst><p:par><p:cTn id=\"1\" dur=\"indefinite\" nodeType=\"tmRoot\">"
                + "<p:childTnLst><p:seq><p:cTn id=\"2\" dur=\"indefinite\" nodeType=\"mainSeq\"><p:childTnLst>");
        for (String e : steps) {
            s.append(e);
        }
        return s + "</p:childTnLst></p:cTn></p:seq></p:childTnLst></p:cTn></p:par></p:tnLst></p:timing>";
    }

    /** One click (or, with {@code auto}, what plays with the slide) as PowerPoint nests it. */
    private static String step(boolean auto, String effect) {
        return "<p:par><p:cTn fill=\"hold\"><p:stCondLst><p:cond delay=\"indefinite\"/>"
                + (auto ? "<p:cond evt=\"onBegin\" delay=\"0\"><p:tn val=\"2\"/></p:cond>" : "")
                + "</p:stCondLst><p:childTnLst><p:par><p:cTn fill=\"hold\"><p:stCondLst><p:cond delay=\"0\"/></p:stCondLst><p:childTnLst>"
                + "<p:par><p:cTn presetClass=\"entr\" fill=\"hold\"><p:stCondLst><p:cond delay=\"0\"/></p:stCondLst><p:childTnLst>"
                + effect + "</p:childTnLst></p:cTn></p:par></p:childTnLst></p:cTn></p:par></p:childTnLst></p:cTn></p:par>";
    }

    private static String target(String shape, String text) {
        return "<p:tgtEl><p:spTgt spid=\"" + shape + "\">" + text + "</p:spTgt></p:tgtEl>";
    }

    private static String show(String target, String clock) {
        return "<p:set><p:cBhvr><p:cTn " + clock + "/>" + target + "<p:attrNameLst><p:attrName>style.visibility</p:attrName>"
                + "</p:attrNameLst></p:cBhvr><p:to><p:strVal val=\"visible\"/></p:to></p:set>";
    }

    private static String flyIn(String target) {
        return show(target, "dur=\"1\" fill=\"hold\"") + "<p:anim calcmode=\"lin\" valueType=\"num\"><p:cBhvr additive=\"base\">"
                + "<p:cTn dur=\"500\" fill=\"hold\"/>" + target + "<p:attrNameLst><p:attrName>ppt_y</p:attrName></p:attrNameLst></p:cBhvr>"
                + "<p:tavLst><p:tav tm=\"0\"><p:val><p:strVal val=\"1+#ppt_h/2\"/></p:val></p:tav>"
                + "<p:tav tm=\"100000\"><p:val><p:strVal val=\"#ppt_y\"/></p:val></p:tav></p:tavLst></p:anim>";
    }

    private static SlideTiming parse(String xml) throws Exception {
        return SlideTiming.parse(Xml.parse(xml.getBytes(StandardCharsets.UTF_8)).getDocumentElement());
    }

    private static State at(SlideTiming t, int step, double... elapsed) {
        return t.at(step, elapsed, x -> PLACE).get(BOX);
    }

    @Test
    void flyInWaitsForTheClickAndMovesFromBelowToItsPlace() throws Exception {
        SlideTiming t = parse(timing(step(false, flyIn(target("5", "")))));
        assertEquals(1, t.clicks());
        assertFalse(at(t, 0, 0).visible, "not there before the click");
        assertEquals(1.05, at(t, 1, 0, 0).y, 0.001, "just under the slide");
        assertEquals((1.05 + 0.4) / 2, at(t, 1, 0, 250).y, 0.001, "half way");
        State end = at(t, 1, 0, 5000);
        assertTrue(end.visible);
        assertEquals(0.4, end.y, 1e-9);
    }

    @Test
    void whatStartsWithTheSlideNeedsNoClick() throws Exception {
        SlideTiming t = parse(timing(step(true, flyIn(target("5", ""))), step(false, show(target("6", ""), "dur=\"1\" fill=\"hold\""))));
        assertEquals(1, t.clicks());
        assertTrue(at(t, 0, 600).visible);
        assertFalse(at(t, 0, -100).visible, "waits for the transition into the slide");
    }

    @Test
    void aFormulaEndsAtTheObjectsOwnSize() throws Exception {
        String swivel = show(target("5", ""), "dur=\"1\" fill=\"hold\"") + "<p:anim calcmode=\"lin\" valueType=\"num\"><p:cBhvr>"
                + "<p:cTn dur=\"1000\" fill=\"hold\"/>" + target("5", "") + "<p:attrNameLst><p:attrName>ppt_w</p:attrName></p:attrNameLst></p:cBhvr>"
                + "<p:tavLst><p:tav tm=\"0\" fmla=\"#ppt_w*sin(2.5*pi*$)\"><p:val><p:fltVal val=\"0\"/></p:val></p:tav>"
                + "<p:tav tm=\"100000\"><p:val><p:fltVal val=\"1\"/></p:val></p:tav></p:tavLst></p:anim>";
        SlideTiming t = parse(timing(step(false, swivel)));
        assertEquals(0, at(t, 1, 0, 0).w, 1e-9);
        assertEquals(0.2, at(t, 1, 0, 200).w, 1e-9);
        assertEquals(0.2, at(t, 1, 0, 9000).w, 1e-9);
    }

    @Test
    void flashOnceIsGoneAgain() throws Exception {
        SlideTiming t = parse(timing(step(false, show(target("5", ""), "dur=\"1000\""))));
        assertTrue(at(t, 1, 0, 500).visible);
        assertFalse(at(t, 1, 0, 1500).visible);
    }

    @Test
    void formulasAndMotionPaths() {
        assertEquals(1.05, Formula.eval("1+#ppt_h/2", PLACE, 0), 1e-9);
        assertEquals(-0.1, Formula.eval("0-#ppt_w/2", PLACE, 0), 1e-9);
        assertTrue(Double.isNaN(Formula.eval("Times New Roman", PLACE, 0)));
        MotionPath path = MotionPath.parse("M 0 0 L 0.25 0 L 0.25 0.25 E");
        assertEquals(0.25, path.at(0.5)[0], 1e-6);
        assertEquals(0.125, path.at(0.75)[1], 1e-6);
        assertNull(MotionPath.parse(""));
    }

    /** The whole way: a real file, its layers drawn by the built-in renderer, played to the end. */
    @Test
    void afterTheLastClickTheSlideLooksAsDesigned(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("deck.pptx");
        String timingXml;
        try (XMLSlideShow show = new XMLSlideShow(); OutputStream out = Files.newOutputStream(file)) {
            XSLFSlide slide = show.createSlide();
            slide.getBackground().setFillColor(new Color(0x103080));
            XSLFAutoShape still = slide.createAutoShape();
            still.setAnchor(new Rectangle(500, 100, 100, 100));
            still.setFillColor(Color.GREEN);
            XSLFTextBox lines = slide.createTextBox();
            lines.setAnchor(new Rectangle(40, 60, 400, 200));
            lines.setFillColor(new Color(0x802020));
            lines.setText("First");
            lines.addNewTextParagraph().addNewTextRun().setText("Second");
            lines.getTextParagraphs().forEach(p -> p.getTextRuns().forEach(r -> r.setFontColor(Color.WHITE)));
            String id = String.valueOf(lines.getShapeId());
            String xml = timing(step(false, flyIn(target(id, "<p:txEl><p:pRg st=\"0\" end=\"0\"/></p:txEl>"))),
                    step(false, flyIn(target(id, "<p:txEl><p:pRg st=\"1\" end=\"1\"/></p:txEl>"))));
            show.write(out);
            timingXml = xml;
        }
        // POI cannot add animations: put them into the slide's part
        try (var zip = java.nio.file.FileSystems.newFileSystem(file)) {
            Path part = zip.getPath("ppt/slides/slide1.xml");
            Files.writeString(part, Files.readString(part).replace("</p:sld>", timingXml + "</p:sld>"));
        }
        PresentationRenderer renderer = new PoiPresentationRenderer();
        var motion = SlideLayers.create(file, renderer, dir.resolve("a"), 960, 540, p -> { }, () -> false);
        assertNotNull(motion.get(0).animation());
        SlideAnimation a = SlideAnimation.load(motion.get(0).animation());
        assertEquals(2, a.timing().clicks());
        BufferedImage original;
        try (var doc = renderer.open(file)) {
            original = doc.render(0, 960, 540, new ArrayList<>());
        }
        int w = original.getWidth();
        int h = original.getHeight();
        assertTrue(different(original, moment(a, w, h, 0, 0)) > 50, "the lines are not there yet");
        BufferedImage end = moment(a, w, h, 2, 9000, 9000, 9000);
        assertEquals(0, different(original, end));
        // the box stays where it is while a line moves in
        BufferedImage moving = moment(a, w, h, 1, 9000, 100);
        assertEquals(original.getRGB(w * 300 / 720, h * 240 / 540), moving.getRGB(w * 300 / 720, h * 240 / 540));
    }

    private static BufferedImage moment(SlideAnimation a, int w, int h, int step, double... elapsed) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        a.paint(g, w, h, step, elapsed);
        g.dispose();
        return img;
    }

    private static int different(BufferedImage a, BufferedImage b) {
        int n = 0;
        for (int y = 0; y < a.getHeight(); y++) {
            for (int x = 0; x < a.getWidth(); x++) {
                Color p = new Color(a.getRGB(x, y));
                Color q = new Color(b.getRGB(x, y));
                if (Math.abs(p.getRed() - q.getRed()) + Math.abs(p.getGreen() - q.getGreen()) + Math.abs(p.getBlue() - q.getBlue()) > 40) {
                    n++;
                }
            }
        }
        return n;
    }

    /** Presentations imported before animations were played still open. */
    @Test
    void anOlderImportStillOpens() {
        PresentationService.Manifest m = Json.readOrNull("""
                {"format":1,"name":"a","source":"a.pptx","renderer":"x","slideCount":1,"sourceSize":1,"sourceModified":1,
                 "renderedAt":"","slides":[{"number":1,"title":"T","warnings":[]}]}""", PresentationService.Manifest.class);
        assertNotNull(m);
        assertNull(m.slides().getFirst().transition());
    }
}
