package local.bookdoctorc;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.view.View;
import androidx.annotation.RequiresApi;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Haze 2.1.0 Regular optics, using Mook's independent View background and geometry. */
final class HazeDock {
    private static final float DEPTH = 0f, BLUR_DP = 16f, REFRACTION_DP = 56f, TINT = .20f;
    private static final float REFRACTION = .96f;
    private final Context context;
    private final float density;
    private final Paint fallback = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path outline = new Path();
    private final RectF box = new RectF();
    private final int[] origin = new int[2], behind = new int[2];
    private Capture capture;
    private int surface;
    private Shader edge;
    private int edgeHeight;
    private boolean edgeDark;
    private android.graphics.Bitmap preview;
    private final android.graphics.Rect sample = new android.graphics.Rect();

    void surface(int color) { surface = color; }


    HazeDock(View owner) {
        context = owner.getContext();
        density = owner.getResources().getDisplayMetrics().density;
    }

    void draw(Canvas canvas, View owner, View source, int x, int y, int w, int h,
              ShelfUi colors, boolean refresh, float corner) {
        if (w <= 0 || h <= 0) return;
        float cap = Math.min(w, h) / 2f;
        float radius = corner < 0 ? cap : Math.min(corner, cap);
        int saved = canvas.save();
        canvas.translate(x, y);
        box.set(0, 0, w, h);
        boolean available = source != null && source.getWidth() > 0 && source.getHeight() > 0;
        if (available) {
            owner.getLocationInWindow(origin);
            source.getLocationInWindow(behind);
        }
        // Calling draw() directly bypasses the parent display list's scroll translation.
        // Capture content coordinates, including the source's own scroll (not its children's).
        int dx = origin[0] - behind[0] + x + (available ? source.getScrollX() : 0);
        int dy = origin[1] - behind[1] + y + (available ? source.getScrollY() : 0);
        if (Build.VERSION.SDK_INT >= 31 && canvas.isHardwareAccelerated() && available) {
            if (capture == null) capture = new Capture(context, density);
            capture.record(source, dx, dy, w, h, radius, colors.dark, surface, refresh);
            if (capture.optical != null) {
                capture.draw(canvas);
            } else {
                outline.rewind();
                outline.addRoundRect(box, radius, radius, Path.Direction.CW);
                canvas.clipPath(outline);
                capture.draw(canvas);
                canvas.drawColor(withAlpha(surface, TINT));
            }
        } else {
            // API 26–30 has no RenderEffect. Record only a tiny backdrop, never the dock or its text.
            outline.rewind();
            outline.addRoundRect(box, radius, radius, Path.Direction.CW);
            canvas.clipPath(outline);
            if (available) {
                int cols = Math.max(2, Math.round(w / (density * BLUR_DP * .65f)));
                int rows = Math.max(2, Math.round(h / (density * BLUR_DP * .65f)));
                if (preview == null || preview.getWidth() != cols || preview.getHeight() != rows)
                    preview = android.graphics.Bitmap.createBitmap(cols, rows, android.graphics.Bitmap.Config.ARGB_8888);
                preview.eraseColor(surface);
                Canvas tiny = new Canvas(preview);
                tiny.scale(cols / (float) w, rows / (float) h);
                tiny.translate(-dx, -dy);
                try {
                    source.draw(tiny);
                } catch (IllegalArgumentException unavailable) {
                    // A hardware-only bitmap cannot be rendered into a software preview.
                    preview.eraseColor(surface);
                }
                sample.set(0, 0, cols, rows);
                fallback.setFilterBitmap(true);
                fallback.setColor(android.graphics.Color.WHITE);
                canvas.drawBitmap(preview, sample, box, fallback);
            }
            canvas.drawColor(withAlpha(surface, available ? .58f : .92f));
        }
        canvas.restoreToCount(saved);
        if (Build.VERSION.SDK_INT >= 33 && available && canvas.isHardwareAccelerated() && capture.optical != null) return;
        // A narrow light-facing bevel stays visible when the page below is completely uniform.
        if (edge == null || edgeHeight != h || edgeDark != colors.dark) {
            edgeDark = colors.dark;
            edgeHeight = h;
            edge = new android.graphics.LinearGradient(0, 0, 0, h, colors.dark
                    ? new int[]{0x98ffffff, 0x28ffffff, 0x0affffff, 0x4768a99c}
                    : new int[]{0xfaffffff, 0x78ffffff, 0x19669887, 0x4d588479},
                    new float[]{0, .24f, .62f, 1}, Shader.TileMode.CLAMP);
        }
        float stroke = Math.max(1f, density * 1.15f);
        box.inset(stroke / 2, stroke / 2);
        fallback.setColor(android.graphics.Color.WHITE);
        fallback.setStyle(Paint.Style.STROKE);
        fallback.setStrokeWidth(stroke);
        fallback.setShader(edge);
        canvas.save();
        canvas.translate(x, y);
        canvas.drawRoundRect(box, Math.max(0, radius - stroke / 2), Math.max(0, radius - stroke / 2), fallback);
        canvas.restore();
        fallback.setShader(null);
        fallback.setStyle(Paint.Style.FILL);
    }

    void release() {
        if (Build.VERSION.SDK_INT >= 31 && capture != null) capture.node.discardDisplayList();
        capture = null;
        preview = null;
    }

    private static int withAlpha(int color, float opacity) {
        return (color & 0x00ffffff) | (Math.round(255f * opacity) << 24);
    }

