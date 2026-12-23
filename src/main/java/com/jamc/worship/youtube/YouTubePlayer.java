package com.jamc.worship.youtube;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jamc.worship.media.MediaFrames;
import com.jamc.worship.media.VideoPlayback;
import org.cef.CefClient;
import org.cef.CefSettings;
import org.cef.browser.CefBrowser;
import org.cef.browser.CefPaintEvent;
import org.cef.browser.HeadlessBrowser;
import org.cef.handler.CefDisplayHandlerAdapter;
import org.cef.handler.CefLifeSpanHandlerAdapter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.SwingUtilities;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Plays a YouTube video in YouTube's official embedded player (off-screen Chromium, see
 * {@link YouTubeEngine}) and offers its pictures like a VLC player does, so Media Preview, the main
 * Preview, Program, the projector and the stream all draw the same frames.
 *
 * <p>Play, pause, seek, volume and mute go through the YouTube IFrame Player API; only what that
 * player supports is available (no audio device choice: YouTube's sound goes to the Windows default
 * output). The first use may wait for the engine to install; until then {@link #currentFrame()} is null.
 */
public final class YouTubePlayer implements VideoPlayback {

    private static final Logger log = LoggerFactory.getLogger(YouTubePlayer.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final int width;
    private final int height;
    private final List<Runnable> stateListeners = new CopyOnWriteArrayList<>();
    private final List<Runnable> finishedListeners = new CopyOnWriteArrayList<>();
    private CefClient client;
    private HeadlessBrowser browser;
    private volatile BufferedImage front;
    private BufferedImage back;
    private volatile String mrl;
    private volatile String videoId;
    private volatile boolean loop;
    private volatile boolean muted;
    private volatile int volume = 100;
    private volatile boolean released;
    private volatile String error;
    // last state reported by the page
    private volatile int ytState = -1;
    private volatile long timeMs;
    private volatile long lengthMs = -1;
    /** Play / pause asked for but not yet confirmed by the page (keeps the PLAY button honest meanwhile). */
    private volatile Boolean wantPlaying;
    /** Whether YouTube's own player is muted right now (null until it reports). */
    private volatile Boolean pageMuted;
    /** The last play / pause / stop asked for (kept after the page confirms it). */
    private volatile boolean intendPlaying;
    /** Playing YouTube's Mix after the first video (UP NEXT); the video changes as YouTube moves on. */
    private volatile boolean upNext;
    /** The video really playing now, as the page reports it (changes during UP NEXT). */
    private volatile String nowId;
    private volatile String nowTitle;
    private volatile String nowChannel;
    /** Commands sent before the page could take them (EDT only); run once the page says "boot". */
    private final List<String> pendingJs = new ArrayList<>();
    /** The current page defined window.jamc (EDT only). Commands sent earlier were lost: "jamc is not defined". */
    private boolean pageBooted;
    /** YouTube's player inside the page is ready (iframe_api loaded). */
    private volatile boolean pageReady;
    /** Which page the messages belong to: a reload makes the old page's late messages stale. */
    private volatile int generation;
    /** Automatic reloads since the video last played (shared by errors, stalls and page crashes). */
    private int recoveries;
    private javax.swing.Timer watchdog;
    private long stallSince;
    private long lastTimeSeen = -1;
    private volatile long lastPaintAt;
    private long pageCreatedAt;

    public YouTubePlayer() {
        this(1280, 720);
    }

    /** @param width,height the size of the delivered frames */
    public YouTubePlayer(int width, int height) {
        this.width = width;
        this.height = height;
    }

    @Override
    public void play(String path, boolean loop, boolean muted, String... options) {
        load(path, true, loop, muted);
    }

    @Override
    public void cue(String path, boolean loop) {
        load(path, false, loop, muted);
    }

    private void load(String path, boolean autoplay, boolean loop, boolean muted) {
        String id = YouTubeRef.id(path);
        if (released || id == null) {
            return;
        }
        this.mrl = path;
        this.videoId = id;
        this.loop = loop;
        this.muted = muted;
        this.error = null;
        this.timeMs = 0;
        this.lengthMs = -1;
        this.ytState = -1;
        this.wantPlaying = autoplay;
        this.intendPlaying = autoplay;
        this.upNext = false;
        this.nowId = id;
        fireState();
        YouTubeEngine.get().whenReady(() -> {
            if (released || !id.equals(videoId)) {
                return;
            }
            recoveries = 0;
            stallSince = 0;
            if (browser == null) {
                createBrowser(id, autoplay, 0);
            } else {
                js("jamc.loop(" + loop + ");jamc.mute(" + muted + ");jamc.load('" + id + "'," + autoplay + ")");
            }
        });
    }

    /** On the event thread, with the engine ready. */
    private void createBrowser(String id, boolean autoplay, int startSeconds) {
        int gen = ++generation;
        pageBooted = false;
        pageReady = false;
        pageCreatedAt = System.currentTimeMillis();
        lastPaintAt = 0;
        startWatchdog();
        try {
            YouTubeEngine engine = YouTubeEngine.get();
            client = engine.newClient(() -> SwingUtilities.invokeLater(() -> {
                if (gen == generation && !released) {
                    recoverOrFail("the player page stopped", "The YouTube player stopped. Press PLAY to try again.");
                }
            }));
            client.addDisplayHandler(new CefDisplayHandlerAdapter() {
                @Override
                public boolean onConsoleMessage(CefBrowser b, CefSettings.LogSeverity level, String message, String source, int line) {
                    if (gen != generation) {
                        return true; // a page that was reloaded or closed
                    }
                    if (message != null && message.startsWith("JAMC:")) {
                        if (log.isTraceEnabled() && !message.contains("\"tick\"")) {
                            log.trace("page {}", message);
                        }
                        onMessage(message.substring(5), gen);
                    } else if (log.isDebugEnabled()) {
                        log.debug("YouTube page console ({}): {} [{}:{}]", level, message, source, line);
                    }
                    return true;
                }
            });
            client.addLifeSpanHandler(new CefLifeSpanHandlerAdapter() {
                @Override
                public boolean onBeforePopup(CefBrowser b, org.cef.browser.CefFrame frame, String url, String name) {
                    return true; // a click can never open YouTube pages or ads in new windows
                }
            });
            browser = new HeadlessBrowser(client, engine.playerUrl(id, autoplay, muted, loop, Math.min(100, volume), startSeconds),
                    width, height);
            browser.addOnPaintListener(this::onPaint);
            browser.createImmediately();
            browser.setWindowlessFrameRate(30);
        } catch (RuntimeException e) {
            error = "The YouTube player could not start: " + e.getMessage();
            log.warn("Could not create the YouTube browser for {}", id, e);
            fireState();
        }
    }

    // ------------------------------------------------------------------ frames and state from the page

    /** CEF paint callback: the buffer is only valid during this call, so copy it now. */
    private void onPaint(CefPaintEvent e) {
        if (released) {
            return;
        }
        int w = e.getWidth();
        int h = e.getHeight();
        BufferedImage img = back;
        if (img == null || img.getWidth() != w || img.getHeight() != h) {
            img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        }
        int[] px = ((DataBufferInt) img.getRaster().getDataBuffer()).getData();
        ByteBuffer buf = e.getRenderedFrame();
        // BGRA bytes = little-endian 0xAARRGGBB ints; TYPE_INT_RGB ignores the alpha byte
        buf.duplicate().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(0, px, 0, Math.min(px.length, buf.capacity() / 4));
        back = front;
        front = img;
        lastPaintAt = System.currentTimeMillis();
        MediaFrames.frameArrived();
    }

    private void onMessage(String json, int gen) {
        try {
            JsonNode n = JSON.readTree(json);
            String ev = n.path("e").asText();
            if (ev.equals("boot")) {
                // the page can take commands now: send what was asked while it was loading
                SwingUtilities.invokeLater(() -> {
                    if (gen == generation && !released) {
                        pageBooted = true;
                        List<String> run = new ArrayList<>(pendingJs);
                        pendingJs.clear();
                        run.forEach(this::js);
                    }
                });
                return;
            }
            if (n.has("t")) {
                timeMs = Math.round(n.path("t").asDouble() * 1000);
            }
            if (n.has("d") && n.path("d").asDouble() > 0) {
                lengthMs = Math.round(n.path("d").asDouble() * 1000);
            }
            if (n.has("m")) {
                pageMuted = n.path("m").asBoolean();
            }
            int before = ytState;
            if (n.has("s")) {
                ytState = n.path("s").asInt();
            }
            String vid = n.path("vid").asText("");
            boolean moved = !vid.isEmpty() && !vid.equals(nowId);
            if (!vid.isEmpty()) {
                nowId = vid;
                nowTitle = n.path("ti").asText("");
                nowChannel = n.path("au").asText("");
            }
            if (moved) {
                lengthMs = -1; // the next video's length comes with its next report
                fireState();
            }
            switch (ev) {
                case "error" -> {
                    int code = n.path("code").asInt();
                    log.warn("YouTube player error {} for {}", code, nowId);
                    if (retryable(code) && !upNext) {
                        // YouTube's errors are often passing ("An error occurred, please try again later"): a fresh
                        // page usually plays it; the error shows only when that keeps failing
                        SwingUtilities.invokeLater(() -> {
                            if (gen == generation && !released) {
                                recoverOrFail("YouTube error " + code, errorText(code), code == 101 || code == 150 ? 1 : MAX_RECOVERIES);
                            }
                        });
                    } else {
                        error = errorText(code);
                        fireState();
                    }
                }
                case "state" -> {
                    if (ytState == 1 || ytState == 2 || ytState == 0) {
                        wantPlaying = null; // the page confirmed play / pause / end
                    }
                    fireState();
                    if (ytState == 0) {
                        SwingUtilities.invokeLater(() -> finishedListeners.forEach(Runnable::run));
                    }
                }
                case "ready" -> {
                    pageReady = true;
                    fireState();
                }
                default -> {
                    if (before != ytState) {
                        fireState();
                    }
                }
            }
        } catch (Exception e) {
            log.debug("Unreadable YouTube player message {}", json, e);
        }
    }

    // ------------------------------------------------------------------ recovery

    /** Automatic reloads before an error is shown (reset once the video plays). */
    private static final int MAX_RECOVERIES = 2;
    /** Playing was asked for but the video has not moved for this long: reload it. */
    private static final long STALL_MS = 20_000;
    /** YouTube's player never came up in the page (its script did not load): reload it. */
    private static final long NOT_READY_MS = 15_000;

    /** A wrong id (2) or a removed / private video (100) never plays; anything else may on a fresh page. */
    static boolean retryable(int code) {
        return code != 2 && code != 100;
    }

    private void recoverOrFail(String reason, String failText) {
        recoverOrFail(reason, failText, MAX_RECOVERIES);
    }

    /** On the event thread: reload the page where the video was, or show {@code failText} after {@code max} reloads. */
    private void recoverOrFail(String reason, String failText, int max) {
        if (recoveries < max) {
            recover(reason);
        } else {
            log.warn("YouTube player: {} for {} again after {} reload(s); giving up", reason, nowId, recoveries);
            error = failText;
            wantPlaying = null;
            fireState();
        }
    }

    /** On the event thread: a fresh player page for the current video, at its current time, playing if it was. */
    private void recover(String reason) {
        String id = nowId != null ? nowId : videoId;
        if (released || id == null) {
            return;
        }
        recoveries++;
        int start = (int) (timeMs / 1000);
        log.info("YouTube player: {} for {}; reloading it at {} s (try {})", reason, id, start, recoveries);
        closeBrowser();
        error = null;
        ytState = -1;
        stallSince = 0;
        lastTimeSeen = -1;
        wantPlaying = intendPlaying ? Boolean.TRUE : null;
        upNext = false;
        fireState();
        boolean play = intendPlaying;
        YouTubeEngine.get().whenReady(() -> {
            if (!released && browser == null) {
                createBrowser(id, play, start);
            }
        });
    }

    private void startWatchdog() {
        if (watchdog == null) {
            watchdog = new javax.swing.Timer(1000, e -> checkStall());
            watchdog.start();
        }
    }

    /**
     * Once a second: playing was asked for, but the video does not move (a PLAY the page missed, a buffer that never
     * fills, YouTube's player that never loaded) → reload it, like pressing PLAY again on youtube.com.
     */
    private void checkStall() {
        if (released || browser == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (!pageReady) {
            if (error == null && now - pageCreatedAt > NOT_READY_MS) {
                recoverOrFail("YouTube's player did not load", "YouTube's player did not load. Check the internet connection and press PLAY.");
            }
            return;
        }
        long t = timeMs;
        boolean moving = ytState == 1 && (t != lastTimeSeen || now - lastPaintAt < 1500); // video moves, or an ad plays
        lastTimeSeen = t;
        if (error != null || !intendPlaying || ytState == 0 || moving) {
            stallSince = 0;
            if (moving && t > 0) {
                recoveries = 0; // it plays: a later problem may be recovered again
            }
            return;
        }
        if (stallSince == 0) {
            stallSince = now;
        } else if (now - stallSince > STALL_MS) {
            recoverOrFail("the video did not move for " + STALL_MS / 1000 + " s",
                    "The YouTube video does not play. Check the internet connection and press PLAY.");
        }
    }

    /** On the event thread: closes the current page (the player stays usable). */
    private void closeBrowser() {
        generation++;
        pageBooted = false;
        pageReady = false;
        pendingJs.clear();
        try {
            if (browser != null) {
                browser.close(true);
            }
            if (client != null) {
                client.dispose();
            }
        } catch (RuntimeException e) {
            log.debug("Error closing the YouTube player", e);
        }
        browser = null;
        client = null;
    }

    static String errorText(int code) {
        return switch (code) {
            case 2 -> "YouTube does not recognise this video id.";
            case 5 -> "YouTube's player could not play this video here.";
            case 100 -> "This YouTube video was removed or made private.";
            case 101, 150 -> "The owner of this YouTube video does not allow it to be played outside YouTube.";
            case 152, 153 -> "YouTube refused the player's setup (error " + code + "). Restart the app and try again.";
            default -> "The YouTube video could not be played (error " + code + ").";
        };
    }

    /** Why the video does not play, or null. */
    public String errorMessage() {
        return error;
    }

    /** YouTube's own mute state as last reported by the page (null = not known yet). */
    public Boolean pageMuted() {
        return pageMuted;
    }

    public String videoId() {
        return videoId;
    }

    /**
     * UP NEXT, like youtube.com: continues with YouTube's own Mix for the video that was played (from the video after
     * it); YouTube then moves on by itself. Videos that may not play outside YouTube are skipped.
     */
    public void playUpNext() {
        String seed = nowId != null ? nowId : videoId;
        if (seed == null || released) {
            return;
        }
        upNext = true;
        wantPlaying = true;
        intendPlaying = true;
        js("jamc.upNext('" + seed.replaceAll("[^A-Za-z0-9_-]", "") + "')");
        fireState();
    }

    /** True while UP NEXT plays YouTube's Mix (YouTube chooses each next video). */
    public boolean isUpNext() {
        return upNext;
    }

    /** The video playing now (it changes during UP NEXT): id, title and channel as YouTube reports them. */
    public String nowPlayingId() {
        return nowId;
    }

    public String nowPlayingTitle() {
        return nowTitle;
    }

    public String nowPlayingChannel() {
        return nowChannel;
    }

    // ------------------------------------------------------------------ controls

    private void js(String code) {
        if (released) {
            return;
        }
        Runnable run = () -> {
            if (released) {
                return;
            }
            if (browser == null || !pageBooted) {
                // the page is still loading (or not made yet): window.jamc does not exist, the command would be lost
                if (pendingJs.size() < 64) {
                    pendingJs.add(code);
                }
                return;
            }
            browser.executeJavaScript(code, "jamc", 0);
        };
        if (SwingUtilities.isEventDispatchThread()) {
            run.run();
        } else {
            SwingUtilities.invokeLater(run);
        }
    }

    @Override
    public void playOrResume() {
        if (mrl == null) {
            return;
        }
        wantPlaying = true;
        intendPlaying = true;
        if (error != null && !upNext) {
            // PLAY after an error tries again on a fresh page (it used to stay stuck on the error)
            SwingUtilities.invokeLater(() -> {
                if (error != null && !released) {
                    recoveries = 0;
                    recover("PLAY after an error");
                }
            });
        } else {
            js("jamc.play()");
        }
        fireState();
    }

    @Override
    public void pause() {
        wantPlaying = false;
        intendPlaying = false;
        js("jamc.pause()");
        fireState();
    }

    @Override
    public void stop() {
        wantPlaying = false;
        intendPlaying = false;
        timeMs = 0;
        js("jamc.stop()");
        fireState();
    }

    @Override
    public void seek(float position) {
        if (lengthMs > 0) {
            seekTime((long) (Math.clamp(position, 0f, 1f) * lengthMs));
        }
    }

    @Override
    public void seekTime(long ms) {
        timeMs = Math.max(0, ms);
        js("jamc.seek(" + (Math.max(0, ms) / 1000.0) + ")");
    }

    @Override
    public void setVolume(int volume) {
        this.volume = Math.clamp(volume, 0, 200);
        js("jamc.volume(" + Math.min(100, this.volume) + ")"); // YouTube's player stops at 100 %
    }

    @Override
    public int volume() {
        return volume;
    }

    @Override
    public void setMuted(boolean muted) {
        this.muted = muted;
        js("jamc.mute(" + muted + ")");
    }

    @Override
    public boolean isMuted() {
        return muted;
    }

    @Override
    public void setLoop(boolean loop) {
        this.loop = loop;
        js("jamc.loop(" + loop + ")");
    }

    @Override
    public boolean isLoop() {
        return loop;
    }

    @Override
    public boolean isPlaying() {
        Boolean want = wantPlaying;
        if (want != null) {
            return want;
        }
        // buffering counts only when playing was asked for: seeking a paused or stopped video also buffers
        return ytState == 1 || (ytState == 3 && intendPlaying);
    }

    @Override
    public long time() {
        return timeMs;
    }

    @Override
    public long length() {
        return lengthMs;
    }

    @Override
    public boolean hasMedia() {
        return mrl != null;
    }

    @Override
    public String mrl() {
        return mrl;
    }

    @Override
    public BufferedImage currentFrame() {
        return front;
    }

    @Override
    public boolean hasError() {
        return error != null;
    }

    /** YouTube's sound always goes to the Windows default output device. */
    @Override
    public void setOutputDevice(String deviceId) {
    }

    @Override
    public void addStateListener(Runnable listener) {
        stateListeners.add(listener);
    }

    @Override
    public void addFinishedListener(Runnable listener) {
        finishedListeners.add(listener);
    }

    @Override
    public void release() {
        if (released) {
            return;
        }
        released = true;
        Runnable close = () -> {
            if (watchdog != null) {
                watchdog.stop();
                watchdog = null;
            }
            closeBrowser();
        };
        if (SwingUtilities.isEventDispatchThread()) {
            close.run();
        } else {
            SwingUtilities.invokeLater(close);
        }
        front = null;
        back = null;
    }

    private void fireState() {
        SwingUtilities.invokeLater(() -> stateListeners.forEach(Runnable::run));
    }
}
