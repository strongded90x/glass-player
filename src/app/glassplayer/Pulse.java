package app.glassplayer;

import android.content.Context;
import android.view.Choreographer;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * One frame loop for the whole UI. It samples the analysed envelope at the play head (for the
 * EQ bars and the waveform), eases the cover palette on track change, and invalidates only what
 * actually changes: "live" views while music plays, "palette" views while colours are easing.
 * When paused with a settled palette nothing is redrawn at all.
 */
final class Pulse implements Choreographer.FrameCallback {
    private static Pulse inst;
    static Pulse get(Context c) { if (inst == null) inst = new Pulse(c.getApplicationContext()); return inst; }

    private final Context ctx;
    private final List<View> views = new ArrayList<>();          // live: redrawn while playing
    private final List<View> paletteViews = new ArrayList<>();   // redrawn while colours ease
    private boolean wasPlaying, paletteMoving;
    private boolean running;
    private long lastNs, lastInvalidateNs;
    private Analyzer.Envelope env;

    /** Smoothed music features, 0..1. */
    float level, bass, kick, beat;
    /** Seconds since start (for shaders), and current eased palette (4 accents + base). */
    float time;
    final int[] palette = Art.DEFAULT_PALETTE.clone();
    private final int[] target = Art.DEFAULT_PALETTE.clone();
    long position;
    boolean playing;

    private boolean kick1;

    private Pulse(Context c) {
        ctx = c;
        // track / play-state / seek changes must redraw live views once even while paused
        Engine.get(c).addListener(new Engine.Listener() {
            @Override public void onTrackChanged(Library.Track t) { kick1 = true; }
            @Override public void onStateChanged() { kick1 = true; }
        });
    }

    interface Frame { void onFrame(); }
    private final List<Frame> frames = new ArrayList<>();

    void attach(View v) {
        if (!views.contains(v)) views.add(v);
        // Ambient animation only needs 60 Hz: lets adaptive-refresh displays drop from 120 Hz.
        try { v.setRequestedFrameRate(60f); } catch (Throwable ignored) { }
    }
    void detach(View v) { views.remove(v); paletteViews.remove(v); }
    void attachPalette(View v) { if (!paletteViews.contains(v)) paletteViews.add(v); }
    void addFrame(Frame f) { if (!frames.contains(f)) frames.add(f); }
    void removeFrame(Frame f) { frames.remove(f); }

    void setPalette(int[] p) { System.arraycopy(p, 0, target, 0, Math.min(p.length, target.length)); paletteMoving = true; }

    Analyzer.Envelope envelope() { return env; }

    private final java.util.Set<Object> owners = new java.util.HashSet<>();

    /** Reference-counted by owner: a new activity instance may start before the old one stops. */
    void start(Object owner) {
        owners.add(owner);
        if (running) return;
        running = true; lastNs = 0;
        Choreographer.getInstance().postFrameCallback(this);
    }

    void stop(Object owner) {
        owners.remove(owner);
        if (!owners.isEmpty()) return;
        running = false;
        Choreographer.getInstance().removeFrameCallback(this);
    }

    @Override public void doFrame(long ns) {
        if (!running) return;
        float dt = lastNs == 0 ? 1 / 60f : Math.min(0.1f, (ns - lastNs) / 1e9f);
        lastNs = ns;
        time += dt;
        if (time > 3600) time -= 3600;

        Engine e = Engine.get(ctx);
        Library.Track t = e.current();
        if (t == null) env = null;
        else if (env == null || env.trackId != t.id) env = Analyzer.get(ctx, t);
        playing = e.isPlaying();
        position = e.position();

        float tl = -1, tb = -1, tk = -1;
        if (env != null && playing) { tl = env.level(position); tb = env.bass(position); tk = env.kick(position); }
        if (tl < 0) {
            if (playing) { // not analysed yet: gentle synthetic breathing
                tl = 0.45f + 0.12f * (float) Math.sin(time * 2.2);
                tb = 0.35f + 0.25f * (float) Math.max(0, Math.sin(time * 3.6));
                tk = 0;
            } else { tl = 0; tb = 0; tk = 0; }
        }
        level = approach(level, tl, tl > level ? 18f : 4f, dt);
        bass = approach(bass, tb, tb > bass ? 26f : 6f, dt);
        float k = tk > 0.5f ? tk : 0;
        kick = Math.max(kick * (float) Math.pow(0.02, dt), k);   // fast decay (~250 ms)
        beat = approach(beat, kick, 20f, dt);

        boolean colours = paletteMoving;
        if (paletteMoving) {
            float pt = 1f - (float) Math.exp(-dt * 5.0);
            boolean done = true;
            for (int i = 0; i < palette.length; i++) {
                int a = palette[i], b = target[i];
                if (Math.abs(((a >> 16) & 255) - ((b >> 16) & 255)) <= 2 && Math.abs(((a >> 8) & 255) - ((b >> 8) & 255)) <= 2
                    && Math.abs((a & 255) - (b & 255)) <= 2) palette[i] = b;
                else { palette[i] = step(a, b, pt); done = false; }
            }
            if (done) paletteMoving = false;   // one more frame below draws the final colours
        }

        // Capped at ~60 fps even on 120 Hz panels; touch scrolling and animators keep the full rate.
        if (ns - lastInvalidateNs >= 15_000_000L) {
            lastInvalidateNs = ns;
            for (int i = 0; i < frames.size(); i++) frames.get(i).onFrame();
            boolean live = playing || wasPlaying != playing || kick1;
            kick1 = false;
            wasPlaying = playing;
            if (live || colours) for (int i = 0; i < views.size(); i++) views.get(i).invalidate();
            if (colours) for (int i = 0; i < paletteViews.size(); i++) paletteViews.get(i).invalidate();
        }
        Choreographer.getInstance().postFrameCallback(this);
    }

    /** Moves each channel towards the target by a fraction, but always at least by 1 (no stalls). */
    private static int step(int a, int b, float t) {
        int out = 0xFF000000;
        for (int sh = 16; sh >= 0; sh -= 8) {
            int x = (a >> sh) & 255, y = (b >> sh) & 255;
            int d = y - x, mv = Math.round(d * t);
            if (mv == 0 && d != 0) mv = d > 0 ? 1 : -1;
            out |= (x + mv) << sh;
        }
        return out;
    }

    private static float approach(float cur, float tgt, float speed, float dt) {
        return cur + (tgt - cur) * (1f - (float) Math.exp(-speed * dt));
    }
}
