package app.glassplayer;

import android.content.ContentUris;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.media.MediaMetadataRetriever;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.provider.MediaStore;
import android.util.LruCache;
import android.util.Size;
import android.widget.ImageView;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Album art loading, caching, generated placeholders, blur and palette extraction. */
public final class Art {
    private Art() {}

    public interface Callback { void onArt(Bitmap bmp, boolean real); }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService POOL = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(() -> { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); r.run(); }, "art");
        t.setDaemon(true);
        return t;
    });
    private static final LruCache<String, Bitmap> CACHE = new LruCache<String, Bitmap>((int) Math.min(Runtime.getRuntime().maxMemory() / 6, 48L << 20)) {
        @Override protected int sizeOf(String k, Bitmap v) { return v.getAllocationByteCount(); }
    };
    private static final Set<Long> MISSING = Collections.synchronizedSet(new HashSet<>());
    private static final LruCache<Long, int[]> PALETTES = new LruCache<>(128);

    static int bucket(int px) { return px <= 160 ? 160 : px <= 360 ? 360 : 720; }

    public static Bitmap cached(Library.Track t, int px) {
        if (t == null) return null;
        return CACHE.get("a" + t.albumId + "_" + bucket(px));
    }

    public static boolean isMissing(Library.Track t) { return t != null && MISSING.contains(t.albumId); }

    /** Returns real art or null. Blocking: call off the main thread. */
    public static Bitmap loadSync(Context c, Library.Track t, int px) {
        if (t == null) return null;
        int b = bucket(px);
        String key = "a" + t.albumId + "_" + b;
        Bitmap bmp = CACHE.get(key);
        if (bmp != null) return bmp;
        if (MISSING.contains(t.albumId)) return null;
        Size size = new Size(b, b);
        try {
            bmp = c.getContentResolver().loadThumbnail(
                ContentUris.withAppendedId(MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI, t.albumId), size, null);
        } catch (Throwable ignored) { }
        if (bmp == null) {
            try { bmp = c.getContentResolver().loadThumbnail(t.uri, size, null); } catch (Throwable ignored) { }
        }
        if (bmp == null) {
            MediaMetadataRetriever mmr = new MediaMetadataRetriever();
            try {
                mmr.setDataSource(c, t.uri);
                byte[] pic = mmr.getEmbeddedPicture();
                if (pic != null) {
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inJustDecodeBounds = true;
                    BitmapFactory.decodeByteArray(pic, 0, pic.length, o);
                    int s = 1;
                    while (Math.min(o.outWidth, o.outHeight) / (s * 2) >= b) s *= 2;
                    o = new BitmapFactory.Options(); o.inSampleSize = s;
                    bmp = BitmapFactory.decodeByteArray(pic, 0, pic.length, o);
                }
            } catch (Throwable ignored) {
            } finally { try { mmr.release(); } catch (Throwable ignored) { } }
        }
        if (bmp == null) { MISSING.add(t.albumId); return null; }
        if (bmp.getConfig() == Bitmap.Config.HARDWARE) bmp = bmp.copy(Bitmap.Config.ARGB_8888, false);
        bmp = squareCrop(bmp, b);
        CACHE.put(key, bmp);
        return bmp;
    }

    /** Real art, or a generated cover if the track has none. Blocking. */
    public static Bitmap loadOrGenerate(Context c, Library.Track t, int px) {
        Bitmap b = loadSync(c, t, px);
        if (b != null) return b;
        return generated(t, bucket(px));
    }

    public static void load(Context c, Library.Track t, int px, Callback cb) {
        if (t == null) { cb.onArt(generated(null, bucket(px)), false); return; }
        Bitmap hit = cached(t, px);
        if (hit != null) { cb.onArt(hit, true); return; }
        if (MISSING.contains(t.albumId)) { cb.onArt(generated(t, bucket(px)), false); return; }
        Context app = c.getApplicationContext();
        POOL.execute(() -> {
            Bitmap b = loadSync(app, t, px);
            boolean real = b != null;
            Bitmap out = real ? b : generated(t, bucket(px));
            MAIN.post(() -> cb.onArt(out, real));
        });
    }

    /** Binds art into a (possibly recycled) ImageView with a soft fade-in. */
    public static void bind(ImageView iv, Library.Track t, int px) {
        Object tag = t == null ? "none" : ("a" + t.albumId + "_" + bucket(px));
        iv.setTag(tag);
        Bitmap hit = t == null ? null : cached(t, px);
        if (hit != null) { iv.setImageBitmap(hit); iv.setAlpha(1f); return; }
        if (t != null && MISSING.contains(t.albumId)) { iv.setImageBitmap(generated(t, bucket(px))); iv.setAlpha(1f); return; }
        iv.setImageBitmap(null);
        load(iv.getContext(), t, px, (b, real) -> {
            if (!tag.equals(iv.getTag())) return;
            iv.setImageBitmap(b);
            iv.setAlpha(0f);
            iv.animate().alpha(1f).setDuration(220).start();
        });
    }

    // ---- generated covers ---------------------------------------------------------------------

    private static final int[][] SCHEMES = {
        {0xFF7C5CFF, 0xFFFF5C93, 0xFF2A1458}, {0xFF3DD9EB, 0xFF5C7CFF, 0xFF0D2A4A}, {0xFFFFB65C, 0xFFFF5C7A, 0xFF4A1830},
        {0xFF5CFFB0, 0xFF3D8BEB, 0xFF0E3238}, {0xFFFF7AD9, 0xFF8B5CFF, 0xFF2E1048}, {0xFFFFE15C, 0xFF5CE1A6, 0xFF1C3A2A},
    };

    public static Bitmap generated(Library.Track t, int size) {
        String seed = t == null ? "Glass" : (t.album + "|" + t.artist);
        String key = "g" + seed.hashCode() + "_" + size;
        Bitmap hit = CACHE.get(key);
        if (hit != null) return hit;
        int h = seed.hashCode() & 0x7fffffff;
        int[] s = SCHEMES[h % SCHEMES.length];
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, size, size, s[2], 0xFF0A0A14, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, size, size, p);
        float[][] orbs = {{0.28f, 0.30f, 0.55f}, {0.78f, 0.70f, 0.60f}, {0.80f, 0.18f, 0.32f}};
        int[] cols = {s[0], s[1], blend(s[0], s[1], 0.5f)};
        for (int i = 0; i < 3; i++) {
            float jx = ((h >> (i * 4)) & 15) / 15f * 0.16f - 0.08f;
            float jy = ((h >> (i * 4 + 12)) & 15) / 15f * 0.16f - 0.08f;
            float cx = (orbs[i][0] + jx) * size, cy = (orbs[i][1] + jy) * size, r = orbs[i][2] * size;
            p.setShader(new RadialGradient(cx, cy, r, new int[]{cols[i], (cols[i] & 0x00FFFFFF) | 0x66000000, cols[i] & 0x00FFFFFF},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            c.drawCircle(cx, cy, r, p);
        }
        p.setShader(null);
        // frosted glass tile with the note glyph
        float m = size * 0.27f;
        RectF tile = new RectF(m, m, size - m, size - m);
        p.setColor(0x30FFFFFF);
        c.drawRoundRect(tile, size * 0.09f, size * 0.09f, p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Math.max(1f, size / 160f)); p.setColor(0x66FFFFFF);
        c.drawRoundRect(tile, size * 0.09f, size * 0.09f, p);
        p.setStyle(Paint.Style.FILL);
        String letter = t == null ? "♪" : firstLetter(t.album);
        p.setColor(0xF2FFFFFF);
        p.setTypeface(Typeface.create(Typeface.DEFAULT, 700, false));
        p.setTextSize(size * 0.22f);
        p.setTextAlign(Paint.Align.CENTER);
        Paint.FontMetrics fm = p.getFontMetrics();
        c.drawText(letter, size / 2f, size / 2f - (fm.ascent + fm.descent) / 2f, p);
        CACHE.put(key, b);
        return b;
    }

    private static String firstLetter(String s) {
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (Character.isLetterOrDigit(ch)) return String.valueOf(Character.toUpperCase(ch));
        }
        return "♪";
    }

    // ---- playlist covers ------------------------------------------------------------------------

    /** 2×2 mosaic of distinct album covers (or one cover / a placeholder). Async, cached. */
    public static void mosaic(Context c, java.util.List<Library.Track> tracks, boolean favorites, int px, Callback cb) {
        java.util.List<Library.Track> picks = new java.util.ArrayList<>();
        java.util.Set<Long> seen = new HashSet<>();
        for (Library.Track t : tracks) { if (seen.add(t.albumId)) picks.add(t); if (picks.size() == 4) break; }
        StringBuilder k = new StringBuilder("m").append(favorites ? 'f' : 'p').append(px);
        for (Library.Track t : picks) k.append('_').append(t.albumId);
        String key = k.toString();
        Bitmap hit = CACHE.get(key);
        if (hit != null) { cb.onArt(hit, true); return; }
        Context app = c.getApplicationContext();
        if (picks.isEmpty()) { Bitmap b = playlistPlaceholder(app, favorites, px); CACHE.put(key, b); cb.onArt(b, false); return; }
        POOL.execute(() -> {
            Bitmap out;
            if (picks.size() < 4) out = loadOrGenerate(app, picks.get(0), px);
            else {
                out = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
                Canvas cv = new Canvas(out);
                Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
                int h = px / 2;
                for (int i = 0; i < 4; i++) {
                    Bitmap b = loadOrGenerate(app, picks.get(i), h);
                    int x = (i % 2) * h, y = (i / 2) * h;
                    cv.drawBitmap(b, null, new RectF(x, y, x + h, y + h), p);
                }
            }
            CACHE.put(key, out);
            Bitmap fin = out;
            MAIN.post(() -> cb.onArt(fin, true));
        });
    }

    static Bitmap playlistPlaceholder(Context c, boolean favorites, int size) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        int a = favorites ? 0xFFFF4F8B : 0xFF5C8BFF, z = favorites ? 0xFF7C3CFF : 0xFF3DD9C4;
        p.setShader(new LinearGradient(0, 0, size, size, Art.blend(a, 0xFF0A0A14, 0.35f), Art.blend(z, 0xFF0A0A14, 0.55f), Shader.TileMode.CLAMP));
        cv.drawRect(0, 0, size, size, p);
        p.setShader(new RadialGradient(size * 0.3f, size * 0.28f, size * 0.55f, new int[]{a, a & 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
        cv.drawCircle(size * 0.3f, size * 0.28f, size * 0.55f, p);
        p.setShader(new RadialGradient(size * 0.8f, size * 0.8f, size * 0.5f, new int[]{z, z & 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
        cv.drawCircle(size * 0.8f, size * 0.8f, size * 0.5f, p);
        p.setShader(null);
        float m = size * 0.27f;
        RectF tile = new RectF(m, m, size - m, size - m);
        p.setColor(0x33FFFFFF);
        cv.drawRoundRect(tile, size * 0.09f, size * 0.09f, p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Math.max(1f, size / 160f)); p.setColor(0x66FFFFFF);
        cv.drawRoundRect(tile, size * 0.09f, size * 0.09f, p);
        android.graphics.drawable.Drawable d = c.getDrawable(favorites ? R.drawable.ic_heart : R.drawable.ic_playlist);
        if (d != null) {
            int s = (int) (size * 0.24f), o = (size - s) / 2;
            d.setBounds(o, o, o + s, o + s);
            d.setTint(0xF2FFFFFF);
            d.draw(cv);
        }
        return b;
    }

    // ---- bitmap utils -------------------------------------------------------------------------

    static Bitmap squareCrop(Bitmap src, int size) {
        int w = src.getWidth(), h = src.getHeight();
        if (w == h && w <= size * 1.5f) return src;
        int s = Math.min(w, h);
        Bitmap sq = Bitmap.createBitmap(src, (w - s) / 2, (h - s) / 2, s, s);
        if (s > size) sq = Bitmap.createScaledBitmap(sq, size, size, true);
        return sq;
    }

    public static Bitmap rounded(Bitmap src, int size, float radiusFrac) {
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        BitmapShader sh = new BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        android.graphics.Matrix m = new android.graphics.Matrix();
        m.setScale(size / (float) src.getWidth(), size / (float) src.getHeight());
        sh.setLocalMatrix(m);
        p.setShader(sh);
        float r = size * radiusFrac;
        c.drawRoundRect(new RectF(0, 0, size, size), r, r, p);
        return out;
    }

    /** Cheap, good-looking blur: downscale, triple box blur, return small bitmap (scale up when drawing). */
    public static Bitmap blur(Bitmap src, int outW, int outH, int radius, float darken) {
        Bitmap small = Bitmap.createScaledBitmap(src.getConfig() == Bitmap.Config.HARDWARE ? src.copy(Bitmap.Config.ARGB_8888, false) : src,
            Math.max(8, outW), Math.max(8, outH), true);
        if (!small.isMutable() || small == src) small = small.copy(Bitmap.Config.ARGB_8888, true);
        int w = small.getWidth(), h = small.getHeight();
        int[] px = new int[w * h];
        small.getPixels(px, 0, w, 0, 0, w, h);
        int[] tmp = new int[w * h];
        for (int i = 0; i < 3; i++) { boxH(px, tmp, w, h, radius); boxV(tmp, px, w, h, radius); }
        if (darken > 0) {
            float k = 1f - darken;
            for (int i = 0; i < px.length; i++) {
                int c = px[i];
                px[i] = 0xFF000000 | ((int) (((c >> 16) & 255) * k) << 16) | ((int) (((c >> 8) & 255) * k) << 8) | (int) ((c & 255) * k);
            }
        }
        small.setPixels(px, 0, w, 0, 0, w, h);
        return small;
    }

    private static void boxH(int[] in, int[] out, int w, int h, int r) {
        int div = r * 2 + 1;
        for (int y = 0; y < h; y++) {
            int row = y * w, sr = 0, sg = 0, sb = 0;
            for (int i = -r; i <= r; i++) {
                int c = in[row + clamp(i, 0, w - 1)];
                sr += (c >> 16) & 255; sg += (c >> 8) & 255; sb += c & 255;
            }
            for (int x = 0; x < w; x++) {
                out[row + x] = 0xFF000000 | ((sr / div) << 16) | ((sg / div) << 8) | (sb / div);
                int a = in[row + clamp(x + r + 1, 0, w - 1)], b = in[row + clamp(x - r, 0, w - 1)];
                sr += ((a >> 16) & 255) - ((b >> 16) & 255);
                sg += ((a >> 8) & 255) - ((b >> 8) & 255);
                sb += (a & 255) - (b & 255);
            }
        }
    }

    private static void boxV(int[] in, int[] out, int w, int h, int r) {
        int div = r * 2 + 1;
        for (int x = 0; x < w; x++) {
            int sr = 0, sg = 0, sb = 0;
            for (int i = -r; i <= r; i++) {
                int c = in[clamp(i, 0, h - 1) * w + x];
                sr += (c >> 16) & 255; sg += (c >> 8) & 255; sb += c & 255;
            }
            for (int y = 0; y < h; y++) {
                out[y * w + x] = 0xFF000000 | ((sr / div) << 16) | ((sg / div) << 8) | (sb / div);
                int a = in[clamp(y + r + 1, 0, h - 1) * w + x], b = in[clamp(y - r, 0, h - 1) * w + x];
                sr += ((a >> 16) & 255) - ((b >> 16) & 255);
                sg += ((a >> 8) & 255) - ((b >> 8) & 255);
                sb += (a & 255) - (b & 255);
            }
        }
    }

    /** Soft coloured halo of the cover with transparent edges (pre-blurred once, drawn scaled up). */
    public static final float GLOW_INNER = 0.5f;
    public static Bitmap glow(Bitmap src) {
        final int S = 72, in = Math.round(S * GLOW_INNER);
        Bitmap b = Bitmap.createBitmap(S, S, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        int o = (S - in) / 2;
        c.drawBitmap(src.getConfig() == Bitmap.Config.HARDWARE ? src.copy(Bitmap.Config.ARGB_8888, false) : src, null, new RectF(o, o, o + in, o + in), p);
        int[] px = new int[S * S];
        b.getPixels(px, 0, S, 0, 0, S, S);
        int n = S * S;
        int[] a = new int[n], r = new int[n], g = new int[n], bl = new int[n];
        for (int i = 0; i < n; i++) { int v = px[i]; a[i] = v >>> 24; r[i] = ((v >> 16) & 255) * a[i] / 255; g[i] = ((v >> 8) & 255) * a[i] / 255; bl[i] = (v & 255) * a[i] / 255; }
        int[] t = new int[n];
        for (int[] ch : new int[][]{a, r, g, bl}) for (int k = 0; k < 3; k++) { box1(ch, t, S, S, 6, true); box1(t, ch, S, S, 6, false); }
        for (int i = 0; i < n; i++) {
            int al = Math.min(255, a[i]);
            if (al == 0) { px[i] = 0; continue; }
            px[i] = (al << 24) | (Math.min(255, r[i] * 255 / al) << 16) | (Math.min(255, g[i] * 255 / al) << 8) | Math.min(255, bl[i] * 255 / al);
        }
        b.setPixels(px, 0, S, 0, 0, S, S);
        return b;
    }

    private static void box1(int[] in, int[] out, int w, int h, int r, boolean horizontal) {
        int div = 2 * r + 1;
        int lines = horizontal ? h : w, len = horizontal ? w : h;
        for (int l = 0; l < lines; l++) {
            int sum = 0;
            for (int i = -r; i <= r; i++) sum += in[idx(l, clamp(i, 0, len - 1), w, horizontal)];
            for (int i = 0; i < len; i++) {
                out[idx(l, i, w, horizontal)] = sum / div;
                sum += in[idx(l, clamp(i + r + 1, 0, len - 1), w, horizontal)] - in[idx(l, clamp(i - r, 0, len - 1), w, horizontal)];
            }
        }
    }

    private static int idx(int line, int i, int w, boolean horizontal) { return horizontal ? line * w + i : i * w + line; }

    static int clamp(int v, int lo, int hi) { return v < lo ? lo : v > hi ? hi : v; }

    // ---- palette ------------------------------------------------------------------------------

    public static final int[] DEFAULT_PALETTE = {0xFF7C5CFF, 0xFFFF5C93, 0xFF3DD9EB, 0xFFFFB65C, 0xFF0B0A18};

    /** 4 vivid accent colors + a deep base color, tuned for a dark animated backdrop. */
    public static int[] palette(Library.Track t, Bitmap b) {
        if (t != null) { int[] hit = PALETTES.get(t.albumId); if (hit != null) return hit; }
        int[] out = b == null ? DEFAULT_PALETTE.clone() : extract(b);
        if (t != null) PALETTES.put(t.albumId, out);
        return out;
    }

    static int[] extract(Bitmap src) {
        Bitmap s = Bitmap.createScaledBitmap(src.getConfig() == Bitmap.Config.HARDWARE ? src.copy(Bitmap.Config.ARGB_8888, false) : src, 32, 32, true);
        int[] px = new int[32 * 32];
        s.getPixels(px, 0, 32, 0, 0, 32, 32);
        final int BINS = 18;
        float[] weight = new float[BINS]; float[] sumS = new float[BINS], sumV = new float[BINS];
        double[] sx = new double[BINS], sy = new double[BINS];
        float[] hsv = new float[3];
        double ax = 0, ay = 0, aS = 0, aV = 0; int n = 0;
        for (int c : px) {
            Color.colorToHSV(c, hsv);
            float w = (0.15f + hsv[1]) * (0.2f + hsv[2]);
            if (hsv[2] < 0.12f) w *= 0.2f;
            double rad = Math.toRadians(hsv[0]);
            ax += Math.cos(rad) * w; ay += Math.sin(rad) * w; aS += hsv[1]; aV += hsv[2]; n++;
            if (hsv[1] < 0.18f || hsv[2] < 0.18f) continue;
            int bin = Math.min(BINS - 1, (int) (hsv[0] / 360f * BINS));
            float vw = hsv[1] * hsv[1] * (0.3f + hsv[2]);
            weight[bin] += vw; sumS[bin] += hsv[1] * vw; sumV[bin] += hsv[2] * vw;
            sx[bin] += Math.cos(rad) * vw; sy[bin] += Math.sin(rad) * vw;
        }
        float avgHue = (float) ((Math.toDegrees(Math.atan2(ay, ax)) + 360) % 360);
        float avgS = (float) (aS / n);
        int[] cols = new int[4]; int found = 0;
        boolean[] used = new boolean[BINS];
        for (int k = 0; k < 4; k++) {
            int best = -1; float bw = 0;
            for (int i = 0; i < BINS; i++) {
                if (used[i] || weight[i] <= 0) continue;
                boolean near = false;
                for (int j = 0; j < BINS; j++) if (used[j] && Math.min(Math.abs(i - j), BINS - Math.abs(i - j)) <= 1) near = true;
                if (near) continue;
                if (weight[i] > bw) { bw = weight[i]; best = i; }
            }
            if (best < 0 || bw < 0.6f) break;
            used[best] = true;
            float hue = (float) ((Math.toDegrees(Math.atan2(sy[best], sx[best])) + 360) % 360);
            float sat = sumS[best] / weight[best], val = sumV[best] / weight[best];
            cols[found++] = tune(hue, sat, val);
        }
        // Fill the rest with harmonious neighbours of what we found (or of the average hue for grey art).
        float baseHue = found > 0 ? hueOf(cols[0]) : avgHue;
        float baseSat = found > 0 ? 0.65f : Math.max(0.25f, Math.min(0.5f, avgS + 0.2f));
        float[] shifts = {0f, 38f, -42f, 160f};
        for (int k = found; k < 4; k++) cols[k] = tune((baseHue + shifts[k] + 360) % 360, baseSat, 0.75f);
        int base = Color.HSVToColor(new float[]{baseHue, Math.min(0.7f, baseSat + 0.1f), 0.09f});
        return new int[]{cols[0], cols[1], cols[2], cols[3], base};
    }

    private static float hueOf(int c) { float[] h = new float[3]; Color.colorToHSV(c, h); return h[0]; }

    private static int tune(float hue, float sat, float val) {
        sat = Math.max(0.45f, Math.min(0.95f, sat * 1.15f));
        val = Math.max(0.55f, Math.min(0.95f, val * 1.1f));
        return Color.HSVToColor(new float[]{hue, sat, val});
    }

    public static int blend(int a, int b, float t) {
        int ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255, aa = a >>> 24;
        int br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255, ba = b >>> 24;
        return ((int) (aa + (ba - aa) * t) << 24) | ((int) (ar + (br - ar) * t) << 16) | ((int) (ag + (bg - ag) * t) << 8) | (int) (ab + (bb - ab) * t);
    }

    public static int withAlpha(int c, float a) { return (Math.round(Math.max(0, Math.min(1, a)) * 255) << 24) | (c & 0x00FFFFFF); }

    public static void execute(Runnable r) { POOL.execute(r); }
}
