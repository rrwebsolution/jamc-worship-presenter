package com.jamc.worship.presentation.anim;

import com.jamc.worship.presentation.anim.SlideTiming.Bounds;
import com.jamc.worship.presentation.anim.SlideTiming.Reveal;
import com.jamc.worship.presentation.anim.SlideTiming.State;
import com.jamc.worship.presentation.anim.SlideTiming.Target;
import com.jamc.worship.util.Json;

import javax.imageio.ImageIO;
import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** One animated slide, ready to draw at any moment: its layers (see {@link SlideLayers}) and its {@link SlideTiming}. */
public final class SlideAnimation {

    /** The saved form. The picture is {@code width} x {@code height}; layers are in its pixels, back to front. */
    public record Data(int format, int width, int height, String base, String timing, List<LayerData> layers) {
    }

    /** @param target what moves it, or null for objects that stay still */
    public record LayerData(String file, int x, int y, int w, int h, Target target, Bounds bounds) {
    }

    private record Layer(BufferedImage image, LayerData data) {
    }

    private final int width;
    private final int height;
    private final BufferedImage base;
    private final List<Layer> layers = new ArrayList<>();
    private final SlideTiming timing;
    private final Map<Target, Bounds> bounds = new HashMap<>();

    private SlideAnimation(Path json, Data d) throws IOException {
        timing = SlideTiming.parse(Xml.parse(d.timing.getBytes(StandardCharsets.UTF_8)).getDocumentElement());
        if (timing == null) {
            throw new IOException("No animation in " + json);
        }
        width = d.width;
        height = d.height;
        base = read(json.resolveSibling(d.base), BufferedImage.TYPE_INT_RGB);
        for (LayerData l : d.layers) {
            layers.add(new Layer(read(json.resolveSibling(l.file), BufferedImage.TYPE_INT_ARGB_PRE), l));
            if (l.target != null) {
                bounds.put(l.target, l.bounds);
                // the whole object: its frame, or everything it shows
                bounds.merge(Target.whole(l.target.shape()), l.bounds, SlideAnimation::union);
            }
        }
    }

    /** Reads the pictures too: call it off the Swing thread. */
    public static SlideAnimation load(Path json) throws IOException {
        Data d = Json.readOrNull(Files.readString(json, StandardCharsets.UTF_8), Data.class);
        if (d == null) {
            throw new IOException("Unreadable animation: " + json);
        }
        return new SlideAnimation(json, d);
    }

    private static BufferedImage read(Path file, int type) throws IOException {
        BufferedImage raw = ImageIO.read(file.toFile());
        if (raw == null) {
            throw new IOException("Unreadable picture: " + file);
        }
        BufferedImage out = new BufferedImage(raw.getWidth(), raw.getHeight(), type);
        Graphics2D g = out.createGraphics();
        g.drawImage(raw, 0, 0, null);
        g.dispose();
        return out;
    }

    private static Bounds union(Bounds a, Bounds b) {
        double left = Math.min(a.x() - a.w() / 2, b.x() - b.w() / 2);
        double right = Math.max(a.x() + a.w() / 2, b.x() + b.w() / 2);
        double top = Math.min(a.y() - a.h() / 2, b.y() - b.h() / 2);
        double bottom = Math.max(a.y() + a.h() / 2, b.y() + b.h() / 2);
        return new Bounds((left + right) / 2, (top + bottom) / 2, right - left, bottom - top);
    }

    public SlideTiming timing() {
        return timing;
    }

    /**
     * Draws the slide as it is at one moment, in the middle of {@code g}'s {@code w} x {@code h} area (black around a
     * 4:3 slide). Nothing is drawn outside the slide.
     *
     * @param step    see {@link SlideTiming#at}
     * @param elapsed see {@link SlideTiming#at}
     */
    public void paint(Graphics2D g, int w, int h, int step, double[] elapsed) {
        Map<Target, State> states = timing.at(step, elapsed, bounds::get);
        g.setColor(Color.BLACK);
        g.fillRect(0, 0, w, h);
        Graphics2D s = (Graphics2D) g.create();
        try {
            double scale = Math.min(w / (double) width, h / (double) height);
            s.translate((int) Math.round((w - width * scale) / 2), (int) Math.round((h - height * scale) / 2));
            if (scale != 1) {
                s.scale(scale, scale);
            }
            s.clipRect(0, 0, width, height);
            s.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            s.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_SPEED);
            s.drawImage(base, 0, 0, null);
            for (Layer l : layers) {
                paint(s, l, states);
            }
        } finally {
            s.dispose();
        }
    }

    private void paint(Graphics2D g, Layer l, Map<Target, State> states) {
        LayerData d = l.data;
        BufferedImage image = l.image;
        AffineTransform move = new AffineTransform();
        double opacity = 1;
        if (d.target != null) {
            // an effect on the whole object also carries its paragraphs, which may have their own on top
            Target whole = Target.whole(d.target.shape());
            List<Target> targets = whole.equals(d.target) ? List.of(whole) : List.of(whole, d.target);
            for (Target t : targets) {
                State s = states.get(t);
                Bounds b = bounds.get(t);
                if (s == null || b == null) {
                    continue;
                }
                if (!s.visible || s.opacity <= 0) {
                    return;
                }
                opacity *= s.opacity;
                move.concatenate(transform(s, b));
                for (Reveal r : s.reveals) {
                    image = RevealMask.apply(image, r, (b.x() - b.w() / 2) * width - d.x, (b.y() - b.h() / 2) * height - d.y,
                            b.w() * width, b.h() * height);
                }
            }
        }
        if (Math.abs(move.getDeterminant()) < 1e-9) {
            return; // shrunk to nothing
        }
        Graphics2D p = (Graphics2D) g.create();
        p.transform(move);
        if (opacity < 1) {
            p.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, (float) Math.clamp(opacity, 0, 1)));
        }
        p.drawImage(image, d.x, d.y, null);
        p.dispose();
    }

    private AffineTransform transform(State s, Bounds b) {
        AffineTransform t = new AffineTransform();
        double sx = s.scaleX * (b.w() > 0 ? s.w / b.w() : 1);
        double sy = s.scaleY * (b.h() > 0 ? s.h / b.h() : 1);
        double dx = (s.x + s.moveX - b.x()) * width;
        double dy = (s.y + s.moveY - b.y()) * height;
        if (sx == 1 && sy == 1 && s.rotation == 0) {
            t.translate(dx, dy);
            return t;
        }
        double cx = b.x() * width;
        double cy = b.y() * height;
        t.translate(cx + dx, cy + dy);
        t.rotate(Math.toRadians(s.rotation));
        t.scale(sx, sy);
        t.translate(-cx, -cy);
        return t;
    }
}
