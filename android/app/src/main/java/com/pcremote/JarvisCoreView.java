package com.pcremote;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;

/** Rotating 3D particle-mesh JARVIS core with deforming plasma surface. */
public class JarvisCoreView extends View {
    public static final int STATE_IDLE = 0, STATE_LISTENING = 1, STATE_RECOGNIZING = 2;
    public static final int STATE_THINKING = 3, STATE_EXECUTING = 4, STATE_SUCCESS = 5;
    public static final int STATE_ERROR = 6, STATE_SPEAKING = 7, STATE_OFFLINE = 8;

    private static final int[][] COLORS = {
            {78,224,255,166,112,255}, {66,235,255,92,172,255}, {102,178,255,217,239,255},
            {177,115,255,255,116,215}, {74,155,255,112,238,255}, {72,240,177,130,255,220},
            {255,91,116,255,164,176}, {203,104,255,75,226,255}, {113,127,151,87,99,120}
    };
    private static final int LATS = 23, LONS = 34, COUNT = LATS * LONS, EDGE_COUNT = COUNT * 2;
    private final float density;
    private final float[] phi = new float[COUNT], theta = new float[COUNT];
    private final float[] sx = new float[COUNT], sy = new float[COUNT], depth = new float[COUNT];
    private final int[] edgeA = new int[EDGE_COUNT], edgeB = new int[EDGE_COUNT];
    private final Paint pointPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint corePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private RadialGradient aura, nucleus;
    private int state = STATE_IDLE;
    private String stateLabel = "";
    private boolean running, attached;
    private float time, yaw, tilt = -0.28f, level, targetLevel;
    private long lastFrame, lastDraw;
    private float cx, cy, radius;

    public JarvisCoreView(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        setLayerType(LAYER_TYPE_HARDWARE, null);
        pointPaint.setStyle(Paint.Style.FILL);
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(Math.max(1f, density * 0.55f));
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeCap(Paint.Cap.ROUND);
        ringPaint.setStrokeWidth(Math.max(1f, density * 0.8f));
        glowPaint.setStyle(Paint.Style.FILL);
        corePaint.setStyle(Paint.Style.FILL);
        int edge = 0;
        for (int lat = 0; lat < LATS; lat++) {
            float p = (float) Math.PI * (lat + 0.5f) / LATS;
            for (int lon = 0; lon < LONS; lon++) {
                int i = lat * LONS + lon;
                phi[i] = p;
                theta[i] = (float) (Math.PI * 2.0 * lon / LONS);
                edgeA[edge] = i;
                edgeB[edge++] = lat * LONS + (lon + 1) % LONS;
                if (lat < LATS - 1) { edgeA[edge] = i; edgeB[edge++] = (lat + 1) * LONS + lon; }
            }
        }
    }