    @RequiresApi(31)
    private static final class Capture {
        final RenderNode node = new RenderNode("Mook Haze dock");
        final Optics optical;
        final int pad;
        private final RenderEffect blur;
        private int width, height, x, y, surface;
        private float radius;
        private boolean dark;
        private final float density;

        Capture(Context context, float density) {
            this.density = density;
            Optics candidate = null;
            if (Build.VERSION.SDK_INT >= 33) {
                try { candidate = new Optics(context); }
                catch (IllegalArgumentException | IOException failure) {
                    android.util.Log.w("MookHaze", "Haze shader unavailable", failure);
                }
            }
            optical = candidate;
            pad = (int) Math.ceil(density * (optical == null ? BLUR_DP * 2 : REFRACTION_DP * REFRACTION + BLUR_DP));
            float blurRadius = BLUR_DP * density;
            // Haze 2.1 RuntimeShaderGlassDelegate selects the original input at zero depth.
            // 16dp is the configured blur radius, also used by the API 31/32 fallback.
            blur = optical == null || DEPTH > 0f
                    ? RenderEffect.createBlurEffect(blurRadius, blurRadius, Shader.TileMode.CLAMP) : null;
        }

        void record(View source, int dx, int dy, int w, int h, float corner, boolean night, int paper, boolean dirty) {
            boolean sizeChanged = width != w || height != h;
            boolean themeChanged = dark != night || surface != paper;
            if (sizeChanged || themeChanged || radius != corner || !node.hasDisplayList()) {
                width = w;
                height = h;
                radius = corner;
                dark = night;
                surface = paper;
                node.setPosition(-pad, -pad, w + pad, h + pad);
                if (Build.VERSION.SDK_INT >= 33 && optical != null) {
                    RenderEffect effect = optical.configure(w, h, pad, corner, density, dark, surface);
                    node.setRenderEffect(blur == null ? effect : RenderEffect.createChainEffect(effect, blur));
                } else node.setRenderEffect(blur);
            }
            if (!dirty && !sizeChanged && !themeChanged && dx == x && dy == y && node.hasDisplayList()) return;
            x = dx;
            y = dy;
            Canvas record = node.beginRecording(w + 2 * pad, h + 2 * pad);
            try {
                record.drawColor(surface);
                record.translate(pad - dx, pad - dy);
                source.draw(record);
            } finally {
                node.endRecording();
            }
        }

        void draw(Canvas canvas) {
            canvas.drawRenderNode(node);
            if (Build.VERSION.SDK_INT >= 33 && optical != null)
                canvas.drawRect(0, 0, width, height, optical.rimPaint);
        }
    }

    @RequiresApi(33)
    private static final class Optics {
        private final RuntimeShader shader, rim;
        final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        Optics(Context context) throws IOException {
            shader = new RuntimeShader(read(context, R.raw.haze_glass_optical));
            rim = new RuntimeShader(read(context, R.raw.haze_glass_rim));
            rimPaint.setShader(rim);
        }

        private static String read(Context context, int resource) throws IOException {
            try (InputStream in = context.getResources().openRawResource(resource)) {
                return new String(SourceFiles.bytes(in, 128 * 1024), StandardCharsets.UTF_8);
            }
        }

        RenderEffect configure(int w, int h, int padding, float radius, float density, boolean dark, int surface) {
            shader.setFloatUniform("sampleSize", w + 2f * padding, h + 2f * padding);
            shader.setFloatUniform("materialOrigin", padding, padding);
            shader.setFloatUniform("materialSize", w, h);
            shader.setFloatUniform("cornerRadii", radius, radius, radius, radius);
            shader.setFloatUniform("sampleStep", 2f);
            shader.setFloatUniform("edgeSoftness", density);
            shader.setFloatUniform("refractionHeight", Math.min(w, h) * .15f);
            shader.setFloatUniform("refractionStrength", REFRACTION);
            shader.setFloatUniform("refractionFoldStrength", 0f);
            shader.setFloatUniform("refractionScale", REFRACTION_DP * density);
            shader.setFloatUniform("edgeRefractionWidth", 22f * density);
            shader.setFloatUniform("chromaticAberrationStrength", 0f);
            shader.setFloatUniform("chromaticAberrationMode", 0f);
            shader.setFloatUniform("surfaceProfile", 0f);
            shader.setFloatUniform("contentNormalBlend", .15f);
            shader.setFloatUniform("fresnelExponent", 3f);
            shader.setFloatUniform("ambientResponse", dark ? .08f : .15f);
            shader.setFloatUniform("contrast", dark ? .08f : 0f);
            shader.setFloatUniform("whitePoint", dark ? -.22f : .43f);
            shader.setFloatUniform("chromaMultiplier", dark ? 1.1f : 1.5f);
            shader.setColorUniform("tintColor", withAlpha(surface, TINT));

            rim.setFloatUniform("materialOrigin", 0f, 0f);
            rim.setFloatUniform("materialSize", w, h);
            rim.setFloatUniform("cornerRadii", radius, radius, radius, radius);
            rim.setFloatUniform("sampleStep", 2f);
            rim.setFloatUniform("edgeSoftness", 1.15f * density);
            rim.setFloatUniform("specularIntensity", dark ? .38f : .48f);
            rim.setFloatUniform("specularExponent", 18f);
            rim.setColorUniform("edgeShadow", dark ? 0x52000000 : 0x24000000);
            rim.setFloatUniform("lightPosition", -h, -h);
            // The retained Android rim shader is drawn directly and does not sample an input.
            return RenderEffect.createRuntimeShaderEffect(shader, "content");
        }
    }
}
