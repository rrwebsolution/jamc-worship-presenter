package com.jamc.worship.presentation.anim;

import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * The animations of one PowerPoint slide: the slide's {@code p:timing}, read as PowerPoint writes it. Every effect
 * (Fly In, Fade, Zoom, Spin...) is stored in the file as small instructions ("move ppt_y from below the slide to its
 * place in 500 ms"), so those are played as they are, instead of guessing from the effect's name.
 *
 * <p>Step 0 is what plays by itself when the slide appears; each further step is one click (Next).
 */
public final class SlideTiming {

    /** What an effect moves: a whole shape, its fill only ({@link #BACKGROUND}), or some of its paragraphs. */
    public record Target(String shape, int first, int last) {
        static final int WHOLE = -1;
        static final int BACKGROUND = -2;

        public static Target whole(String shape) {
            return new Target(shape, WHOLE, WHOLE);
        }

        public boolean paragraphs() {
            return first >= 0;
        }
    }

    /** Middle and size as a part of the slide (0..1), PowerPoint's ppt_x, ppt_y, ppt_w and ppt_h. */
    public record Bounds(double x, double y, double w, double h) {
    }

    /** A reveal effect in progress. {@code in}: appearing, else disappearing. */
    public record Reveal(String filter, double progress, boolean in) {
    }

    /** How a target looks at one moment. */
    public static final class State {
        public boolean visible = true;
        public double x;
        public double y;
        public double w;
        public double h;
        public double rotation;
        public double opacity = 1;
        public double scaleX = 1;
        public double scaleY = 1;
        public double moveX;
        public double moveY;
        public final List<Reveal> reveals = new ArrayList<>();
    }

    private enum Kind { GROUP, SET, ANIM, EFFECT, SCALE, ROTATE, MOTION }

    /** An instruction, or a group of them with its own clock. Times in ms. */
    private static final class Node {
        Kind kind = Kind.GROUP;
        double begin;
        double duration = Double.NaN; // NaN: not given
        double repeat = 1;
        double accel;
        double decel;
        boolean reverse;
        boolean hold;
        final List<Node> children = new ArrayList<>();
        Target target;
        String attribute;
        String value; // set: to; effect: filter
        boolean in = true;
        boolean discrete;
        double effectOpacity = Double.NaN;
        List<Key> keys = List.of();
        String from;
        String to;
        String by;
        double[] fromXY;
        double[] toXY;
        double[] byXY;
        MotionPath path;

        double simple() {
            if (!Double.isNaN(duration)) {
                return duration;
            }
            double d = 0;
            for (Node c : children) {
                d = Math.max(d, c.begin + c.length(true));
            }
            return d;
        }

        /** @param finite count something that repeats for ever once */
        double length(boolean finite) {
            double d = simple();
            if (Double.isInfinite(d)) {
                return finite ? 0 : d;
            }
            return d * (reverse ? 2 : 1) * (finite && Double.isInfinite(repeat) ? 1 : repeat);
        }

        boolean endless() {
            return (Double.isInfinite(repeat) && simple() > 0) || children.stream().anyMatch(Node::endless);
        }
    }

    /** A point of an animated value: at {@code time} (0..1), a number or a formula. */
    private record Key(double time, String value, String formula) {
    }

    private record Step(Node node, List<Node> onNextClick) {
    }

    private final List<Step> steps = new ArrayList<>();
    private final Set<Target> targets = new LinkedHashSet<>();
    private final Map<Target, Boolean> startsHidden = new HashMap<>();
    private final Set<String> notPlayed = new LinkedHashSet<>();

    private SlideTiming() {
    }

    /** Reads a {@code p:timing} element. Null when nothing in it can be played. */
    public static SlideTiming parse(Element timing) {
        SlideTiming t = new SlideTiming();
        t.steps.add(new Step(new Node(), new ArrayList<>()));
        for (Element ctn : Xml.descendants(timing, "cTn")) {
            String type = ctn.getAttribute("nodeType");
            if ("interactiveSeq".equals(type)) {
                t.notPlayed.add("effects started by clicking an object");
            } else if ("mainSeq".equals(type)) {
                Element list = Xml.child(ctn, "childTnLst");
                boolean first = true;
                for (Element par : list == null ? List.<Element>of() : Xml.children(list)) {
                    List<Node> after = new ArrayList<>();
                    Node n = t.node(par, after);
                    if (n == null) {
                        continue;
                    }
                    boolean auto = first && startsByItself(par);
                    first = false;
                    n.begin = 0; // "indefinite": the click is the beginning
                    if (auto) {
                        t.steps.set(0, new Step(n, after));
                    } else {
                        t.steps.add(new Step(n, after));
                    }
                }
            }
        }
        for (Step s : t.steps) {
            t.findStart(s.node);
        }
        return t.targets.isEmpty() ? null : t;
    }

    /** The first group plays with the slide when its first effect is "With / After previous". */
    private static boolean startsByItself(Element par) {
        Element ctn = Xml.child(par, "cTn");
        Element conds = ctn == null ? null : Xml.child(ctn, "stCondLst");
        if (conds != null) {
            for (Element c : Xml.children(conds)) {
                if ("onBegin".equals(c.getAttribute("evt")) || !"indefinite".equals(c.getAttribute("delay"))) {
                    return true;
                }
            }
        }
        return false;
    }

    private Node node(Element e, List<Node> onNextClick) {
        Node n = new Node();
        String name = Xml.name(e);
        Element ctn;
        Element behavior = Xml.child(e, "cBhvr");
        if (behavior != null) {
            ctn = Xml.child(behavior, "cTn");
            n.target = target(behavior);
            Element attrs = Xml.child(behavior, "attrNameLst");
            List<Element> names = attrs == null ? List.of() : Xml.children(attrs);
            n.attribute = names.isEmpty() ? "" : names.getFirst().getTextContent().strip();
        } else {
            ctn = Xml.child(e, "cTn");
        }
        if (ctn == null) {
            return null; // sound, video and program commands
        }
        clock(n, ctn);
        switch (name) {
            case "par", "seq", "excl" -> {
                Element kids = Xml.child(ctn, "childTnLst");
                for (Element k : kids == null ? List.<Element>of() : Xml.children(kids)) {
                    Node c = node(k, onNextClick);
                    if (c != null) {
                        n.children.add(c);
                    }
                }
                Element after = Xml.child(ctn, "subTnLst"); // "After animation: hide"
                for (Element k : after == null ? List.<Element>of() : Xml.children(after)) {
                    Node c = node(k, onNextClick);
                    Element kb = Xml.child(k, "cBhvr");
                    Element kc = kb == null ? null : Xml.child(kb, "cTn");
                    if (c == null || kc == null) {
                        continue;
                    }
                    if ("nextClick".equals(kc.getAttribute("masterRel"))) {
                        onNextClick.add(c);
                    } else {
                        c.begin = n.simple();
                        n.children.add(c);
                    }
                }
                return n;
            }
            case "set" -> {
                n.kind = Kind.SET;
                Element to = Xml.child(e, "to");
                n.value = to == null ? null : value(to);
                if (Double.isNaN(n.duration)) {
                    n.duration = 1;
                    n.hold = true;
                }
            }
            case "anim" -> {
                n.kind = Kind.ANIM;
                n.discrete = "discrete".equals(e.getAttribute("calcmode"));
                n.from = Xml.attribute(e, "from");
                n.to = Xml.attribute(e, "to");
                n.by = Xml.attribute(e, "by");
                Element tavs = Xml.child(e, "tavLst");
                List<Key> keys = new ArrayList<>();
                for (Element tav : tavs == null ? List.<Element>of() : Xml.children(tavs)) {
                    Element val = Xml.child(tav, "val");
                    keys.add(new Key(number(tav.getAttribute("tm"), 0) / 100000, val == null ? null : value(val),
                            Xml.attribute(tav, "fmla")));
                }
                n.keys = keys;
            }
            case "animEffect" -> {
                n.kind = Kind.EFFECT;
                n.value = e.getAttribute("filter");
                n.in = !"out".equals(e.getAttribute("transition"));
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("opacity:\\s*([0-9.]+)").matcher(e.getAttribute("prLst"));
                if (m.find()) {
                    n.effectOpacity = number(m.group(1), 1);
                }
            }
            case "animScale" -> {
                n.kind = Kind.SCALE;
                n.fromXY = point(e, "from", 100000);
                n.toXY = point(e, "to", 100000);
                n.byXY = point(e, "by", 100000);
            }
            case "animRot" -> {
                n.kind = Kind.ROTATE;
                n.from = Xml.attribute(e, "from");
                n.to = Xml.attribute(e, "to");
                n.by = Xml.attribute(e, "by");
            }
            case "animMotion" -> {
                n.kind = Kind.MOTION;
                n.path = MotionPath.parse(e.getAttribute("path"));
                n.byXY = point(e, "by", 100000);
                n.toXY = point(e, "to", 100000);
                if (n.path == null && n.byXY == null && n.toXY == null) {
                    return null;
                }
            }
            default -> {
                if ("animClr".equals(name)) {
                    notPlayed.add("color changes");
                }
                return null;
            }
        }
        if (n.target == null) {
            return null;
        }
        targets.add(n.target);
        return n;
    }

    private static void clock(Node n, Element ctn) {
        n.duration = time(ctn.getAttribute("dur"), Double.NaN);
        n.hold = "hold".equals(ctn.getAttribute("fill")) || "freeze".equals(ctn.getAttribute("fill"));
        n.accel = number(ctn.getAttribute("accel"), 0) / 100000;
        n.decel = number(ctn.getAttribute("decel"), 0) / 100000;
        n.reverse = "1".equals(ctn.getAttribute("autoRev")) || "true".equals(ctn.getAttribute("autoRev"));
        String repeat = ctn.getAttribute("repeatCount");
        n.repeat = "indefinite".equals(repeat) ? Double.POSITIVE_INFINITY : Math.max(0, number(repeat, 1000) / 1000);
        Element conds = Xml.child(ctn, "stCondLst");
        for (Element c : conds == null ? List.<Element>of() : Xml.children(conds)) {
            double d = time(c.getAttribute("delay"), 0);
            if (!Double.isInfinite(d)) {
                n.begin = Math.max(0, d);
                break;
            }
        }
        Element iterate = Xml.child(ctn, "iterate"); // by letter / word: played on the whole text at once
        if (iterate != null && Double.isNaN(n.duration)) {
            n.hold = true;
        }
    }

    private static Target target(Element behavior) {
        Element tgt = Xml.child(behavior, "tgtEl");
        Element sp = tgt == null ? null : Xml.child(tgt, "spTgt");
        if (sp == null) {
            return null;
        }
        String id = sp.getAttribute("spid");
        if (Xml.child(sp, "bg") != null) {
            return new Target(id, Target.BACKGROUND, Target.BACKGROUND);
        }
        Element tx = Xml.child(sp, "txEl");
        Element range = tx == null ? null : Xml.child(tx, "pRg");
        if (range != null) {
            int st = (int) number(range.getAttribute("st"), 0);
            return new Target(id, st, Math.max(st, (int) number(range.getAttribute("end"), st)));
        }
        return Target.whole(id);
    }

    private static String value(Element holder) {
        for (Element v : Xml.children(holder)) {
            String s = Xml.attribute(v, "val");
            if (s != null) {
                return s;
            }
        }
        return null;
    }

    private static double[] point(Element e, String name, double unit) {
        Element p = Xml.child(e, name);
        return p == null ? null : new double[]{number(p.getAttribute("x"), 0) / unit, number(p.getAttribute("y"), 0) / unit};
    }

    private static double time(String s, double fallback) {
        return "indefinite".equals(s) ? Double.POSITIVE_INFINITY : number(s, fallback);
    }

    static double number(String s, double fallback) {
        if (s == null || s.isBlank()) {
            return fallback;
        }
        try {
            String v = s.strip();
            return v.endsWith("%") ? Double.parseDouble(v.substring(0, v.length() - 1)) * 1000 : Double.parseDouble(v);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** An object whose first change is "appear" is not there before it; one that first disappears is. */
    private void findStart(Node n) {
        if (n.kind == Kind.SET && "style.visibility".equals(n.attribute)) {
            startsHidden.putIfAbsent(n.target, "visible".equals(n.value));
        }
        n.children.stream().sorted(java.util.Comparator.comparingDouble(c -> c.begin)).forEach(this::findStart);
    }

    /** Everything that some effect changes. */
    public Set<Target> targets() {
        return targets;
    }

    /** What the slide uses that is not played, in plain words. */
    public Set<String> notPlayed() {
        return notPlayed;
    }

    /** How many clicks the slide takes before Next goes to the next slide. */
    public int clicks() {
        return steps.size() - 1;
    }

    /** How long a step moves, in ms (something that repeats for ever counts once). */
    public double duration(int step) {
        Node n = steps.get(step).node;
        return n.begin + n.length(true);
    }

    /** True when something in the step never stops moving. */
    public boolean endless(int step) {
        return steps.get(step).node.endless();
    }

    /**
     * How everything looks.
     *
     * @param step    the step that is playing: 0 = only the slide's own start, 1 = after the first click...
     * @param elapsed ms since each step 0..{@code step} began; negative = not begun
     * @param bounds  where each target is on the slide
     */
    public Map<Target, State> at(int step, double[] elapsed, Function<Target, Bounds> bounds) {
        Map<Target, State> out = new LinkedHashMap<>();
        Map<Target, Bounds> base = new HashMap<>();
        for (Target t : targets) {
            Bounds b = bounds.apply(t);
            State s = new State();
            s.visible = !startsHidden.getOrDefault(t, false);
            if (b != null) {
                s.x = b.x;
                s.y = b.y;
                s.w = b.w;
                s.h = b.h;
            }
            base.put(t, b == null ? new Bounds(0.5, 0.5, 1, 1) : b);
            out.put(t, s);
        }
        for (int i = 0; i <= step && i < steps.size(); i++) {
            double t = i < step ? Math.max(elapsed[i], duration(i)) : elapsed[i]; // a click finishes the step before it
            if (t >= 0) {
                play(steps.get(i).node, t, out, base);
            }
            if (i < step) {
                for (Node n : steps.get(i).onNextClick) {
                    play(n, Double.MAX_VALUE / 4, out, base);
                }
            }
        }
        return out;
    }

    private void play(Node n, double parentTime, Map<Target, State> out, Map<Target, Bounds> base) {
        double t = parentTime - n.begin;
        if (t < 0) {
            return;
        }
        double d = n.simple();
        double local;
        if (Double.isInfinite(d)) {
            local = t;
        } else if (t >= n.length(false)) { // over
            if (n.kind != Kind.GROUP && !n.hold) {
                return; // back to what it was, e.g. "Flash once" is gone again
            }
            local = n.reverse ? 0 : n.kind == Kind.GROUP ? Math.max(d, t) : d;
        } else {
            local = d <= 0 ? 0 : t % (n.reverse ? 2 * d : d);
            if (local > d) {
                local = 2 * d - local;
            }
            if (n.accel > 0 || n.decel > 0) {
                local = ease(local / d, n.accel, n.decel) * d;
            }
        }
        if (n.kind == Kind.GROUP) {
            for (Node c : n.children) {
                play(c, local, out, base);
            }
            return;
        }
        double p = Double.isInfinite(d) || d <= 0 ? 1 : Math.clamp(local / d, 0, 1);
        apply(n, p, out.get(n.target), base.get(n.target));
    }

    /** Constant speed with a soft start and / or a soft end, over the same time. */
    static double ease(double p, double accel, double decel) {
        double a = Math.clamp(accel, 0, 1);
        double b = Math.clamp(decel, 0, 1 - a);
        double speed = 1 / (1 - a / 2 - b / 2);
        if (p < a) {
            return speed * p * p / (2 * a);
        }
        if (p <= 1 - b) {
            return speed * (p - a / 2);
        }
        return 1 - speed * (1 - p) * (1 - p) / (2 * b);
    }

    private static void apply(Node n, double p, State s, Bounds b) {
        switch (n.kind) {
            case SET -> {
                if ("style.visibility".equals(n.attribute)) {
                    s.visible = !"hidden".equals(n.value);
                } else {
                    set(s, n.attribute, Formula.eval(n.value, b, p));
                }
            }
            case ANIM -> set(s, n.attribute, animated(n, p, s, b));
            case EFFECT -> {
                if (!Double.isNaN(n.effectOpacity)) {
                    s.opacity *= n.effectOpacity;
                } else if (n.value != null && n.value.startsWith("fade")) {
                    s.opacity *= n.in ? p : 1 - p;
                } else if (n.value != null && !n.value.isBlank() && !n.value.startsWith("image")) {
                    s.reveals.add(new Reveal(n.value, p, n.in));
                }
            }
            case SCALE -> {
                double[] from = n.fromXY != null ? n.fromXY : new double[]{1, 1};
                double[] to = n.toXY != null ? n.toXY : n.byXY != null ? n.byXY : from;
                s.scaleX *= from[0] + (to[0] - from[0]) * p;
                s.scaleY *= from[1] + (to[1] - from[1]) * p;
            }
            case ROTATE -> {
                double from = number(n.from, 0);
                double to = n.to != null ? number(n.to, 0) : from + number(n.by, 0);
                s.rotation += (from + (to - from) * p) / 60000;
            }
            case MOTION -> {
                double[] at = n.path != null ? n.path.at(p) : n.byXY != null ? new double[]{n.byXY[0] * p, n.byXY[1] * p}
                        : new double[]{(n.toXY[0] - b.x) * p, (n.toXY[1] - b.y) * p};
                s.moveX += at[0];
                s.moveY += at[1];
            }
            default -> {
            }
        }
    }

    private static double animated(Node n, double p, State s, Bounds b) {
        if (n.keys.isEmpty()) {
            double current = get(s, n.attribute);
            double from = n.from != null ? Formula.eval(n.from, b, p) : current;
            double to = n.to != null ? Formula.eval(n.to, b, p) : n.by != null ? from + Formula.eval(n.by, b, p) : from;
            return from + (to - from) * p;
        }
        Key before = n.keys.getFirst();
        Key after = n.keys.getLast();
        for (Key k : n.keys) {
            // at the very end the last stretch (and its formula) still counts
            if (k.time <= p && (k != n.keys.getLast() || n.keys.size() == 1 || n.discrete)) {
                before = k;
            } else {
                after = k;
                break;
            }
        }
        double v = Formula.eval(before.value, b, p);
        if (!n.discrete && after.time > before.time) {
            double part = Math.clamp((p - before.time) / (after.time - before.time), 0, 1);
            v += (Formula.eval(after.value, b, p) - v) * part;
        }
        // a formula shapes the value between two points: "$" is the plain value there
        return before.formula != null && !before.formula.isBlank() ? Formula.eval(before.formula, b, v) : v;
    }

    private static double get(State s, String attribute) {
        return switch (attribute) {
            case "ppt_x" -> s.x;
            case "ppt_y" -> s.y;
            case "ppt_w" -> s.w;
            case "ppt_h" -> s.h;
            case "r", "ppt_r", "style.rotation" -> s.rotation;
            case "style.opacity" -> s.opacity;
            default -> 0;
        };
    }

    private static void set(State s, String attribute, double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) {
            return;
        }
        switch (attribute) {
            case "ppt_x" -> s.x = v;
            case "ppt_y" -> s.y = v;
            case "ppt_w" -> s.w = v;
            case "ppt_h" -> s.h = v;
            case "r", "ppt_r", "style.rotation" -> s.rotation = v;
            case "style.opacity" -> s.opacity = Math.clamp(v, 0, 1);
            default -> {
                // fonts, colors: not animated
            }
        }
    }
}
