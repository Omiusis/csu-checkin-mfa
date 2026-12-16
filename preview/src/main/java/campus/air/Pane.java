package campus.air;

import android.content.Context;
import android.graphics.*;
import android.os.Build;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.LinearLayout;
import java.util.WeakHashMap;

/** Wallpaper-backed glass. All sampling happens below the child display list. */
public class Pane extends LinearLayout implements ViewTreeObserver.OnPreDrawListener {
    private final Bitmap source;
    private final float dp, radius, bend;
    private final Paint image = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint veil = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix matrix = new Matrix();
    private final int[] pos = new int[2];
    private int x0, y0, rw, rh;
    private BitmapShader frost;
    private Shader lens;
    private boolean failed;

    public Pane(Context c, boolean night, int kind, Bitmap wallpaper) {
        super(c);
        source = wallpaper;
        dp = getResources().getDisplayMetrics().density;
        radius = dp * (kind == 1 ? 30 : kind == 2 ? 28 : 24);
        bend = dp * (kind == 1 ? 5 : kind == 2 ? 7 : 3.5f);
        int alpha = (night ? 167 : 158) + (kind == 1 ? -10 : kind == 2 ? 11 : 0);
        veil.setColor((alpha << 24) | (night ? 0x101620 : 0xfafcff));
        glint.setAlpha(night ? 24 : 76);
        setWillNotDraw(false);
        setOrientation(VERTICAL);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (source != null) getViewTreeObserver().addOnPreDrawListener(this);
    }

    @Override protected void onDetachedFromWindow() {
        getViewTreeObserver().removeOnPreDrawListener(this);
        super.onDetachedFromWindow();
    }

    // A scrolling parent may reuse the display list without calling onDraw.
    @Override public boolean onPreDraw() {
        if (align()) invalidate();
        return true;
    }

    private boolean align() {
        if (source == null || source.isRecycled()) return false;
        View root = getRootView();
        int w = root.getWidth(), h = root.getHeight();
        if (w <= 0 || h <= 0) return false;
        getLocationInWindow(pos);
        int x = pos[0], y = pos[1];
        root.getLocationInWindow(pos);
        x -= pos[0]; y -= pos[1];
        if (w == rw && h == rh && x == x0 && y == y0) return false;
        if (w != rw || h != rh) {
            rw = w; rh = h;
            Bitmap b = blurred(source, sampleWidth(), sampleHeight(), w, h);
            frost = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        }
        x0 = x; y0 = y;
        matrix.setTranslate(-x, -y);
        matrix.preScale((float) rw / sampleWidth(), (float) rh / sampleHeight());
        frost.setLocalMatrix(matrix);
        if (lens != null && Build.VERSION.SDK_INT >= 33) {
            try { Optics.bind(lens, frost); }
            catch (RuntimeException unavailable) { lens = null; failed = true; }
        }
        return true;
    }

    private int sampleWidth() { return Math.max(1, Math.round(rw / (9 * dp))); }
    private int sampleHeight() { return Math.max(1, Math.round(rh / (9 * dp))); }

    // One tiny, filtered center crop shared across all cards in a window.
    private static final WeakHashMap<Bitmap, Bitmap> cache = new WeakHashMap<>();
    private static Bitmap blurred(Bitmap src, int w, int h, int width, int height) {
        Bitmap last = cache.get(src);
        if (last != null && last.getWidth() == w && last.getHeight() == h) return last;
        Bitmap input = src.getConfig() == Bitmap.Config.HARDWARE
                ? src.copy(Bitmap.Config.ARGB_8888, false) : src;
        Bitmap tile = Bitmap.createBitmap(w * 4, h * 4, Bitmap.Config.ARGB_8888);
        float scale = Math.max((float) width / src.getWidth(), (float) height / src.getHeight());
        float dx = (width - src.getWidth() * scale) / 2f;
        float dy = (height - src.getHeight() * scale) / 2f;
        Canvas c = new Canvas(tile);
        c.scale(4f * w / width, 4f * h / height);
        c.drawBitmap(input, null, new RectF(dx, dy, width - dx, height - dy), new Paint(Paint.FILTER_BITMAP_FLAG));
        Bitmap half = Bitmap.createScaledBitmap(tile, w * 2, h * 2, true);
        Bitmap out = Bitmap.createScaledBitmap(half, w, h, true);
        cache.put(src, out);
        return out;
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        lens = null;
        glint.setShader(new RadialGradient(w * .16f, -dp * 5, Math.max(1f, Math.min(w * .38f, dp * 112)),
                Color.WHITE, 0x00ffffff, Shader.TileMode.CLAMP));
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth(), h = getHeight();
        float r = Math.min(radius, Math.min(w, h) * .5f);
        if (frost == null) align();
        if (frost != null) {
            Shader shader = frost;
            if (!failed && Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated()) {
                try {
                    if (lens == null) lens = Optics.create(frost, w, h, r, bend);
                    shader = lens;
                } catch (RuntimeException unavailable) { failed = true; }
            }
            image.setShader(shader);
            canvas.drawRoundRect(0, 0, w, h, r, r, image);
        }
        canvas.drawRoundRect(0, 0, w, h, r, r, veil);
        canvas.drawRoundRect(0, 0, w, h, r, r, glint);
    }

    @android.annotation.TargetApi(33)
    private static class Optics {
        private static final String CODE =
                "uniform shader paper; uniform float2 center; uniform float radius; uniform float bend;\n" +
                "half4 main(float2 xy) {\n" +
                "  float2 p = xy - center;\n" +
                "  float2 q = max(abs(p) - center + radius, 0.0);\n" +
                "  float t = smoothstep(0.18 * radius, radius, length(q));\n" +
                "  float2 n = sign(p) * q / max(length(q), 0.01);\n" +
                "  return paper.eval(xy - n * (bend * t));\n" +
                "}";
        static Shader create(BitmapShader paper, int w, int h, float radius, float bend) {
            RuntimeShader s = new RuntimeShader(CODE);
            s.setFloatUniform("center", w * .5f, h * .5f);
            s.setFloatUniform("radius", radius);
            s.setFloatUniform("bend", bend);
            bind(s, paper);
            return s;
        }
        static void bind(Shader lens, BitmapShader paper) {
            paper.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
            ((RuntimeShader) lens).setInputShader("paper", paper);
        }
    }
}
