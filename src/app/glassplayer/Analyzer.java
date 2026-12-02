package app.glassplayer;

import android.content.Context;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Process;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Decodes a track off-line (MediaExtractor + MediaCodec, much faster than real time) and builds a
 * loudness / bass / kick envelope. The UI reads it in sync with the play head, so the backdrop and
 * waveform react to the music without a microphone permission (Visualizer would need RECORD_AUDIO).
 */
public final class Analyzer {
    private Analyzer() {}

    public static final float FRAME_MS = 1000f * 1024f / 44100f; // ~23.2 ms
    private static final int VERSION = 3;

    public static final class Envelope {
        public final long trackId;
        public final int total;
        final float[] level, bass, kick;   // level/bass in dB, kick = linear onset strength
        volatile int filled;
        volatile boolean complete, failed;
        volatile float lo = -40, hi = -8, bLo = -45, bHi = -10, kHi = 0.05f;

        Envelope(long id, long durationMs) {
            trackId = id;
            total = Math.max(1, (int) (durationMs / FRAME_MS) + 4);
            level = new float[total]; bass = new float[total]; kick = new float[total];
        }

        public boolean ready(long ms) { int i = (int) (ms / FRAME_MS); return i >= 0 && i < filled; }
        public float progress() { return complete ? 1f : filled / (float) total; }

        /** Normalised loudness 0..1 at position (or -1 if not analysed yet). */
        public float level(long ms) {
            int i = (int) (ms / FRAME_MS);
            if (i < 0 || i >= filled) return -1;
            return norm(level[i], lo, hi);
        }
        public float bass(long ms) {
            int i = (int) (ms / FRAME_MS);
            if (i < 0 || i >= filled) return -1;
            return norm(bass[i], bLo, bHi);
        }
        /** Onset (kick) strength 0..1, max over a short window so a frame is never missed. */
        public float kick(long ms) {
            int i = (int) (ms / FRAME_MS);
            if (i < 0 || i >= filled) return -1;
            float m = 0;
            for (int k = Math.max(0, i - 1); k <= Math.min(filled - 1, i + 1); k++) m = Math.max(m, kick[k]);
            return Math.min(1f, m / kHi);
        }

        /** Waveform bars for the seek bar: 0..1 with per-track contrast, -1 where not analysed yet. */
        public void bars(float[] out) {
            int n = out.length;
            float mn = 1e9f, mx = -1e9f;
            for (int b = 0; b < n; b++) {
                int s = (int) ((long) b * total / n), e = (int) ((long) (b + 1) * total / n);
                if (e <= s) e = s + 1;
                if (s >= filled) { out[b] = Float.NaN; continue; }
                e = Math.min(e, filled);
                float sum = 0, peak = -100; int c = 0;
                for (int i = s; i < e; i++) { sum += level[i]; peak = Math.max(peak, level[i]); c++; }
                float v = 0.4f * (sum / c) + 0.6f * peak;
                out[b] = v;
                if (v > -90) { mn = Math.min(mn, v); mx = Math.max(mx, v); }
            }
            float floor = Math.max(mn, mx - 24f);
            for (int b = 0; b < n; b++) {
                if (Float.isNaN(out[b])) { out[b] = -1; continue; }
                float x = (out[b] - floor) / Math.max(3f, mx - floor);
                x = x < 0 ? 0 : x > 1 ? 1 : x;
                out[b] = 0.10f + 0.90f * x * x;
            }
        }

