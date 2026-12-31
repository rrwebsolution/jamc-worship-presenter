package com.jamc.worship.presentation.anim;

import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.LinearGradientPaint;
import java.awt.RenderingHints;
import java.awt.geom.Arc2D;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.Random;

/** PowerPoint's reveal effects (Wipe, Split, Shape, Wheel, Blinds...): the part of an object that is seen so far. */
final class RevealMask {

    private RevealMask() {
    }

    /** @param x the object's area in the picture's pixels (with its y, w, h) */
    static BufferedImage apply(BufferedImage image, SlideTiming.Reveal r, double x, double y, double w, double h) {
        if (r.progress() >= 1) {
            return r.in() ? image : new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB_PRE);
        }
        // text may reach over its frame's edge: the area always covers the whole picture
        double right = Math.max(x + w, image.getWidth());
        double bottom = Math.max(y + h, image.getHeight());
        x = Math.min(x, 0);
        y = Math.min(y, 0);
        w = right - x;
        h = bottom - y;
        BufferedImage out = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_ARGB_PRE);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        int open = r.filter().indexOf('(');
        String kind = open < 0 ? r.filter() : r.filter().substring(0, open);
        String option = open < 0 ? "" : r.filter().substring(open + 1).replace(")", "");
        double p = r.progress();
        if (kind.equals("wipe")) {
            wipe(g, option, p, r.in(), x, y, w, h);
        } else if (kind.equals("slide")) {
            // the object slides out from behind an edge
            double left = 1 - (r.in() ? p : 1 - p);
            int dx = (int) Math.round(option.equals("fromLeft") ? -w * left : option.equals("fromRight") ? w * left : 0);
            int dy = (int) Math.round(option.equals("fromTop") ? -h * left : option.equals("fromBottom") ? h * left : 0);
            g.drawImage(image, dx, dy, null);
            g.dispose();
            return out;
        } else {
            Area seen = area(kind, option, p, x, y, w, h);
            if (!r.in()) {
                Area rest = new Area(new Rectangle2D.Double(x, y, w, h));
                rest.subtract(seen);
                seen = rest;
            }
            g.setColor(Color.WHITE);
            g.fill(seen);
        }
        g.setComposite(AlphaComposite.SrcIn);
        g.drawImage(image, 0, 0, null);
        g.dispose();
        return out;
    }

    /** From one side to the other with PowerPoint's soft edge. "down" starts at the bottom, "left" at the left. */
    private static void wipe(Graphics2D g, String from, double p, boolean in, double x, double y, double w, double h) {
        boolean vertical = from.equals("up") || from.equals("down");
        double length = vertical ? h : w;
        double soft = Math.max(2, length * 0.1);
        double edge = p * (length + soft); // the front of the soft part, from the starting side
        double a = edge - soft;
        boolean far = from.equals("down") || from.equals("right");
        float start = (float) (vertical ? (far ? y + h - a : y + a) : far ? x + w - a : x + a);
        float end = (float) (vertical ? (far ? y + h - edge : y + edge) : far ? x + w - edge : x + edge);
        Color done = in ? Color.WHITE : new Color(255, 255, 255, 0);
        Color rest = in ? new Color(255, 255, 255, 0) : Color.WHITE;
        g.setPaint(vertical ? new LinearGradientPaint(0, start, 0, end, new float[]{0, 1}, new Color[]{done, rest})
                : new LinearGradientPaint(start, 0, end, 0, new float[]{0, 1}, new Color[]{done, rest}));
        g.fill(new Rectangle2D.Double(x, y, w, h));
    }

    private static Area area(String kind, String option, double p, double x, double y, double w, double h) {
        Area all = new Area(new Rectangle2D.Double(x, y, w, h));
        Area a = new Area();
        double cx = x + w / 2;
        double cy = y + h / 2;
        boolean inwards = option.equals("in");
        switch (kind) {
            case "box", "circle", "diamond", "plus" -> {
                double size = inwards ? 1 - p : p;
                Area shape = switch (kind) {
                    case "circle" -> new Area(new Ellipse2D.Double(cx - w * size * 0.7072, cy - h * size * 0.7072,
                            w * size * 1.4144, h * size * 1.4144));
                    case "diamond" -> new Area(polygon(cx, cy - h * size, cx + w * size, cy, cx, cy + h * size, cx - w * size, cy));
                    case "plus" -> {
                        Area plus = new Area(new Rectangle2D.Double(cx - w * size / 2, y, w * size, h));
                        plus.add(new Area(new Rectangle2D.Double(x, cy - h * size / 2, w, h * size)));
                        yield plus;
                    }
                    default -> new Area(new Rectangle2D.Double(cx - w * size / 2, cy - h * size / 2, w * size, h * size));
                };
                if (!inwards) {
                    shape.intersect(all);
                    return shape;
                }
                all.subtract(shape);
                return all;
            }
            case "barn" -> { // Split: two halves of a door
                boolean vertical = option.endsWith("Vertical");
                boolean in = option.startsWith("in");
                double size = in ? 1 - p : p;
                Area gap = new Area(vertical ? new Rectangle2D.Double(cx - w * size / 2, y, w * size, h)
                        : new Rectangle2D.Double(x, cy - h * size / 2, w, h * size));
                if (!in) {
                    return gap;
                }
                all.subtract(gap);
                return all;
            }
            case "blinds" -> {
                boolean vertical = option.equals("vertical");
                for (int i = 0; i < 6; i++) {
                    a.add(new Area(vertical ? new Rectangle2D.Double(x + w * i / 6, y, w / 6 * p, h)
                            : new Rectangle2D.Double(x, y + h * i / 6, w, h / 6 * p)));
                }
                return a;
            }
            case "checkerboard" -> {
                boolean down = option.equals("down");
                for (int row = 0; row < 6; row++) {
                    for (int col = -1; col < 6; col++) {
                        double shift = (down ? col : row) % 2 == 0 ? 0 : 0.5;
                        a.add(new Area(down ? new Rectangle2D.Double(x + w * (col + 1) / 7, y + h * (row - shift) / 6, w / 7, h / 6 * p)
                                : new Rectangle2D.Double(x + w * (col + shift) / 6, y + h * row / 6, w / 6 * p, h / 6)));
                    }
                }
                a.intersect(all);
                return a;
            }
            case "wheel", "wedge" -> {
                double radius = Math.hypot(w, h);
                int spokes = kind.equals("wedge") ? 1 : (int) Math.max(1, SlideTiming.number(option, 1));
                for (int i = 0; i < spokes; i++) {
                    double from = kind.equals("wedge") ? 90 - 180 * p : 90 - 360.0 * i / spokes - 360 * p / spokes;
                    a.add(new Area(new Arc2D.Double(cx - radius, cy - radius, 2 * radius, 2 * radius, from,
                            kind.equals("wedge") ? 360 * p : 360 * p / spokes, Arc2D.PIE)));
                }
                a.intersect(all);
                return a;
            }
            case "strips" -> { // a diagonal edge; "downLeft" moves towards that corner
                boolean left = option.endsWith("Left");
                boolean up = option.startsWith("up");
                double d = 2 * p;
                double sx = left ? x + w : x;
                double sy = up ? y + h : y;
                double ex = left ? -w * d : w * d;
                double ey = up ? -h * d : h * d;
                a = new Area(polygon(sx, sy, sx + ex, sy, sx, sy + ey));
                a.intersect(all);
                return a;
            }
            case "randombar" -> {
                boolean vertical = option.equals("vertical");
                Random random = new Random(7);
                for (int i = 0; i < 60; i++) {
                    if (random.nextDouble() < p) {
                        a.add(new Area(vertical ? new Rectangle2D.Double(x + w * i / 60, y, w / 60 + 0.5, h)
                                : new Rectangle2D.Double(x, y + h * i / 60, w, h / 60 + 0.5)));
                    }
                }
                return a;
            }
            default -> { // dissolve and anything new
                Random random = new Random(11);
                Path2D.Double cells = new Path2D.Double(Path2D.WIND_NON_ZERO);
                for (int row = 0; row < 24; row++) {
                    for (int col = 0; col < 32; col++) {
                        if (random.nextDouble() < p) {
                            cells.append(new Rectangle2D.Double(x + w * col / 32, y + h * row / 24, w / 32 + 0.5, h / 24 + 0.5), false);
                        }
                    }
                }
                return new Area(cells);
            }
        }
    }

    private static Path2D polygon(double... xy) {
        Path2D.Double p = new Path2D.Double();
        p.moveTo(xy[0], xy[1]);
        for (int i = 2; i < xy.length; i += 2) {
            p.lineTo(xy[i], xy[i + 1]);
        }
        p.closePath();
        return p;
    }
}
