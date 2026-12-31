package com.jamc.worship.presentation.anim;

import com.jamc.worship.presentation.anim.SlideTiming.Bounds;

/** The small formulas PowerPoint writes in animations: "1+#ppt_h/2", "#ppt_w*sin(2.5*pi*$)". */
final class Formula {

    private final String s;
    private final Bounds b;
    private final double x;
    private int i;

    private Formula(String s, Bounds b, double x) {
        this.s = s;
        this.b = b;
        this.x = x;
    }

    /** NaN when it is not a number or a formula. {@code x} is the value of "$". */
    static double eval(String text, Bounds b, double x) {
        if (text == null || text.isBlank()) {
            return Double.NaN;
        }
        try {
            Formula f = new Formula(text.replace(" ", "").toLowerCase(java.util.Locale.ROOT), b, x);
            double v = f.sum();
            return f.i == f.s.length() ? v : Double.NaN;
        } catch (RuntimeException e) {
            return Double.NaN;
        }
    }

    private boolean take(char c) {
        if (i < s.length() && s.charAt(i) == c) {
            i++;
            return true;
        }
        return false;
    }

    private double sum() {
        double v = product();
        while (true) {
            if (take('+')) {
                v += product();
            } else if (take('-')) {
                v -= product();
            } else {
                return v;
            }
        }
    }

    private double product() {
        double v = signed();
        while (true) {
            if (take('*')) {
                v *= signed();
            } else if (take('/')) {
                v /= signed();
            } else {
                return v;
            }
        }
    }

    private double signed() {
        if (take('-')) {
            return -signed();
        }
        if (take('+')) {
            return signed();
        }
        double v = atom();
        return take('^') ? Math.pow(v, signed()) : v;
    }

    private double atom() {
        if (take('(')) {
            double v = sum();
            close();
            return v;
        }
        if (take('$')) {
            return x;
        }
        int start = i;
        while (i < s.length() && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '.'
                || (s.charAt(i) == 'e' && i > start && i + 1 < s.length()
                && (Character.isDigit(s.charAt(i + 1)) || s.charAt(i + 1) == '-' || s.charAt(i + 1) == '+'))
                || ((s.charAt(i) == '-' || s.charAt(i) == '+') && i > start && s.charAt(i - 1) == 'e'))) {
            i++;
        }
        if (i > start) {
            return Double.parseDouble(s.substring(start, i));
        }
        take('#');
        start = i;
        while (i < s.length() && (Character.isLetterOrDigit(s.charAt(i)) || s.charAt(i) == '_')) {
            i++;
        }
        String name = s.substring(start, i);
        if (take('(')) {
            double a = sum();
            double second = take(',') ? sum() : Double.NaN;
            close();
            return switch (name) {
                case "sin" -> Math.sin(a);
                case "cos" -> Math.cos(a);
                case "tan" -> Math.tan(a);
                case "asin" -> Math.asin(a);
                case "acos" -> Math.acos(a);
                case "atan" -> Math.atan(a);
                case "abs" -> Math.abs(a);
                case "sqrt" -> Math.sqrt(a);
                case "exp" -> Math.exp(a);
                case "ln" -> Math.log(a);
                case "log" -> Math.log10(a);
                case "floor" -> Math.floor(a);
                case "ceil" -> Math.ceil(a);
                case "round" -> Math.rint(a);
                case "min" -> Math.min(a, second);
                case "max" -> Math.max(a, second);
                default -> throw new IllegalArgumentException(name);
            };
        }
        return switch (name) {
            case "ppt_x" -> b.x();
            case "ppt_y" -> b.y();
            case "ppt_w" -> b.w();
            case "ppt_h" -> b.h();
            case "ppt_r" -> 0;
            case "pi" -> Math.PI;
            case "e" -> Math.E;
            default -> throw new IllegalArgumentException(name);
        };
    }

    private void close() {
        if (!take(')')) {
            throw new IllegalArgumentException(s);
        }
    }
}
