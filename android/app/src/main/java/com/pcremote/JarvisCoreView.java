package com.pcremote;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;

/** Dense, deforming 3D particle lattice with folded ridges and rim light. */
public class JarvisCoreView extends View {
    public static final int STATE_IDLE = 0, STATE_LISTENING = 1, STATE_RECOGNIZING = 2;
    public static final int STATE_THINKING = 3, STATE_EXECUTING = 4, STATE_SUCCESS = 5;
    public static final int STATE_ERROR = 6, STATE_SPEAKING = 7, STATE_OFFLINE = 8;

    private static final int LATS = 42, LONS = 88, COUNT = LATS * LONS;
    private static final int EDGE_COUNT = LATS * LONS * 2;
    private static final int DUST_COUNT = 180;

    private final float density;
    private final float[] phi = new float[COUNT];
    private final float[] theta = new float[COUNT];
    private final float[] sx = new float[COUNT];
    private final float[] sy = new float[COUNT];
    private final float[] depth = new float[COUNT];
    private final float[] light = new float[COUNT];
    private final int[] edgeA = new int[EDGE_COUNT];
    private final int[] edgeB = new int[EDGE_COUNT];
    private final float[] dustPhi = new float[DUST_COUNT];
    private final float[] dustTheta = new float[DUST_COUNT];
    private final float[] dustDrift = new float[DUST_COUNT];

    private final float[] batchA = new float[COUNT * 2];
    private final float[] batchB = new float[COUNT * 2];
    private final float[] batchC = new float[COUNT * 2];
    private final float[] batchD = new float[COUNT * 2];
    private final float[] batchE = new float[COUNT * 2];
    private final float[] dustPts = new float[DUST_COUNT * 2];

    private final Paint pointPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dustPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint flashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path backPath = new Path();
    private final Path midPath = new Path();
    private final Path frontPath = new Path();
    private final Path rimPath = new Path();
    private final Path rimTopPath = new Path();
    private final Path rimBottomPath = new Path();
    private final Path wispPath = new Path();

    private RadialGradient aura;
    private RadialGradient rimFlash;
    private int state = STATE_IDLE;
    private String stateLabel = "";
    private boolean running, attached;
    private float time, yaw, tilt = -0.22f, roll = -0.08f, level, targetLevel;
    private float pulse;
    private long lastFrame, lastDraw;
    private float cx, cy, radius;
    private int accentA = Color.rgb(91, 224, 255);
    private int accentB = Color.rgb(170, 111, 255);
    private int accentC = Color.rgb(255, 103, 197);

    public JarvisCoreView(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        setLayerType(LAYER_TYPE_HARDWARE, null);
        setWillNotDraw(false);
        pointPaint.setStyle(Paint.Style.STROKE);
        pointPaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);
        dustPaint.setStyle(Paint.Style.STROKE);
        dustPaint.setStrokeCap(Paint.Cap.ROUND);
        glowPaint.setStyle(Paint.Style.FILL);
        flashPaint.setStyle(Paint.Style.FILL);