        static float norm(float v, float lo, float hi) {
            float x = (v - lo) / Math.max(1f, hi - lo);
            return x < 0 ? 0 : x > 1 ? 1 : x;
        }
    }

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(() -> { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); r.run(); }, "analyzer");
        t.setDaemon(true);
        return t;
    });

    private static final Map<Long, Envelope> CACHE = new LinkedHashMap<Long, Envelope>(8, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Long, Envelope> e) { return size() > 6; }
    };

    public static synchronized Envelope get(Context c, Library.Track t) {
        if (t == null) return null;
        Envelope e = CACHE.get(t.id);
        if (e != null) return e;
        Envelope fresh = new Envelope(t.id, t.duration);
        CACHE.put(t.id, fresh);
        Context app = c.getApplicationContext();
        EXEC.execute(() -> run(app, t, fresh));
        return fresh;
    }

    /** Warm the cache for the next track without blocking anything. */
    public static void prefetch(Context c, Library.Track t) { if (t != null) get(c, t); }

    private static File cacheFile(Context c, Library.Track t) {
        File dir = new File(c.getCacheDir(), "env");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return new File(dir, t.id + "_" + t.duration + "_v" + VERSION + ".bin");
    }

    private static void run(Context c, Library.Track t, Envelope env) {
        File f = cacheFile(c, t);
        if (f.exists() && readCache(f, env)) return;
        try {
            decode(c, t, env);
            env.complete = true;
            writeCache(f, env);
        } catch (Throwable e) {
            env.failed = true;
            env.complete = true;
        }
    }

    private static void decode(Context c, Library.Track t, Envelope env) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        try {
            ex.setDataSource(c, t.uri, null);
            int ti = -1; MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) { ti = i; fmt = f; break; }
            }
            if (ti < 0) throw new IllegalStateException("no audio");
            ex.selectTrack(ti);
            codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
            codec.configure(fmt, null, null, 0);
            codec.start();

            int rate = fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
            int ch = fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
            int enc = AudioFormat.ENCODING_PCM_16BIT;
            Acc acc = new Acc(env, rate);

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inDone = false;
            long idle = 0;
            while (true) {
                if (!inDone) {
                    int ii = codec.dequeueInputBuffer(5000);
                    if (ii >= 0) {
                        ByteBuffer b = codec.getInputBuffer(ii);
                        int n = b == null ? -1 : ex.readSampleData(b, 0);
                        if (n < 0) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inDone = true;
                        } else {
                            codec.queueInputBuffer(ii, 0, n, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                int oi = codec.dequeueOutputBuffer(info, 5000);
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) enc = of.getInteger(MediaFormat.KEY_PCM_ENCODING);
                    acc.setRate(rate);
                } else if (oi >= 0) {
                    idle = 0;
                    ByteBuffer ob = codec.getOutputBuffer(oi);
                    if (ob != null && info.size > 0) {
                        ob.position(info.offset); ob.limit(info.offset + info.size);
                        ob.order(ByteOrder.LITTLE_ENDIAN);
                        if (enc == AudioFormat.ENCODING_PCM_FLOAT) {
                            java.nio.FloatBuffer fb = ob.asFloatBuffer();
                            int frames = fb.remaining() / ch;
                            for (int i = 0; i < frames; i++) {
                                float s = 0; for (int k = 0; k < ch; k++) s += fb.get();
                                acc.add(s / ch);
                            }
                        } else {
                            java.nio.ShortBuffer sb = ob.asShortBuffer();
                            int frames = sb.remaining() / ch;
                            for (int i = 0; i < frames; i++) {
                                int s = 0; for (int k = 0; k < ch; k++) s += sb.get();
                                acc.add(s / (32768f * ch));
                            }
                        }
                    }
                    codec.releaseOutputBuffer(oi, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
                    if (acc.frame >= env.total) break;
                } else if (inDone && ++idle > 400) {
                    break;
                }
            }
            acc.finish();
        } finally {
            if (codec != null) { try { codec.stop(); } catch (Throwable ignored) { } codec.release(); }
            ex.release();
        }
    }

    /** Accumulates samples into ~23 ms frames: RMS, low-passed RMS (bass) and bass onset flux. */
    private static final class Acc {
        final Envelope env;
        int rate, perFrame, n, frame;
        double sum, bsum;
        float lp1, lp2, alpha;
        final int[] hist = new int[120], bhist = new int[120];
        float avgBass;
        float kickMax = 0.02f;

        Acc(Envelope e, int r) { env = e; setRate(r); }

        void setRate(int r) {
            rate = r;
            perFrame = Math.max(64, Math.round(r * FRAME_MS / 1000f));
            alpha = (float) (1 - Math.exp(-2 * Math.PI * 140.0 / r));
        }

        void add(float s) {
            lp1 += alpha * (s - lp1);
            lp2 += alpha * (lp1 - lp2);
            sum += s * s; bsum += lp2 * lp2;
            if (++n >= perFrame) push();
        }

        void push() {
            if (frame >= env.total) return;
            float rms = (float) Math.sqrt(sum / n), brms = (float) Math.sqrt(bsum / n);
            float db = (float) (20 * Math.log10(rms + 1e-6)), bdb = (float) (20 * Math.log10(brms + 1e-6));
            env.level[frame] = db; env.bass[frame] = bdb;
            // onset: rise of bass energy above its recent average
            float flux = Math.max(0, brms - avgBass);
            avgBass += (brms - avgBass) * 0.12f;
            env.kick[frame] = flux;
            kickMax = Math.max(kickMax * 0.9995f, flux);
            hist[Math.max(0, Math.min(119, (int) (-db)))]++;
            bhist[Math.max(0, Math.min(119, (int) (-bdb)))]++;
            frame++;
            sum = 0; bsum = 0; n = 0;
            if ((frame & 127) == 0) publish();
        }

        void publish() {
            // percentiles from the dB histograms: loud = 3% quietest-from-top, quiet = 70%
            env.hi = -pct(hist, 0.03f); env.lo = Math.min(env.hi - 10, -pct(hist, 0.75f));
            env.bHi = -pct(bhist, 0.03f); env.bLo = Math.min(env.bHi - 10, -pct(bhist, 0.75f));
            env.kHi = Math.max(0.004f, kickMax * 0.55f);
            env.filled = frame;
        }

        void finish() { if (n > 0) push(); publish(); }

        static float pct(int[] h, float q) {
            int total = 0; for (int v : h) total += v;
            if (total == 0) return 20;
            int target = (int) (total * q), acc = 0;
            for (int i = 0; i < h.length; i++) { acc += h[i]; if (acc > target) return i; }
            return h.length - 1;
        }
    }

    // ---- disk cache ---------------------------------------------------------------------------

    private static boolean readCache(File f, Envelope env) {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f)))) {
            int n = in.readInt();
            if (n > env.total) n = env.total;
            env.lo = in.readFloat(); env.hi = in.readFloat(); env.bLo = in.readFloat(); env.bHi = in.readFloat(); env.kHi = in.readFloat();
            for (int i = 0; i < n; i++) { env.level[i] = in.readFloat(); env.bass[i] = in.readFloat(); env.kick[i] = in.readFloat(); }
            env.filled = n; env.complete = true;
            return true;
        } catch (Exception e) { return false; }
    }

    private static void writeCache(File f, Envelope env) {
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(f)))) {
            int n = env.filled;
            out.writeInt(n);
            out.writeFloat(env.lo); out.writeFloat(env.hi); out.writeFloat(env.bLo); out.writeFloat(env.bHi); out.writeFloat(env.kHi);
            for (int i = 0; i < n; i++) { out.writeFloat(env.level[i]); out.writeFloat(env.bass[i]); out.writeFloat(env.kick[i]); }
        } catch (Exception ignored) { }
    }
}
