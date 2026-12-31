package com.jamc.worship.presentation.anim;

import com.jamc.worship.media.MediaFrames;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.Timer;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * An animated slide being shown: which click it is at and how far the movement is. Preview and Program share it, so
 * they always show the same moment. Swing thread.
 */
public final class AnimationRun {

    private static final Logger log = LoggerFactory.getLogger(AnimationRun.class);
    private static final int WIDTH = 1920;
    private static final int HEIGHT = 1080;
    /** Decoded slides kept: the live one, the next ones and a few to go back to. */
    private static final int KEPT = 5;
    private static final Map<Path, CompletableFuture<SlideAnimation>> LOADED = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Path, CompletableFuture<SlideAnimation>> eldest) {
            return size() > KEPT;
        }
    };

    private final Path file;
    private final Timer ticker = new Timer(16, e -> tick());
    private int step;
    /** When each step began (nanoTime); index = step. */
    private long[] began = {System.nanoTime()};
    private BufferedImage frame;
    private long frameAt;
    private boolean settled;

    public AnimationRun(Path file) {
        this.file = file;
    }

    /** Loads the slide's pictures in the background, so it is ready when it goes live. */
    public void preload() {
        loading();
    }

    private CompletableFuture<SlideAnimation> loading() {
        synchronized (LOADED) {
            return LOADED.computeIfAbsent(file, f -> CompletableFuture.supplyAsync(() -> {
                try {
                    return SlideAnimation.load(f);
                } catch (Exception | OutOfMemoryError e) {
                    log.warn("Animation of {} could not be opened; the still slide is shown", f, e);
                    return null;
                }
            }));
        }
    }

    /** Null when it cannot be read: the still slide is shown then. */
    private SlideAnimation animation() {
        try {
            return loading().get(3, TimeUnit.SECONDS); // normally preloaded: no waiting
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            log.warn("Animation of {} is not ready", file, e);
            return null;
        }
    }

    /** The slide goes live: back to its start. What plays by itself begins after {@code delayMs} (the transition). */
    public void restart(int delayMs) {
        step = 0;
        began = new long[]{System.nanoTime() + delayMs * 1_000_000L};
        moved();
    }

    /** Next: the slide's next click. False when there is none left, so Next goes to the next slide. */
    public boolean next() {
        SlideAnimation a = animation();
        if (a == null || step >= a.timing().clicks()) {
            return false;
        }
        step++;
        began = java.util.Arrays.copyOf(began, step + 1);
        began[step] = System.nanoTime();
        moved();
        return true;
    }

    /** Previous: as before the last click. False when the slide is at its start. */
    public boolean previous() {
        if (step == 0) {
            return false;
        }
        step--;
        began = java.util.Arrays.copyOf(began, step + 1);
        finish();
        return true;
    }

    /** Everything already played, as when going back to this slide. */
    public void toEnd() {
        SlideAnimation a = animation();
        if (a != null) {
            step = a.timing().clicks();
            began = new long[step + 1];
            finish();
        }
    }

    private void finish() {
        java.util.Arrays.fill(began, System.nanoTime() - TimeUnit.HOURS.toNanos(1));
        moved();
    }

    public int step() {
        return step;
    }

    public int clicks() {
        SlideAnimation a = animation();
        return a == null ? 0 : a.timing().clicks();
    }

    private void moved() {
        settled = false;
        frameAt = 0;
        ticker.start();
        MediaFrames.frameArrived();
    }

    private void tick() {
        if (settled) {
            ticker.stop();
        }
        MediaFrames.frameArrived(); // also once after the last movement
        SlideAnimation a = animation();
        if (a == null) {
            ticker.stop();
        } else if (!moving(a)) {
            settled = true;
        }
    }

    private boolean moving(SlideAnimation a) {
        long now = System.nanoTime();
        for (int i = 0; i <= step; i++) {
            if (a.timing().endless(i) || (i == step && (now - began[i]) / 1e6 < a.timing().duration(i))) {
                return true;
            }
        }
        return false;
    }

    /** The slide as it is now (1920 x 1080), or null when only the still picture can be shown. */
    public BufferedImage frame() {
        SlideAnimation a = animation();
        if (a == null) {
            return null;
        }
        long now = System.nanoTime();
        if (frame != null && frameAt != 0 && ((settled && frameAt > settledFrom(a)) || now - frameAt < 8_000_000L)) {
            return frame;
        }
        if (frame == null) {
            frame = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        }
        double[] elapsed = new double[step + 1];
        for (int i = 0; i <= step; i++) {
            elapsed[i] = (now - began[i]) / 1e6;
        }
        Graphics2D g = frame.createGraphics();
        try {
            a.paint(g, WIDTH, HEIGHT, step, elapsed);
        } finally {
            g.dispose();
        }
        frameAt = now;
        return frame;
    }

    /** When the movement was over: a picture made after that stays right. */
    private long settledFrom(SlideAnimation a) {
        return began[step] + (long) (a.timing().duration(step) * 1e6);
    }
}