        int edge = 0;
        for (int lat = 0; lat < LATS; lat++) {
            float p = (float) (-Math.PI * 0.5 + Math.PI * (lat + 0.5f) / LATS);
            for (int lon = 0; lon < LONS; lon++) {
                int i = lat * LONS + lon;
                phi[i] = p;
                theta[i] = (float) (Math.PI * 2.0 * lon / LONS);
                edgeA[edge] = i;
                edgeB[edge++] = lat * LONS + (lon + 1) % LONS;
                if (lat < LATS - 1) {
                    edgeA[edge] = i;
                    edgeB[edge++] = (lat + 1) * LONS + lon;
                }
            }
        }
        long seed = 0x4A4152564953L;
        for (int i = 0; i < DUST_COUNT; i++) {
            seed = seed * 6364136223846793005L + 1442695040888963407L;
            float a = ((seed >>> 11) & 0xFFFFFF) / 16777216f;
            seed = seed * 6364136223846793005L + 1442695040888963407L;
            float b = ((seed >>> 11) & 0xFFFFFF) / 16777216f;
            dustPhi[i] = (a - 0.5f) * (float) Math.PI;
            dustTheta[i] = b * (float) (Math.PI * 2.0);
            dustDrift[i] = 0.55f + 0.9f * (((seed >>> 8) & 0xFFFF) / 65535f);
        }
    }

    public void setState(int newState) {
        int clamped = Math.max(STATE_IDLE, Math.min(STATE_OFFLINE, newState));
        if (state != clamped) {
            state = clamped;
            pulse = 1f;
            makeShaders();
            invalidate();
        }
    }

    public int getState() { return state; }

    public void setStateLabel(String label) {
        stateLabel = label == null ? "" : label;
        try { setContentDescription(stateLabel); } catch (Throwable ignored) { }
    }

    public void setRms(float rmsDb) {
        targetLevel = Math.max(0f, Math.min(1f, (rmsDb + 2f) / 12f));
    }

    public void setAccentColors(int primary, int secondary, int tertiary) {
        accentA = primary;
        accentB = secondary;
        accentC = tertiary;
        makeShaders();
        invalidate();
    }

    public void setRunning(boolean value) {
        if (running == value) return;
        running = value;
        if (running && attached) {
            lastFrame = 0L;
            lastDraw = 0L;
            postOnAnimation(frame);
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        if (running) { lastFrame = 0L; postOnAnimation(frame); }
    }

    @Override protected void onDetachedFromWindow() {
        attached = false;
        removeCallbacks(frame);
        super.onDetachedFromWindow();
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        cx = w * 0.5f;
        cy = h * 0.5f;
        radius = Math.min(w, h) * 0.335f;
        makeShaders();
    }

    private void colorSet(int[] out) {
        switch (state) {
            case STATE_SUCCESS:
                out[0] = Color.rgb(80, 241, 190); out[1] = Color.rgb(78, 205, 255); out[2] = Color.rgb(160, 255, 220); break;
            case STATE_ERROR:
                out[0] = Color.rgb(255, 85, 125); out[1] = Color.rgb(255, 155, 100); out[2] = Color.rgb(255, 72, 72); break;
            case STATE_OFFLINE:
                out[0] = Color.rgb(102, 119, 146); out[1] = Color.rgb(75, 88, 112); out[2] = Color.rgb(87, 99, 122); break;
            case STATE_LISTENING:
                out[0] = blend(accentA, accentC, 0.16f); out[1] = accentB; out[2] = accentC; break;
            case STATE_SPEAKING:
                out[0] = accentA; out[1] = accentB; out[2] = accentC; break;
            case STATE_THINKING:
                out[0] = accentB; out[1] = accentC; out[2] = accentA; break;
            default:
                out[0] = accentA; out[1] = accentB; out[2] = accentC; break;
        }
    }

    private static int blend(int a, int b, float t) {
        t = Math.max(0f, Math.min(1f, t));
        return Color.rgb(
                Math.round(Color.red(a) * (1f - t) + Color.red(b) * t),
                Math.round(Color.green(a) * (1f - t) + Color.green(b) * t),
                Math.round(Color.blue(a) * (1f - t) + Color.blue(b) * t));
    }

    private void makeShaders() {
        if (cx <= 0f || radius <= 0f) return;
        int[] c = new int[3];
        colorSet(c);
        aura = new RadialGradient(cx, cy, radius * 1.44f,
                new int[]{Color.TRANSPARENT, Color.argb(7, Color.red(c[0]), Color.green(c[0]), Color.blue(c[0])),
                        Color.argb(15, Color.red(c[0]), Color.green(c[0]), Color.blue(c[0])),
                        Color.argb(22, Color.red(c[2]), Color.green(c[2]), Color.blue(c[2])),
                        Color.argb(7, Color.red(c[0]), Color.green(c[0]), Color.blue(c[0])), Color.TRANSPARENT},
                new float[]{0f, 0.36f, 0.60f, 0.72f, 0.82f, 1f}, Shader.TileMode.CLAMP);
        rimFlash = new RadialGradient(cx + radius * 0.24f, cy - radius * 0.48f, radius * 0.66f,
                new int[]{Color.argb(105, Color.red(c[0]), Color.green(c[0]), Color.blue(c[0])),
                        Color.argb(38, Color.red(c[1]), Color.green(c[1]), Color.blue(c[1])), Color.TRANSPARENT},
                new float[]{0f, 0.38f, 1f}, Shader.TileMode.CLAMP);
    }

    private final Runnable frame = new Runnable() {
        @Override public void run() {
            if (!running || !attached) return;
            long now = System.nanoTime();
            float dt = lastFrame == 0L ? 0.016f : Math.min(0.05f, (now - lastFrame) / 1_000_000_000f);
            lastFrame = now;
            boolean enabled = true;
            try { enabled = ValueAnimator.areAnimatorsEnabled(); } catch (Throwable ignored) { }
            if (enabled) {
                float speed;
                switch (state) {
                    case STATE_LISTENING: speed = 0.72f; break;
                    case STATE_RECOGNIZING: speed = 1.02f; break;
                    case STATE_THINKING: speed = 1.12f; break;
                    case STATE_EXECUTING: speed = 1.42f; break;
                    case STATE_SPEAKING: speed = 1.18f; break;
                    case STATE_ERROR: speed = 0.66f; break;
                    case STATE_OFFLINE: speed = 0.16f; break;
                    default: speed = 0.38f; break;
                }
                time += dt * speed;
                yaw += dt * (0.16f + speed * 0.20f);
                tilt = -0.22f + 0.10f * (float) Math.sin(time * 0.24f);
                roll = -0.08f + 0.08f * (float) Math.sin(time * 0.19f + 0.8f);
                level += (targetLevel - level) * Math.min(1f, dt * 9f);
                targetLevel *= 1f - Math.min(1f, dt * 2.2f);
                pulse *= 1f - Math.min(1f, dt * 2.6f);
            }
            if (now - lastDraw >= 24_000_000L) {
                lastDraw = now;
                invalidate();
            }
            postOnAnimation(this);
        }
    };

    private float shellRadius(float p, float t, float wave, float phase) {
        float envelope = 0.72f + 0.28f * (float) Math.cos(p);
        float large = (float) Math.sin(3f * t + p * 2.15f + time * 0.62f + phase) *
                (float) Math.cos(p * 2.9f - time * 0.27f + phase * 0.6f);
        float folds = (float) Math.sin(p * 9.5f + 1.18f * (float) Math.sin(t * 4f + time * 0.52f));
        float ridges = (float) Math.sin(p * 17f - t * 6f + time * 1.12f);
        float petals = (float) Math.sin(t * 7f + p * 4f - time * 0.34f + phase);
        float micro = (float) Math.sin(p * 25f + t * 9f - time * 1.48f);
        float r = 1f + wave * envelope * (0.34f * large + 0.36f * folds + 0.24f * ridges + 0.24f * petals + 0.07f * micro);
        float gather = Math.max(0f, -p / 1.45f);
        r -= wave * 0.16f * gather * (0.55f + 0.45f * (float) Math.sin(t * 9f + time));
        return r;
    }

    private void drawRimGlow(Canvas canvas, Path path, int color, float strength) {
        linePaint.setColor(Color.argb((int) (16f * strength), Color.red(color), Color.green(color), Color.blue(color)));
        linePaint.setStrokeWidth(Math.max(3f, density * 7.2f));
        canvas.drawPath(path, linePaint);
        linePaint.setColor(Color.argb((int) (40f * strength), Color.red(color), Color.green(color), Color.blue(color)));
        linePaint.setStrokeWidth(Math.max(2f, density * 3.4f));
        canvas.drawPath(path, linePaint);
        linePaint.setColor(Color.argb(Math.min(255, (int) (116f * strength)), Color.red(color), Color.green(color), Color.blue(color)));
        linePaint.setStrokeWidth(Math.max(1f, density * 1.0f));
        canvas.drawPath(path, linePaint);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (radius <= 0f) return;
        int[] c = new int[3];
        colorSet(c);
        if (aura == null || rimFlash == null) makeShaders();

        glowPaint.setShader(aura);
        canvas.drawCircle(cx, cy, radius * 1.44f, glowPaint);
        flashPaint.setShader(rimFlash);
        canvas.drawCircle(cx + radius * 0.24f, cy - radius * 0.48f, radius * 0.66f, flashPaint);

        float wave;
        switch (state) {
            case STATE_LISTENING: wave = 0.185f + 0.11f * level; break;
            case STATE_RECOGNIZING: wave = 0.17f; break;
            case STATE_THINKING: wave = 0.25f + 0.025f * (float) Math.sin(time * 2.1f); break;
            case STATE_EXECUTING: wave = 0.205f; break;
            case STATE_SUCCESS: wave = 0.17f + 0.03f * pulse; break;
            case STATE_ERROR: wave = 0.15f + 0.04f * (float) Math.abs(Math.sin(time * 8f)); break;
            case STATE_SPEAKING: wave = 0.195f + 0.12f * level; break;
            case STATE_OFFLINE: wave = 0.05f; break;
            default: wave = 0.15f + 0.018f * (float) Math.sin(time * 0.8f); break;
        }
        wave += pulse * 0.035f;
        float cosYaw = (float) Math.cos(yaw), sinYaw = (float) Math.sin(yaw);
        float cosTilt = (float) Math.cos(tilt), sinTilt = (float) Math.sin(tilt);
        float cosRoll = (float) Math.cos(roll), sinRoll = (float) Math.sin(roll);
        float stretch = state == STATE_SPEAKING ? 1f + 0.035f * level : 1f;
        float squeeze = state == STATE_SPEAKING ? 1f - 0.025f * level : 1f;
        final float lx = -0.34f, ly = -0.58f, lz = 0.74f;

        for (int i = 0; i < COUNT; i++) {
            float p = phi[i];
            float t = theta[i] + 0.12f * (float) Math.sin(p * 2.2f + time * 0.3f);
            float r = shellRadius(p, t, wave, 0f);
            float cp = (float) Math.cos(p);
            float x = r * cp * (float) Math.cos(t) * stretch;
            float y = r * (float) Math.sin(p) * squeeze;
            float z = r * cp * (float) Math.sin(t);
            float x1 = x * cosYaw + z * sinYaw;
            float z1 = -x * sinYaw + z * cosYaw;
            float y1 = y * cosTilt - z1 * sinTilt;
            float z2 = y * sinTilt + z1 * cosTilt;
            float x2 = x1 * cosRoll - y1 * sinRoll;
            float y2 = x1 * sinRoll + y1 * cosRoll;
            float perspective = 1f / (1.84f - z2 * 0.40f);
            sx[i] = cx + x2 * radius * perspective;
            sy[i] = cy + y2 * radius * perspective;
            depth[i] = z2;
            float nx = x / Math.max(0.01f, r), ny = y / Math.max(0.01f, r), nz = z / Math.max(0.01f, r);
            light[i] = Math.max(0f, nx * lx + ny * ly + nz * lz);
        }

        backPath.reset(); midPath.reset(); frontPath.reset(); rimPath.reset(); rimTopPath.reset(); rimBottomPath.reset();
        float rimLimit = radius * 0.76f;
        for (int e = 0; e < EDGE_COUNT; e += 2) {
            int a = edgeA[e], b = edgeB[e];
            float d = (depth[a] + depth[b]) * 0.5f;
            float dx = (sx[a] + sx[b]) * 0.5f - cx;
            float dy = (sy[a] + sy[b]) * 0.5f - cy;
            float radial = (float) Math.sqrt(dx * dx + dy * dy);
            Path path;
            if (radial > rimLimit) {
                path = rimPath;
                float midY = (sy[a] + sy[b]) * 0.5f;
                Path colored = midY < cy - radius * 0.10f ? rimTopPath : (midY > cy + radius * 0.12f ? rimBottomPath : rimPath);
                colored.moveTo(sx[a], sy[a]);
                colored.lineTo(sx[b], sy[b]);
            }
            else if (d < -0.28f) path = backPath;
            else if (d < 0.28f) path = midPath;
            else path = frontPath;
            if (!(radial > rimLimit)) {
                path.moveTo(sx[a], sy[a]);
                path.lineTo(sx[b], sy[b]);
            }
        }
        // Inner folds stay dark and delicate; light lives mostly on the deformed outer rim.
        linePaint.setColor(Color.argb(13, Color.red(c[1]), Color.green(c[1]), Color.blue(c[1])));
        linePaint.setStrokeWidth(Math.max(1f, density * 0.36f));
        canvas.drawPath(backPath, linePaint);
        linePaint.setColor(Color.argb(22, Color.red(c[0]), Color.green(c[0]), Color.blue(c[0])));
        linePaint.setStrokeWidth(Math.max(1f, density * 0.48f));
        canvas.drawPath(midPath, linePaint);
        linePaint.setColor(Color.argb(30, Color.red(c[0]), Color.green(c[0]), Color.blue(c[0])));
        linePaint.setStrokeWidth(Math.max(1f, density * 0.60f));
        canvas.drawPath(frontPath, linePaint);

        // Organic filaments fold through the hollow interior; they break the regular grid
        // pattern and give the shell the swirling, cloth-like character of a plasma nebula.
        wispPath.reset();
        for (int k = 0; k < 24; k++) {
            float baseP = -1.18f + 2.36f * k / 23f;
            boolean started = false;
            for (int j = 0; j <= 54; j++) {
                float t = (float) (Math.PI * 2.0 * j / 54f);
                float p = baseP + 0.20f * (float) Math.sin(t * 3f + time * 0.42f + k * 1.71f)
                        + 0.09f * (float) Math.sin(t * 7f - time * 0.78f + k);
                float r = shellRadius(p, t, wave * 0.86f, 0.35f) * 0.975f;
                float cp = (float) Math.cos(p);
                float x = r * cp * (float) Math.cos(t), y = r * (float) Math.sin(p), z = r * cp * (float) Math.sin(t);
                float x1 = x * cosYaw + z * sinYaw, z1 = -x * sinYaw + z * cosYaw;
                float y1 = y * cosTilt - z1 * sinTilt, z2 = y * sinTilt + z1 * cosTilt;
                float x2 = x1 * cosRoll - y1 * sinRoll, y2 = x1 * sinRoll + y1 * cosRoll;
                if (z2 < -0.38f) { started = false; continue; }
                float persp = 1f / (1.84f - z2 * 0.40f);
                float px = cx + x2 * radius * persp, py = cy + y2 * radius * persp;
                if (!started) { wispPath.moveTo(px, py); started = true; }
                else wispPath.lineTo(px, py);
            }
        }
        linePaint.setColor(Color.argb(34, Color.red(c[1]), Color.green(c[1]), Color.blue(c[1])));
        linePaint.setStrokeWidth(Math.max(1f, density * 0.58f));
        canvas.drawPath(wispPath, linePaint);
        wispPath.reset();
        for (int k = 0; k < 13; k++) {
            float baseT = (float) (Math.PI * 2.0 * k / 13f);
            boolean started = false;
            for (int j = 0; j <= 46; j++) {
                float p = -1.42f + 2.84f * j / 46f;
                float t = baseT + 0.26f * (float) Math.sin(p * 5f - time * 0.36f + k * 1.4f);
                float r = shellRadius(p, t, wave * 0.82f, 0.7f) * 0.955f;
                float cp = (float) Math.cos(p);
                float x = r * cp * (float) Math.cos(t), y = r * (float) Math.sin(p), z = r * cp * (float) Math.sin(t);
                float x1 = x * cosYaw + z * sinYaw, z1 = -x * sinYaw + z * cosYaw;
                float y1 = y * cosTilt - z1 * sinTilt, z2 = y * sinTilt + z1 * cosTilt;
                float x2 = x1 * cosRoll - y1 * sinRoll, y2 = x1 * sinRoll + y1 * cosRoll;
                if (z2 < -0.30f) { started = false; continue; }
                float persp = 1f / (1.84f - z2 * 0.40f);
                float px = cx + x2 * radius * persp, py = cy + y2 * radius * persp;
                if (!started) { wispPath.moveTo(px, py); started = true; }
                else wispPath.lineTo(px, py);
            }
        }
        linePaint.setColor(Color.argb(23, Color.red(c[0]), Color.green(c[0]), Color.blue(c[0])));
        linePaint.setStrokeWidth(Math.max(1f, density * 0.48f));
        canvas.drawPath(wispPath, linePaint);

        drawRimGlow(canvas, rimTopPath, c[0], 1.0f);
        drawRimGlow(canvas, rimBottomPath, c[2], 1.12f);
        drawRimGlow(canvas, rimPath, c[1], 0.92f);

        int na = 0, nb = 0, nc = 0, nd = 0, ne = 0;
        for (int i = 0; i < COUNT; i++) {
            float dx = sx[i] - cx, dy = sy[i] - cy;
            float radial = (float) Math.sqrt(dx * dx + dy * dy) / radius;
            if (radial > 0.84f) {
                if (sy[i] < cy - radius * 0.10f) { batchD[nd++] = sx[i]; batchD[nd++] = sy[i]; }
                else if (sy[i] > cy + radius * 0.12f) { batchE[ne++] = sx[i]; batchE[ne++] = sy[i]; }
                else { batchD[nd++] = sx[i]; batchD[nd++] = sy[i]; }
            } else if (radial > 0.62f && depth[i] > -0.18f) {
                // The interior is deliberately hollow: only sparse, dim points remain.
                batchC[nc++] = sx[i]; batchC[nc++] = sy[i];
            } else if (depth[i] > 0.30f && light[i] > 0.38f && ((i * 37) % 11 == 0)) {
                batchB[nb++] = sx[i]; batchB[nb++] = sy[i];
            }
        }
        pointPaint.setStrokeWidth(Math.max(1f, density * 0.48f));
        pointPaint.setColor(Color.argb(24, Color.red(c[1]), Color.green(c[1]), Color.blue(c[1])));
        if (na > 0) canvas.drawPoints(batchA, 0, na, pointPaint);
        pointPaint.setStrokeWidth(Math.max(1f, density * 0.62f));
        pointPaint.setColor(Color.argb(54, Color.red(c[1]), Color.green(c[1]), Color.blue(c[1])));
        if (nb > 0) canvas.drawPoints(batchB, 0, nb, pointPaint);
        pointPaint.setStrokeWidth(Math.max(1f, density * 0.72f));
        pointPaint.setColor(Color.argb(62, Color.red(c[0]), Color.green(c[0]), Color.blue(c[0])));
        if (nc > 0) canvas.drawPoints(batchC, 0, nc, pointPaint);
        pointPaint.setStrokeWidth(Math.max(1f, density * 0.96f));
        pointPaint.setColor(Color.argb(220, Math.min(255, Color.red(c[0]) + 38), Math.min(255, Color.green(c[0]) + 38), Math.min(255, Color.blue(c[0]) + 38)));
        if (nd > 0) canvas.drawPoints(batchD, 0, nd, pointPaint);
        pointPaint.setColor(Color.argb(220, Math.min(255, Color.red(c[2]) + 30), Math.min(255, Color.green(c[2]) + 30), Math.min(255, Color.blue(c[2]) + 30)));
        if (ne > 0) canvas.drawPoints(batchE, 0, ne, pointPaint);

        float dustWave = wave * 0.78f + 0.035f;
        int dcount = 0;
        for (int i = 0; i < DUST_COUNT; i++) {
            float p = dustPhi[i] + 0.05f * (float) Math.sin(time * dustDrift[i] + i);
            float t = dustTheta[i] + time * 0.025f * dustDrift[i];
            float r = shellRadius(p, t, dustWave, 0.25f) * (1.015f + 0.025f * (float) Math.sin(i * 1.7f + time * 0.7f));
            float cp = (float) Math.cos(p);
            float x = r * cp * (float) Math.cos(t);
            float y = r * (float) Math.sin(p);
            float z = r * cp * (float) Math.sin(t);
            float x1 = x * cosYaw + z * sinYaw, z1 = -x * sinYaw + z * cosYaw;
            float y1 = y * cosTilt - z1 * sinTilt, z2 = y * sinTilt + z1 * cosTilt;
            float x2 = x1 * cosRoll - y1 * sinRoll, y2 = x1 * sinRoll + y1 * cosRoll;
            float perspective = 1f / (1.84f - z2 * 0.40f);
            float px = cx + x2 * radius * perspective, py = cy + y2 * radius * perspective;
            float radial = (float) Math.sqrt((px - cx) * (px - cx) + (py - cy) * (py - cy));
            if (radial > radius * 0.72f && z2 > -0.5f) {
                dustPts[dcount++] = px;
                dustPts[dcount++] = py;
            }
        }
        dustPaint.setStrokeWidth(Math.max(1f, density * 0.72f));
        dustPaint.setColor(Color.argb(92, Color.red(c[0]), Color.green(c[0]), Color.blue(c[0])));
        if (dcount > 0) canvas.drawPoints(dustPts, 0, dcount, dustPaint);

        float gx = cx + radius * 0.43f, gy = cy - radius * 0.46f;
        pointPaint.setStrokeWidth(Math.max(1.2f, density * 1.45f));
        pointPaint.setColor(Color.argb(150, 255, 255, 255));
        canvas.drawPoint(gx, gy, pointPaint);
        pointPaint.setStrokeWidth(Math.max(1f, density * 0.9f));
        pointPaint.setColor(Color.argb(85, Color.red(c[0]), Color.green(c[0]), Color.blue(c[0])));
        canvas.drawPoints(new float[]{gx - density * 6f, gy + density * 3f, gx + density * 3f, gy - density * 6f}, 0, 4, pointPaint);
    }
}

