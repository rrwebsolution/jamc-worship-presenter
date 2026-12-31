package com.jamc.worship.presentation.anim;

import org.w3c.dom.Element;

import java.util.List;

/**
 * The transition PowerPoint plays when a slide comes in, as the nearest one of LiveCat's own.
 *
 * @param name a {@code Transition} name
 */
public record SlideTransition(String name, int ms) {

    /** Null when the slide has none (LiveCat's own transition is used then). */
    static SlideTransition of(Element slide) {
        List<Element> all = Xml.descendants(slide, "transition");
        if (all.isEmpty()) {
            return null;
        }
        Element t = all.getFirst(); // inside an AlternateContent the first one is the newest PowerPoint's
        Element kind = Xml.children(t).stream().filter(e -> !List.of("sndAc", "extLst").contains(Xml.name(e))).findFirst().orElse(null);
        if (kind == null) {
            return null;
        }
        int ms = switch (t.getAttribute("spd")) {
            case "slow" -> 1000;
            case "med" -> 750;
            default -> 500;
        };
        for (int i = 0; i < t.getAttributes().getLength(); i++) {
            if ("dur".equals(Xml.name(t.getAttributes().item(i)))) { // p14:dur, the exact time
                ms = (int) SlideTiming.number(t.getAttributes().item(i).getNodeValue(), ms);
            }
        }
        String side = switch (kind.getAttribute("dir")) {
            case "r", "ru", "rd" -> "RIGHT";
            case "u" -> "UP";
            case "d" -> "DOWN";
            default -> "LEFT";
        };
        String name = switch (Xml.name(kind)) {
            case "cut" -> "CUT";
            case "fade" -> "1".equals(kind.getAttribute("thruBlk")) || "true".equals(kind.getAttribute("thruBlk")) ? "FADE" : "CROSSFADE";
            case "wipe" -> "WIPE_" + side;
            case "push", "cover", "pull", "pan" -> "SLIDE_" + side;
            case "circle" -> "CIRCLE";
            case "zoom", "newsflash", "warp", "flythrough" -> "ZOOM";
            default -> "CROSSFADE";
        };
        return new SlideTransition(name, Math.clamp(ms, 0, 5000));
    }
}
