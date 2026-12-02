package app.glassplayer;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.audiofx.DynamicsProcessing;
import android.media.audiofx.Equalizer;
import android.util.Log;

import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 10-band graphic equalizer + bass shelf + preamp on our fixed audio session.
 * Uses DynamicsProcessing (pre-EQ + limiter, so boosts never clip); falls back to the classic
 * android.media.audiofx.Equalizer (its bands are sampled from the same curve) if unavailable.
 */
final class AudioFx {
    static final int BANDS = 10;
    static final float[] FREQ = {31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000};
    static final String[] LABEL = {"31", "62", "125", "250", "500", "1к", "2к", "4к", "8к", "16к"};
    static final float MAX_DB = 12f;
    /** Upper edge of each band for DynamicsProcessing (geometric midpoints between centres). */
    private static final float[] CUTOFF = {44, 88, 177, 354, 707, 1414, 2828, 5657, 11314, 20000};
    /** How much each band follows the "bass" macro (dB at 100%). */
    private static final float[] SHELF = {8f, 7f, 4.5f, 1.5f, 0.3f, 0, 0, 0, 0, 0};

    static final String[] PRESET_NAMES = {"Обычный", "Бас", "Рок", "Поп", "Электроника", "Хип-хоп", "Джаз",
        "Классика", "Вокал", "Акустика", "Высокие"};
    static final float[][] PRESETS = {
        {0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
        {6, 5.5f, 4.5f, 2.5f, 0.5f, 0, 0, 0, 0, 0},
        {4.5f, 3.5f, 2, 0.5f, -1, -0.5f, 1, 2.5f, 3.5f, 4},
        {-1, 0, 1.5f, 3, 3.5f, 2.5f, 1, 0, -0.5f, -1},
        {5, 4, 1.5f, 0, -1.5f, 1, 0.5f, 1.5f, 4, 5},
        {5.5f, 5, 2, 2.5f, -1, -1, 1, -0.5f, 1.5f, 2.5f},
        {3, 2, 1, 1.5f, -1, -1, 0, 1, 2, 3},
        {4, 3, 2, 1, -1, -1, 0, 2, 3, 4},
        {-2, -2, -1, 1, 3.5f, 4, 3.5f, 2, 0, -1},
        {3, 2.5f, 2, 1, 1.5f, 1.5f, 2.5f, 3, 2.5f, 1.5f},
        {0, 0, 0, 0, 0, 1, 2.5f, 4, 5, 6},
    };

    interface Listener { void onFxChanged(); }

    private static AudioFx inst;
    static synchronized AudioFx get(Context c) { if (inst == null) inst = new AudioFx(c.getApplicationContext()); return inst; }

    private final SharedPreferences prefs;
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private boolean enabled;
    private final float[] gains = new float[BANDS];
    private float bass, preamp;
    private int preset;           // -1 = custom
    private DynamicsProcessing dp;
    private Equalizer legacy;
    private int session;
    private String backend = "нет";

    private AudioFx(Context c) {
        prefs = c.getSharedPreferences("eq", Context.MODE_PRIVATE);
        enabled = prefs.getBoolean("enabled", false);
        preset = prefs.getInt("preset", 0);
        bass = prefs.getFloat("bass", 0f);
        preamp = prefs.getFloat("preamp", 0f);
        String g = prefs.getString("gains", null);
        if (g != null) {
            String[] p = g.split(",");
            for (int i = 0; i < BANDS && i < p.length; i++) try { gains[i] = Float.parseFloat(p[i]); } catch (Exception ignored) { }
        }
    }

    // ---- state ---------------------------------------------------------------------------------

    boolean isEnabled() { return enabled; }
    float gain(int band) { return gains[band]; }
    float effective(int band) { return Ui.clamp(gains[band] + bass * SHELF[band], -MAX_DB, MAX_DB); }
    float bass() { return bass; }
    float preamp() { return preamp; }
    int preset() { return preset; }
    String presetName() { return preset >= 0 ? PRESET_NAMES[preset] : "Свой"; }
    String backend() { return backend; }

    void addListener(Listener l) { listeners.addIfAbsent(l); }
    void removeListener(Listener l) { listeners.remove(l); }

    void setEnabled(boolean on) { enabled = on; commit(); }

    void setPreset(int i) {
        preset = i;
        System.arraycopy(PRESETS[i], 0, gains, 0, BANDS);
        commit();
    }

    /** Sets the band so that the effective (with bass shelf) gain equals {@code db}. */
    void setEffective(int band, float db) {
        gains[band] = Ui.clamp(db - bass * SHELF[band], -MAX_DB, MAX_DB);
        preset = matchPreset();
        if (!enabled) enabled = true;
        commit();
    }

    void setBass(float b) { bass = Ui.clamp(b, 0, 1); if (!enabled && b > 0) enabled = true; commit(); }
    void setPreamp(float db) { preamp = Ui.clamp(db, -6, 6); commit(); }

    void reset() {
        java.util.Arrays.fill(gains, 0); bass = 0; preamp = 0; preset = 0;
        commit();
    }

    private int matchPreset() {
        outer:
        for (int p = 0; p < PRESETS.length; p++) {
            for (int i = 0; i < BANDS; i++) if (Math.abs(PRESETS[p][i] - gains[i]) > 0.01f) continue outer;
            return p;
        }
        return -1;
    }

    private void commit() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < BANDS; i++) { if (i > 0) sb.append(','); sb.append(String.format(Locale.ROOT, "%.2f", gains[i])); }
        prefs.edit().putBoolean("enabled", enabled).putInt("preset", preset).putFloat("bass", bass)
            .putFloat("preamp", preamp).putString("gains", sb.toString()).apply();
        apply();
        for (Listener l : listeners) l.onFxChanged();
    }

    // ---- audio effect plumbing -----------------------------------------------------------------

    /** Binds to the player's audio session (called once; the session id never changes). */
    void attach(int sessionId) {
        if (sessionId == session && (dp != null || legacy != null)) return;
        release();
        session = sessionId;
        try {
            DynamicsProcessing.Config cfg = new DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2,
                true, BANDS, false, 0, false, 0, true)
                .setPreferredFrameDuration(10f).build();
            dp = new DynamicsProcessing(0, sessionId, cfg);
            backend = "DynamicsProcessing · 10 полос";
        } catch (Throwable e) {
            Log.w("GlassFx", "DynamicsProcessing unavailable, falling back", e);
            dp = null;
            try { legacy = new Equalizer(0, sessionId); backend = "Equalizer · " + legacy.getNumberOfBands() + " полос"; }
            catch (Throwable e2) { Log.w("GlassFx", "Equalizer unavailable", e2); legacy = null; backend = "недоступен"; }
        }
        apply();
    }

    private void release() {
        if (dp != null) { try { dp.release(); } catch (Throwable ignored) { } dp = null; }
        if (legacy != null) { try { legacy.release(); } catch (Throwable ignored) { } legacy = null; }
    }

    private void apply() {
        try {
            if (dp != null) {
                float maxBoost = 0;
                DynamicsProcessing.Eq eq = new DynamicsProcessing.Eq(true, true, BANDS);
                for (int i = 0; i < BANDS; i++) {
                    float g = effective(i);
                    maxBoost = Math.max(maxBoost, g);
                    eq.setBand(i, new DynamicsProcessing.EqBand(true, CUTOFF[i], g));
                }
                dp.setPreEqAllChannelsTo(eq);
                // limiter just below 0 dBFS keeps boosted bands from clipping
                dp.setLimiterAllChannelsTo(new DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, -1f, 0f));
                dp.setInputGainAllChannelsTo(preamp - maxBoost * 0.5f);
                dp.setEnabled(enabled);
            } else if (legacy != null) {
                short[] range = legacy.getBandLevelRange();
                for (short b = 0; b < legacy.getNumberOfBands(); b++) {
                    float hz = legacy.getCenterFreq(b) / 1000f;
                    int mb = Math.round((sampleCurve(hz) + preamp) * 100);
                    legacy.setBandLevel(b, (short) Math.max(range[0], Math.min(range[1], mb)));
                }
                legacy.setEnabled(enabled);
            }
        } catch (Throwable e) {
            Log.w("GlassFx", "apply failed", e);
        }
    }

    /** Effective gain at any frequency: linear interpolation in log-frequency. */
    float sampleCurve(float hz) {
        if (hz <= FREQ[0]) return effective(0);
        if (hz >= FREQ[BANDS - 1]) return effective(BANDS - 1);
        double l = Math.log(hz);
        for (int i = 0; i < BANDS - 1; i++) {
            if (hz <= FREQ[i + 1]) {
                double t = (l - Math.log(FREQ[i])) / (Math.log(FREQ[i + 1]) - Math.log(FREQ[i]));
                return (float) (effective(i) + (effective(i + 1) - effective(i)) * t);
            }
        }
        return 0;
    }
}
