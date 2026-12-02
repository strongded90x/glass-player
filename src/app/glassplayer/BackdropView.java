package app.glassplayer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.util.Log;
import android.view.View;

/**
 * Static backdrop: AGSL soft orbs tinted by the cover palette. It does not animate or react to
 * the music; it is redrawn only while the palette eases to the next cover's colours.
 */
final class BackdropView extends View {
    private static final String AGSL =
        "uniform float2 uRes;\n" +
        "uniform float uTime;\n" +
        "uniform float uLevel;\n" +
        "uniform float uBass;\n" +
        "uniform float uBeat;\n" +
        "uniform float3 uC0;\n" +
        "uniform float3 uC1;\n" +
        "uniform float3 uC2;\n" +
        "uniform float3 uC3;\n" +
        "uniform float3 uBase;\n" +
        "float hash(float2 p) { return fract(sin(dot(p, float2(127.1, 311.7))) * 43758.5453); }\n" +
        "float orb(float2 p, float2 c, float r) { float d = length(p - c) / r; return 1.0 - smoothstep(0.35, 1.0, d); }\n" +
        "half4 main(float2 fc) {\n" +
        "  float2 uv = fc / uRes.y;\n" +
        "  float asp = uRes.x / uRes.y;\n" +
        "  float t = uTime;\n" +
        "  float2 w = uv;\n" +
        "  w.x += 0.040 * sin(uv.y * 5.0 + t * 0.55) + 0.02 * sin(uv.y * 11.0 - t * 0.9);\n" +
        "  w.y += 0.040 * cos(uv.x * 4.0 - t * 0.47) + 0.02 * cos(uv.x * 9.0 + t * 0.8);\n" +
        "  float g = 1.0 + 0.30 * uBass + 0.10 * uBeat;\n" +
        "  float2 p0 = float2(asp * (0.22 + 0.20 * sin(t * 0.21)),        0.20 + 0.10 * cos(t * 0.17));\n" +
        "  float2 p1 = float2(asp * (0.82 + 0.14 * cos(t * 0.19 + 1.3)),  0.38 + 0.13 * sin(t * 0.23 + 0.4));\n" +
        "  float2 p2 = float2(asp * (0.30 + 0.22 * cos(t * 0.15 + 2.1)),  0.66 + 0.10 * sin(t * 0.20 + 1.7));\n" +
        "  float2 p3 = float2(asp * (0.76 + 0.18 * sin(t * 0.13 + 4.0)),  0.90 + 0.07 * cos(t * 0.18 + 2.6));\n" +
        "  float2 p4 = float2(asp * (0.50 + 0.30 * sin(t * 0.11 + 5.0)),  0.48 + 0.25 * cos(t * 0.09 + 0.7));\n" +
        "  float3 col = uBase;\n" +
        "  col = mix(col, uC0, orb(w, p0, 0.46 * g) * 0.92);\n" +
        "  col = mix(col, uC1, orb(w, p1, 0.38 * g) * 0.88);\n" +
        "  col = mix(col, uC2, orb(w, p2, 0.44 * g) * 0.85);\n" +
        "  col = mix(col, uC3, orb(w, p3, 0.34 * g) * 0.80);\n" +
        "  col = mix(col, mix(uC0, uC2, 0.5), orb(w, p4, 0.22 * g) * 0.55);\n" +
        "  col += float3(0.10 * uBeat);\n" +
        "  float2 q = fc / uRes - 0.5;\n" +
        "  float vig = 1.0 - dot(q * float2(0.9, 1.2), q * float2(0.9, 1.2)) * 1.1;\n" +
        "  col *= (0.50 + 0.22 * uLevel) * vig;\n" +
        "  col += (hash(fc + fract(t) * 91.0) - 0.5) * 0.030;\n" +
        "  return half4(half3(col), 1.0);\n" +
        "}\n";

    private RuntimeShader shader;
    private final Paint paint = new Paint();
    /** The shader is evaluated at half resolution into a layer and scaled up: 4x fewer fragments. */
    private final android.graphics.RenderNode node = new android.graphics.RenderNode("backdrop");
    private static final float SCALE = 0.5f;
    private final Pulse pulse;

    BackdropView(Context c) {
        super(c);
        pulse = Pulse.get(c);
        try {
            shader = new RuntimeShader(AGSL);
            paint.setShader(shader);
        } catch (Throwable e) {
            Log.w("Glass", "AGSL unavailable", e);
            shader = null;
        }
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); pulse.attachPalette(this); }
    @Override protected void onDetachedFromWindow() { pulse.detach(this); super.onDetachedFromWindow(); }

    private static void set(RuntimeShader s, String name, int c) {
        s.setFloatUniform(name, ((c >> 16) & 255) / 255f, ((c >> 8) & 255) / 255f, (c & 255) / 255f);
    }

    @Override protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        int[] p = pulse.palette;
        if (shader != null) {
            int lw = Math.max(1, Math.round(w * SCALE)), lh = Math.max(1, Math.round(h * SCALE));
            shader.setFloatUniform("uRes", lw, lh);
            shader.setFloatUniform("uTime", 6.0f);      // frozen composition
            shader.setFloatUniform("uLevel", 0.5f);
            shader.setFloatUniform("uBass", 0f);
            shader.setFloatUniform("uBeat", 0f);
            set(shader, "uC0", p[0]); set(shader, "uC1", p[1]); set(shader, "uC2", p[2]); set(shader, "uC3", p[3]); set(shader, "uBase", p[4]);
            if (canvas.isHardwareAccelerated()) {
                node.setPosition(0, 0, lw, lh);
                node.setUseCompositingLayer(true, null);
                node.setPivotX(0); node.setPivotY(0);
                node.setScaleX(w / (float) lw); node.setScaleY(h / (float) lh);
                android.graphics.RecordingCanvas rc = node.beginRecording(lw, lh);
                try { rc.drawRect(0, 0, lw, lh, paint); } finally { node.endRecording(); }
                canvas.drawRenderNode(node);
            } else {
                canvas.drawRect(0, 0, w, h, paint);
            }
        } else {
            Paint g = new Paint();
            g.setShader(new LinearGradient(0, 0, w, h, new int[]{Art.blend(p[4], p[0], 0.5f), p[4], Art.blend(p[4], p[2], 0.4f)}, null, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, w, h, g);
        }
    }
}
