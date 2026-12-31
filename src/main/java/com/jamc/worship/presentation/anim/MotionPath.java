package com.jamc.worship.presentation.anim;

import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A motion path ("M 0 0 L 0.25 0 E", parts of the slide), walked at an even speed. */
final class MotionPath {

    private static final Pattern TOKEN = Pattern.compile("[MmLlCcZzEe](?![0-9])|[-+]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?");

    private final List<double[]> points = new ArrayList<>(); // x, y, distance from the start

    /** Null when the text is not a path. */
    static MotionPath parse(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        Path2D.Double path = new Path2D.Double();
        List<String> tokens = new ArrayList<>();
        Matcher m = TOKEN.matcher(text);
        while (m.find()) {
            tokens.add(m.group());
        }
        char command = 'M';
        double x = 0;
        double y = 0;
        int i = 0;
        try {
            while (i < tokens.size()) {
                String t = tokens.get(i);
                if (Character.isLetter(t.charAt(0))) {
                    command = t.charAt(0);
                    i++;
                    if (command == 'Z' || command == 'z') {
                        path.closePath();
                    }
                    if (command == 'E' || command == 'e') {
                        break;
                    }
                    continue;
                }
                boolean relative = Character.isLowerCase(command);
                int count = Character.toUpperCase(command) == 'C' ? 6 : 2;
                double[] v = new double[count];
                for (int k = 0; k < count; k++) {
                    v[k] = Double.parseDouble(tokens.get(i++)) + (relative ? (k % 2 == 0 ? x : y) : 0);
                }
                x = v[count - 2];
                y = v[count - 1];
                switch (Character.toUpperCase(command)) {
                    case 'M' -> {
                        path.moveTo(x, y);
                        command = relative ? 'l' : 'L';
                    }
                    case 'C' -> path.curveTo(v[0], v[1], v[2], v[3], x, y);
                    default -> path.lineTo(x, y);
                }
            }
        } catch (RuntimeException e) {
            return null;
        }
        MotionPath out = new MotionPath();
        double[] c = new double[6];
        double length = 0;
        double[] start = null;
        for (PathIterator it = path.getPathIterator(null, 0.0005); !it.isDone(); it.next()) {
            int type = it.currentSegment(c);
            double[] at = type == PathIterator.SEG_CLOSE ? start : new double[]{c[0], c[1]};
            if (type == PathIterator.SEG_MOVETO) {
                start = at;
            } else if (!out.points.isEmpty()) {
                double[] last = out.points.getLast();
                length += Math.hypot(at[0] - last[0], at[1] - last[1]);
            }
            out.points.add(new double[]{at[0], at[1], length});
        }
        return out.points.isEmpty() ? null : out;
    }

    double[] at(double p) {
        double d = points.getLast()[2] * p;
        for (int i = 1; i < points.size(); i++) {
            double[] b = points.get(i);
            if (b[2] >= d) {
                double[] a = points.get(i - 1);
                double part = b[2] > a[2] ? (d - a[2]) / (b[2] - a[2]) : 1;
                return new double[]{a[0] + (b[0] - a[0]) * part, a[1] + (b[1] - a[1]) * part};
            }
        }
        return points.getLast();
    }
}
