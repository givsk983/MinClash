package io.minclash.app;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Choreographer;
import android.view.View;
import java.util.Random;

/** Minimal dual-layer snowfall and top ambient winter glow driven by Choreographer. */
final class SnowfallView extends View {
    enum Layer { BACKGROUND, FOREGROUND }

    enum Mode {
        OFF("off", "关闭"),
        SUBTLE("subtle", "微雪"),
        SNOW("snow", "飘雪");

        static final String PREFERENCE = "snow_atmosphere";
        private static final String LAST_INTENSITY = "snow_last_intensity";
        final String value;
        final String label;

        Mode(String value, String label) {
            this.value = value;
            this.label = label;
        }

        static Mode current(Context context) {
            String saved = context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
                .getString(PREFERENCE, SUBTLE.value);
            for (Mode mode : values()) {
                if (mode.value.equals(saved)) return mode;
            }
            return SUBTLE;
        }

        static Mode intensity(Context context) {
            Mode mode = current(context);
            if (mode != OFF) return mode;
            String last = context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
                .getString(LAST_INTENSITY, SUBTLE.value);
            return SNOW.value.equals(last) ? SNOW : SUBTLE;
        }

        static void save(Context context, Mode mode) {
            var edit = context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE).edit();
            if (mode != OFF) edit.putString(LAST_INTENSITY, mode.value);
            edit.putString(PREFERENCE, mode.value).apply();
        }
    }

    private static final int MAX_FLAKES = 44;
    private static final float TWO_PI = (float) (Math.PI * 2.0);

    private final Layer layer;
    private final float density;
    private final boolean light;
    private final Random random;
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint flakePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF dstRect = new RectF();

    private final float[] x = new float[MAX_FLAKES];
    private final float[] y = new float[MAX_FLAKES];
    private final float[] radius = new float[MAX_FLAKES];
    private final float[] vy = new float[MAX_FLAKES];
    private final float[] vx = new float[MAX_FLAKES];
    private final float[] swayAmp = new float[MAX_FLAKES];
    private final float[] swayFreq = new float[MAX_FLAKES];
    private final float[] swayPhase = new float[MAX_FLAKES];
    private final float[] baseAlpha = new float[MAX_FLAKES];
    private final boolean[] coolTint = new boolean[MAX_FLAKES];

    private Bitmap spritePrimary;
    private Bitmap spriteCool;

    private Mode mode = Mode.SUBTLE;
    private int activeCount;
    private boolean active;
    private boolean motionReduced;
    private boolean running;
    private boolean seeded;
    private long lastFrameNanos;
    private float elapsed;
    private float targetEmphasis = 1f;
    private float displayedEmphasis = 1f;
    private float glowCenterY;
    private float glowRadius;

    private final Choreographer.FrameCallback frameCallback = new Choreographer.FrameCallback() {
        @Override public void doFrame(long frameTimeNanos) {
            if (!running) return;
            float dt = lastFrameNanos == 0L ? 0.016f : (frameTimeNanos - lastFrameNanos) * 1e-9f;
            lastFrameNanos = frameTimeNanos;
            if (dt < 0f) dt = 0f;
            else if (dt > 0.05f) dt = 0.05f;
            step(dt);
            invalidate();
            if (targetEmphasis < 1f) Choreographer.getInstance().postFrameCallbackDelayed(this, 25);
            else Choreographer.getInstance().postFrameCallback(this);
        }
    };

    SnowfallView(Context context, Layer layer) {
        super(context);
        this.layer = layer;
        this.density = getResources().getDisplayMetrics().density;
        this.light = AppUi.isLightMode();
        this.random = new Random(layer == Layer.BACKGROUND ? 0x5E0B1A7L : 0xF0E6A23L);
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void setMode(Mode next) {
        mode = next == null ? Mode.OFF : next;
        if (mode == Mode.OFF) {
            activeCount = 0;
        } else if (layer == Layer.BACKGROUND) {
            activeCount = mode == Mode.SUBTLE ? 26 : 42;
        } else {
            activeCount = mode == Mode.SUBTLE ? 6 : 11;
        }
        if (layer == Layer.BACKGROUND) rebuildGlowShader();
        syncVisibilityAndRun();
        invalidate();
    }

    void setActive(boolean active) {
        this.active = active;
        syncVisibilityAndRun();
    }

    void setEmphasis(float value) {
        float clamped = value <= 0f ? 0f : value >= 1f ? 1f : value;
        targetEmphasis = clamped;
        if (!running) {
            displayedEmphasis = clamped;
            invalidate();
        }
    }

    private boolean checkReducedMotion() {
        ContentResolver resolver = getContext().getContentResolver();
        float scale = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        if (scale <= 0f) return true;
        PowerManager power = getContext().getSystemService(PowerManager.class);
        return power != null && power.isPowerSaveMode();
    }

    private void syncVisibilityAndRun() {
        motionReduced = checkReducedMotion();
        int desired = (mode == Mode.OFF || (motionReduced && layer == Layer.FOREGROUND)) ? GONE : VISIBLE;
        if (getVisibility() != desired) setVisibility(desired);
        updateRunning();
    }

    private void updateRunning() {
        boolean shouldRun = mode != Mode.OFF
            && !motionReduced
            && active
            && hasWindowFocus()
            && isAttachedToWindow()
            && getWindowVisibility() == VISIBLE
            && isShown();
        if (shouldRun && !running) {
            running = true;
            lastFrameNanos = 0L;
            Choreographer.getInstance().postFrameCallback(frameCallback);
        } else if (!shouldRun && running) {
            running = false;
            lastFrameNanos = 0L;
            Choreographer.getInstance().removeFrameCallback(frameCallback);
        }
    }

    private void rebuildGlowShader() {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0 || mode == Mode.OFF) {
            glowPaint.setShader(null);
            return;
        }
        glowCenterY = -Math.min(h * 0.06f, 48f * density);
        glowRadius = Math.max(w * 0.92f, 280f * density);
        int[] colors;
        float[] stops;
        if (!light) {
            if (mode == Mode.SUBTLE) {
                colors = new int[] {0x16C4DCFF, 0x079EC5FA, 0x009EC5FA};
                stops = new float[] {0f, 0.50f, 1f};
            } else {
                colors = new int[] {0x20C4DCFF, 0x0B9EC5FA, 0x009EC5FA};
                stops = new float[] {0f, 0.52f, 1f};
            }
        } else {
            if (mode == Mode.SUBTLE) {
                colors = new int[] {0x4EC8DFF8, 0x1FDCEAF8, 0x00DCEAF8};
                stops = new float[] {0f, 0.54f, 1f};
            } else {
                colors = new int[] {0x6AC8DFF8, 0x2DDCEAF8, 0x00DCEAF8};
                stops = new float[] {0f, 0.56f, 1f};
            }
        }
        glowPaint.setShader(new RadialGradient(w * 0.5f, glowCenterY, glowRadius,
            colors, stops, Shader.TileMode.CLAMP));
    }

    private void ensureSprites() {
        int size = Math.max(16, Math.min(48, Math.round(16f * density)));
        if (spritePrimary == null || spritePrimary.isRecycled()) {
            int[] colors = light
                ? new int[] {0xEC78A4D4, 0xB88BB4DE, 0x369EC2E8, 0x009EC2E8}
                : new int[] {0xFFFFFFFF, 0xE8F4FAFF, 0x45CEE6FF, 0x00CEE6FF};
            float[] stops = light
                ? new float[] {0f, 0.38f, 0.72f, 1f}
                : new float[] {0f, 0.34f, 0.70f, 1f};
            spritePrimary = createGlowSprite(size, colors, stops);
        }
        if (spriteCool == null || spriteCool.isRecycled()) {
            int[] colors = light
                ? new int[] {0xDC91A7C2, 0x9CA5BACF, 0x28B2C5D9, 0x00B2C5D9}
                : new int[] {0xF5DCEEFF, 0xBCCAE4FF, 0x36A8CCF5, 0x00A8CCF5};
            float[] stops = light
                ? new float[] {0f, 0.40f, 0.74f, 1f}
                : new float[] {0f, 0.38f, 0.72f, 1f};
            spriteCool = createGlowSprite(size, colors, stops);
        }
    }

    private static Bitmap createGlowSprite(int size, int[] colors, float[] stops) {
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        float half = size * 0.5f;
        paint.setShader(new RadialGradient(half, half, half, colors, stops, Shader.TileMode.CLAMP));
        canvas.drawCircle(half, half, half, paint);
        return bitmap;
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        updateRunning();
    }

    private void seedFlakes(int w, int h) {
        for (int i = 0; i < MAX_FLAKES; i++) {
            float d = random.nextFloat();
            x[i] = random.nextFloat() * w;
            y[i] = random.nextFloat() * h;
            if (layer == Layer.BACKGROUND) {
                radius[i] = (2.1f + 2.5f * d) * density;
                vy[i] = (13f + 16f * d) * density;
                vx[i] = (1.5f + 3.5f * d) * density;
                swayAmp[i] = (3.5f + 5.5f * d) * density;
                swayFreq[i] = 0.45f + 0.50f * random.nextFloat();
                baseAlpha[i] = light ? (0.24f + 0.28f * d) : (0.20f + 0.36f * d);
            } else {
                radius[i] = (3.6f + 2.8f * d) * density;
                vy[i] = (22f + 18f * d) * density;
                vx[i] = (3.0f + 4.5f * d) * density;
                swayAmp[i] = (6.5f + 7.5f * d) * density;
                swayFreq[i] = 0.40f + 0.45f * random.nextFloat();
                baseAlpha[i] = light ? (0.14f + 0.14f * d) : (0.14f + 0.18f * d);
            }
            swayPhase[i] = random.nextFloat() * TWO_PI;
            coolTint[i] = random.nextFloat() < 0.45f;
        }
        seeded = true;
    }

    private void step(float dt) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0 || !seeded) return;
        elapsed += dt;
        float diff = targetEmphasis - displayedEmphasis;
        if (Math.abs(diff) <= 0.002f) {
            displayedEmphasis = targetEmphasis;
        } else {
            displayedEmphasis += diff * Math.min(1f, dt * 8f);
        }
        for (int i = 0; i < activeCount; i++) {
            float r = radius[i];
            float nx = x[i] + (vx[i] + swayAmp[i] * (float) Math.sin(elapsed * swayFreq[i] + swayPhase[i])) * dt;
            float ny = y[i] + vy[i] * dt;
            if (nx < -r) nx = w + r;
            else if (nx > w + r) nx = -r;
            if (ny - r > h) {
                ny = -r - random.nextFloat() * 20f * density;
                nx = random.nextFloat() * w;
                swayPhase[i] = random.nextFloat() * TWO_PI;
            }
            x[i] = nx;
            y[i] = ny;
        }
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0) {
            if (!seeded) {
                seedFlakes(w, h);
            } else if (oldw > 0 && oldh > 0) {
                float sx = w / (float) oldw;
                float sy = h / (float) oldh;
                for (int i = 0; i < MAX_FLAKES; i++) {
                    x[i] *= sx;
                    y[i] *= sy;
                }
            }
            if (layer == Layer.BACKGROUND) rebuildGlowShader();
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        if (mode == Mode.OFF) return;
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        if (layer == Layer.BACKGROUND && glowPaint.getShader() != null) {
            int glowAlpha = Math.round(255f * (0.55f + 0.45f * displayedEmphasis));
            if (glowAlpha > 0) {
                glowPaint.setAlpha(glowAlpha);
                float bottom = Math.min(h, glowRadius + glowCenterY);
                if (bottom > 0f) canvas.drawRect(0f, 0f, w, bottom, glowPaint);
            }
        }

        if (motionReduced || activeCount <= 0 || !seeded) return;
        ensureSprites();
        float topFade = 24f * density;
        float bottomFade = (layer == Layer.FOREGROUND ? 112f : 92f) * density;
        for (int i = 0; i < activeCount; i++) {
            float py = y[i];
            float topFactor = py < topFade ? Math.max(0f, py / topFade) : 1f;
            float distBottom = h - py;
            float bottomFactor = distBottom < bottomFade ? Math.max(0f, distBottom / bottomFade) : 1f;
            float edge = topFactor * bottomFactor;
            int alpha = Math.round(255f * baseAlpha[i] * displayedEmphasis * edge);
            if (alpha <= 1) continue;
            flakePaint.setAlpha(alpha);
            float r = radius[i];
            float px = x[i];
            dstRect.set(px - r, py - r, px + r, py + r);
            canvas.drawBitmap(coolTint[i] ? spriteCool : spritePrimary, null, dstRect, flakePaint);
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        syncVisibilityAndRun();
    }

    @Override protected void onDetachedFromWindow() {
        running = false;
        lastFrameNanos = 0L;
        Choreographer.getInstance().removeFrameCallback(frameCallback);
        // Previously submitted rendering commands can still reference these bitmaps.
        spritePrimary = spriteCool = null;
        super.onDetachedFromWindow();
    }

    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        updateRunning();
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        updateRunning();
    }
}