    public void setState(int newState) {
        int clamped = Math.max(0, Math.min(COLORS.length - 1, newState));
        if (state != clamped) { state = clamped; makeShaders(); invalidate(); }
    }
    public int getState() { return state; }
    public void setStateLabel(String label) { stateLabel = label == null ? "" : label; try { setContentDescription(stateLabel); } catch (Throwable ignored) { } }
    public void setRms(float rmsDb) { targetLevel = Math.max(0f, Math.min(1f, (rmsDb + 2f) / 12f)); }
    public void setRunning(boolean value) {
        if (running == value) return;
        running = value;
        if (running && attached) { lastFrame = 0L; postOnAnimation(frame); }
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); attached = true; if (running) { lastFrame = 0L; postOnAnimation(frame); } }
    @Override protected void onDetachedFromWindow() { attached = false; removeCallbacks(frame); super.onDetachedFromWindow(); }
    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh); cx = w * 0.5f; cy = h * 0.5f; radius = Math.min(w, h) * 0.335f; makeShaders();
    }

    private void makeShaders() {
        if (cx <= 0f || radius <= 0f) return;
        int[] c = COLORS[state];
        aura = new RadialGradient(cx, cy, radius * 1.72f,
                new int[]{Color.argb(92,c[0],c[1],c[2]), Color.argb(34,c[3],c[4],c[5]), Color.TRANSPARENT},
                new float[]{0f,0.48f,1f}, Shader.TileMode.CLAMP);
        nucleus = new RadialGradient(cx, cy, radius * 0.34f,
                new int[]{Color.WHITE, Color.argb(235,c[0],c[1],c[2]), Color.argb(80,c[3],c[4],c[5]), Color.TRANSPARENT},
                new float[]{0f,0.22f,0.58f,1f}, Shader.TileMode.CLAMP);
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
                    case STATE_LISTENING: speed = 0.62f; break;
                    case STATE_RECOGNIZING: speed = 0.90f; break;
                    case STATE_THINKING: speed = 0.72f; break;
                    case STATE_EXECUTING: speed = 1.35f; break;
                    case STATE_SPEAKING: speed = 1.05f; break;
                    case STATE_ERROR: speed = 0.55f; break;
                    default: speed = 0.34f; break;
                }
                time += dt * speed; yaw += dt * (0.32f + speed * 0.22f);
                tilt = -0.28f + 0.12f * (float) Math.sin(time * 0.31f);
                level += (targetLevel - level) * Math.min(1f, dt * 10f);
                targetLevel *= 1f - Math.min(1f, dt * 2.4f);
            }
            if (now - lastDraw >= 28_000_000L) { lastDraw = now; invalidate(); }
            postOnAnimation(this);
        }
    };

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (radius <= 0f) return;
        int[] c = COLORS[state];
        if (aura == null || nucleus == null) makeShaders();
        glowPaint.setShader(aura);
        canvas.drawCircle(cx, cy, radius * 1.72f, glowPaint);
        float wave = 0.025f + level * 0.08f + (state == STATE_THINKING || state == STATE_SPEAKING ? 0.035f : 0f);
        float cosYaw = (float) Math.cos(yaw), sinYaw = (float) Math.sin(yaw);
        float cosTilt = (float) Math.cos(tilt), sinTilt = (float) Math.sin(tilt);
        for (int i = 0; i < COUNT; i++) {
            float p = phi[i], t = theta[i];
            float r = 1f + wave * (float) Math.sin(p * 5f + time * 2.1f)
                    + wave * 0.55f * (float) Math.sin(t * 4f - time * 1.7f + p * 2f);
            float x = r * (float) Math.sin(p) * (float) Math.cos(t);
            float y = r * (float) Math.cos(p);
            float z = r * (float) Math.sin(p) * (float) Math.sin(t);
            float x1 = x * cosYaw + z * sinYaw, z1 = -x * sinYaw + z * cosYaw;
            float y1 = y * cosTilt - z1 * sinTilt, z2 = y * sinTilt + z1 * cosTilt;
            float perspective = 1f / (1.78f - z2 * 0.42f);
            sx[i] = cx + x1 * radius * perspective; sy[i] = cy + y1 * radius * perspective; depth[i] = z2;
        }
        for (int e = 0; e < EDGE_COUNT; e += 2) {
            int a = edgeA[e], b = edgeB[e];
            float d = (depth[a] + depth[b]) * 0.5f;
            if (d < -0.34f) continue;
            int alpha = (int) (16f + 32f * (d + 1f) * 0.5f);
            linePaint.setColor(Color.argb(alpha,c[0],c[1],c[2]));
            canvas.drawLine(sx[a], sy[a], sx[b], sy[b], linePaint);
        }
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < COUNT; i++) {
                float d = depth[i];
                if ((pass == 0 && d >= 0f) || (pass == 1 && d < 0f)) continue;
                float front = (d + 1f) * 0.5f;
                int alpha = (int) (45f + 190f * front * front);
                int cr = (int) (c[0] + (c[3] - c[0]) * front);
                int cg = (int) (c[1] + (c[4] - c[1]) * front);
                int cb = (int) (c[2] + (c[5] - c[2]) * front);
                pointPaint.setColor(Color.argb(alpha,cr,cg,cb));
                canvas.drawCircle(sx[i], sy[i], Math.max(density * 0.72f, (0.95f + front * 1.65f) * density), pointPaint);
            }
        }
        corePaint.setShader(nucleus);
        canvas.drawCircle(cx, cy, radius * 0.34f * (0.84f + 0.16f * (float) Math.sin(time * 2.3f)), corePaint);
        float rr = radius * (1.13f + 0.025f * (float) Math.sin(time * 1.2f));
        ringPaint.setColor(Color.argb(72,c[0],c[1],c[2]));
        canvas.drawArc(cx-rr,cy-rr,cx+rr,cy+rr,(float)Math.toDegrees(yaw),118f,false,ringPaint);
        ringPaint.setColor(Color.argb(62,c[3],c[4],c[5]));
        canvas.drawArc(cx-rr,cy-rr,cx+rr,cy+rr,(float)Math.toDegrees(yaw)+188f,74f,false,ringPaint);
    }
}
