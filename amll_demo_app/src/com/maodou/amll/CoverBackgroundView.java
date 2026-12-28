package com.maodou.amll;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.View;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Native port of AMLL packages/core/src/bg-render/mesh-renderer (MeshGradientRenderer).
 *
 * 1. cover -> 32x32, per-pixel contrast 0.4 -> saturate 3.0 -> contrast 1.7 -> brightness 0.75,
 *    then box blur (radius 2, quality 4) — same as bg-render/img.ts.
 * 2. BHP bicubic Hermite mesh from the 5x5 control point preset (cp-presets.ts #0, subdiv 50
 *    upstream) with vertex positions and uv from the Hermite patch (mesh.vert.glsl).
 * 3. per frame the fragment shader rotates uv around (0.2, 0.2) by angle = uTime * 2 and
 *    samples the texture with MIRRORED_REPEAT, then applies the vignette mask
 *    0.6 + smoothstep(0.8, 0.3, dist) * 0.4.
 *
 * Instead of Skia drawVertices (which fills triangles by winding and therefore drops the
 * folded parts of the mesh), the mesh is rasterised once into a per-screen-pixel (u,v) map;
 * every frame just rotates + mirrors + samples the 32x32 texture in that low-res space
 * (e.g. 120x200) and uploads the bitmap.  This matches the GL pipeline exactly and avoids
 * drawing ~10k triangles per frame on the CPU.
 */
public class CoverBackgroundView extends View {
    private static final int TEX_SIZE = 32;
    private static final int CP_W = 5, CP_H = 5;
    private static final int SUB_DIV = 16;              // upstream 50; 16 keeps the uv map accurate
    private static final float ANCHOR = 0.2f;            // shader rotates around (0.2, 0.2)

    private static final int MAP_W = 300, MAP_H = 500;  // low-res uv map (screen aspect)

    /** Control point preset #0 from cp-presets.ts: x, y, uRotDeg, vRotDeg, uPow, vPow. */
    private static final float[] PRESET = {
            -1f, -1f, 0f, 0f, 1f, 1f,
            -0.5f, -1f, 0f, 0f, 1f, 1f,
            0f, -1f, 0f, 0f, 1f, 1f,
            0.5f, -1f, 0f, 0f, 1f, 1f,
            1f, -1f, 0f, 0f, 1f, 1f,
            -1f, -0.5f, 0f, 0f, 1f, 1f,
            -0.5f, -0.5f, 0f, 0f, 1f, 1f,
            -0.0052029684413368305f, -0.6131420587090777f, 0f, 0f, 1f, 1f,
            0.5884227308309977f, -0.3990805107556692f, 0f, 0f, 1f, 1f,
            1f, -0.5f, 0f, 0f, 1f, 1f,
            -1f, 0f, 0f, 0f, 1f, 1f,
            -0.4210024670505933f, -0.11895058380429502f, 0f, 0f, 1f, 1f,
            -0.1019613423315412f, -0.023812118047224606f, 0f, -47f, 0.629f, 0.849f,
            0.40275125660925437f, -0.06345314544600389f, 0f, 0f, 1f, 1f,
            1f, 0f, 0f, 0f, 1f, 1f,
            -1f, 0.5f, 0f, 0f, 1f, 1f,
            0.06801958477287173f, 0.5205913248960121f, -31f, -45f, 1f, 1f,
            0.21446469120128908f, 0.29331610114301043f, 6f, -56f, 0.566f, 1.321f,
            0.5f, 0.5f, 0f, 0f, 1f, 1f,
            1f, 0.5f, 0f, 0f, 1f, 1f,
            -1f, 1f, 0f, 0f, 1f, 1f,
            -0.31378372841550195f, 1f, 0f, 0f, 1f, 1f,
            0.26153633255328046f, 1f, 0f, 0f, 1f, 1f,
            0.5f, 1f, 0f, 0f, 1f, 1f,
            1f, 1f, 0f, 0f, 1f, 1f,
    };

    /** Hermite patch basis from BHPMesh (column-major Mat4.fromValues(...)). */
    private static final float[] H = {2, -2, 1, 1, -3, 3, -2, -1, 0, 0, 1, 0, 1, 0, 0, 0};
    private static final float[] HT = transpose(H);

    private int[] texPx = new int[TEX_SIZE * TEX_SIZE];
    private float[] mapU, mapV;        // per pixel of the MAP_W x MAP_H uv map
    private int[] framePx = new int[MAP_W * MAP_H];
    private Bitmap frameBmp;
    private final Paint blitPaint = new Paint();
    private final Rect dst = new Rect();

    private float flowSpeed = 1f;      // react BackgroundRender default flowSpeed = 2
    // ---------- customization ----------
    private float brightness = 1f;
    private float saturation = 1f;
    private float vignette = 1f;
    private int tintColor = 0xffffffff;
    private float tintAmount = 0f;
    private float frameTime = 0f;
    private long lastFrameMs = 0;
    private boolean running = false;
    private boolean ready = false;
    private boolean dirty = true;

    public CoverBackgroundView(Context c) {
        super(c);
        setBackgroundColor(0);
        blitPaint.setFilterBitmap(true);
        frameBmp = Bitmap.createBitmap(MAP_W, MAP_H, Bitmap.Config.ARGB_8888);
        buildMeshAndUvMap();
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            long now = SystemClock.uptimeMillis();
            float delta = lastFrameMs == 0 ? 0 : (now - lastFrameMs);
            lastFrameMs = now;
            if (delta > 250) delta = 250;
            if (ready) {
                frameTime += delta * flowSpeed;
                dirty = true;
            }
            invalidate();
            postOnAnimation(this);
        }
    };

    public void setFlowSpeed(float s) { flowSpeed = s; }

    public void setBrightness(float b) { brightness = Math.max(0.1f, Math.min(2.5f, b)); dirty = true; invalidate(); }
    public void setSaturation(float s) { saturation = Math.max(0f, Math.min(3f, s)); dirty = true; invalidate(); }
    public void setVignette(float v) { vignette = Math.max(0f, Math.min(1.5f, v)); dirty = true; invalidate(); }
    public void setTint(int color, float amount) {
        tintColor = color;
        tintAmount = Math.max(0f, Math.min(1f, amount));
        dirty = true; invalidate();
    }
    public float getBrightness() { return brightness; }
    public float getSaturation() { return saturation; }
    public float getVignette() { return vignette; }
    public float getTintAmount() { return tintAmount; }

    /**
     * Extracts up to {@code count} dominant colours from the processed cover texture
     * (ARGB, opaque, brightened so they read well as text colours).
     * Each colour is contrast-adjusted against the cover's average brightness, so a
     * large flat-colour cover does not produce text that disappears into the background.
     */
    public int[] palette(int count) {
        int[] counts = new int[512];
        int[] sr = new int[512], sg = new int[512], sb = new int[512];
        for (int i = 0; i < texPx.length; i++) {
            int c = texPx[i];
            int r = (c >> 16) & 0xff, g = (c >> 8) & 0xff, b = c & 0xff;
            int bucket = ((r >> 5) << 6) | ((g >> 5) << 3) | (b >> 5);
            counts[bucket]++;
            sr[bucket] += r; sg[bucket] += g; sb[bucket] += b;
        }
        float bgLum = coverLuminance();
        boolean[] used = new boolean[512];
        int[] out = new int[Math.max(1, count)];
        int n = 0;
        for (int k = 0; k < out.length; k++) {
            int best = -1, bestCount = 0;
            for (int i = 0; i < 512; i++) {
                if (used[i] || counts[i] == 0) continue;
                if (counts[i] > bestCount) { bestCount = counts[i]; best = i; }
            }
            if (best < 0) break;
            used[best] = true;
            int c = bestCount;
            int r = sr[best] / c, g = sg[best] / c, b = sb[best] / c;
            int col = brighten(0xff000000 | (r << 16) | (g << 8) | b, 0.72f);
            col = ensureContrast(col, bgLum);
            // skip near-duplicate colours (a flat cover otherwise yields 4 copies)
            boolean dup = false;
            for (int j = 0; j < n; j++) {
                if (colorDistance(out[j], col) < 60) { dup = true; break; }
            }
            if (dup) continue;
            out[n++] = col;
        }
        if (n == 0) return new int[] { 0xffffffff };
        int[] trimmed = new int[n];
        System.arraycopy(out, 0, trimmed, 0, n);
        return trimmed;
    }

    private static int colorDistance(int a, int b) {
        int dr = ((a >> 16) & 0xff) - ((b >> 16) & 0xff);
        int dg = ((a >> 8) & 0xff) - ((b >> 8) & 0xff);
        int db = (a & 0xff) - (b & 0xff);
        return Math.abs(dr) + Math.abs(dg) + Math.abs(db);
    }

    /** Average relative luminance (0..1) of the processed cover texture. */
    private float coverLuminance() {
        float sum = 0f;
        for (int c : texPx) {
            sum += relLum((c >> 16) & 0xff, (c >> 8) & 0xff, c & 0xff);
        }
        return sum / Math.max(1, texPx.length);
    }

    private static float relLum(int r, int g, int b) {
        return 0.2126f * lin(r) + 0.7152f * lin(g) + 0.0722f * lin(b);
    }

    private static float lin(int c) {
        float v = c / 255f;
        return v <= 0.03928f ? v / 12.92f : (float) Math.pow((v + 0.055) / 1.055, 2.4);
    }

    /**
     * Pushes a text colour away from the background luminance until the WCAG contrast ratio
     * reaches at least 3.0, keeping its hue (simply scales the sRGB channels).
     */
    private static int ensureContrast(int color, float bgLum) {
        int r = (color >> 16) & 0xff, g = (color >> 8) & 0xff, b = color & 0xff;
        float lum = relLum(r, g, b);
        float contrast = (Math.max(lum, bgLum) + 0.05f) / (Math.min(lum, bgLum) + 0.05f);
        if (contrast >= 3.0f) return color;
        // brighten when the background is dark, darken when it is light
        float target = bgLum < 0.5f ? 3.0f * (bgLum + 0.05f) - 0.05f
                : (bgLum + 0.05f) / 3.0f - 0.05f;
        target = Math.max(0f, Math.min(1f, target));
        // binary search the channel scale that reaches the target luminance
        float lo = 0f, hi = 6f;
        for (int i = 0; i < 20; i++) {
            float mid = (lo + hi) * 0.5f;
            int rr = Math.min(255, Math.round(r * mid));
            int gg = Math.min(255, Math.round(g * mid));
            int bb = Math.min(255, Math.round(b * mid));
            float l = relLum(rr, gg, bb);
            if (l < target) lo = mid; else hi = mid;
        }
        // near-white target: make sure the colour actually becomes readable (not clamped)
        float k = (lo + hi) * 0.5f;
        int rr = Math.min(255, Math.round(r * k));
        int gg = Math.min(255, Math.round(g * k));
        int bb = Math.min(255, Math.round(b * k));
        // if scaling cannot reach the target (e.g. pure dark hue on dark background),
        // fall back to white/black
        if (relLum(rr, gg, bb) < target - 0.02f) {
            return bgLum < 0.5f ? 0xffffffff : 0xff000000;
        }
        return 0xff000000 | (rr << 16) | (gg << 8) | bb;
    }

    /** Scales the colour up so its brightest channel is at least {@code minLum}. */
    private static int brighten(int color, float minLum) {
        int r = (color >> 16) & 0xff, g = (color >> 8) & 0xff, b = color & 0xff;
        float mx = Math.max(r, Math.max(g, b)) / 255f;
        if (mx > 0.001f && mx < minLum) {
            float k = minLum / mx;
            r = Math.min(255, Math.round(r * k));
            g = Math.min(255, Math.round(g * k));
            b = Math.min(255, Math.round(b * k));
        }
        return 0xff000000 | (r << 16) | (g << 8) | b;
    }

    public void pause() { running = false; }

    public void resume() {
        if (running) return;
        running = true;
        lastFrameMs = 0;
        postOnAnimation(tick);
    }

    /** Installs the processed 32x32 cover texture. */
    public void setCover(Bitmap processed32) {
        if (processed32 == null) return;
        int w = processed32.getWidth(), h = processed32.getHeight();
        if (w != TEX_SIZE || h != TEX_SIZE) {
            processed32 = Bitmap.createScaledBitmap(processed32, TEX_SIZE, TEX_SIZE, true);
        }
        processed32.getPixels(texPx, 0, TEX_SIZE, 0, 0, TEX_SIZE, TEX_SIZE);
        ready = true;
        dirty = true;
        if (!running) resume();
        invalidate();
    }

    // =====================================================================
    // cover pipeline (bg-render/img.ts)
    // =====================================================================
    public static Bitmap processCover(Bitmap src) {
        if (src == null) return null;
        Bitmap small = Bitmap.createScaledBitmap(src, TEX_SIZE, TEX_SIZE, true);
        int[] px = new int[TEX_SIZE * TEX_SIZE];
        small.getPixels(px, 0, TEX_SIZE, 0, 0, TEX_SIZE, TEX_SIZE);
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            float r = (c >> 16) & 0xff, g = (c >> 8) & 0xff, b = c & 0xff;
            r = (r - 128) * 0.4f + 128;
            g = (g - 128) * 0.4f + 128;
            b = (b - 128) * 0.4f + 128;
            float gray = r * 0.3f + g * 0.59f + b * 0.11f;
            r = gray * -2.0f + r * 3.0f;
            g = gray * -2.0f + g * 3.0f;
            b = gray * -2.0f + b * 3.0f;
            r = (r - 128) * 1.7f + 128;
            g = (g - 128) * 1.7f + 128;
            b = (b - 128) * 1.7f + 128;
            r *= 0.75f; g *= 0.75f; b *= 0.75f;
            px[i] = 0xff000000 | (clamp(r) << 16) | (clamp(g) << 8) | clamp(b);
        }
        boxBlur(px, TEX_SIZE, TEX_SIZE, 2, 4);
        Bitmap out = Bitmap.createBitmap(TEX_SIZE, TEX_SIZE, Bitmap.Config.ARGB_8888);
        out.setPixels(px, 0, TEX_SIZE, 0, 0, TEX_SIZE, TEX_SIZE);
        return out;
    }

    private static int clamp(float v) {
        int i = Math.round(v);
        return i < 0 ? 0 : (i > 255 ? 255 : i);
    }

    private static void boxBlur(int[] px, int w, int h, int radius, int quality) {
        int[] tmp = new int[w * h];
        for (int pass = 0; pass < quality; pass++) {
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int r = 0, g = 0, b = 0, n = 0;
                    for (int dx = -radius; dx <= radius; dx++) {
                        int xx = x + dx;
                        if (xx < 0) xx = 0; else if (xx >= w) xx = w - 1;
                        int c = px[y * w + xx];
                        r += (c >> 16) & 0xff; g += (c >> 8) & 0xff; b += c & 0xff; n++;
                    }
                    tmp[y * w + x] = ((r / n) << 16) | ((g / n) << 8) | (b / n);
                }
            }
            for (int x = 0; x < w; x++) {
                for (int y = 0; y < h; y++) {
                    int r = 0, g = 0, b = 0, n = 0;
                    for (int dy = -radius; dy <= radius; dy++) {
                        int yy = y + dy;
                        if (yy < 0) yy = 0; else if (yy >= h) yy = h - 1;
                        int c = tmp[yy * w + x];
                        r += (c >> 16) & 0xff; g += (c >> 8) & 0xff; b += c & 0xff; n++;
                    }
                    px[y * w + x] = 0xff000000 | ((r / n) << 16) | ((g / n) << 8) | (b / n);
                }
            }
        }
    }

    public static Bitmap downloadCover(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(12000);
        c.setReadTimeout(12000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36");
        c.setRequestProperty("Referer", "https://music.163.com/");
        InputStream in = c.getInputStream();
        Bitmap bmp = BitmapFactory.decodeStream(in);
        in.close();
        c.disconnect();
        return processCover(bmp);
    }

    // =====================================================================
    // mesh (BHPMesh) -> per-screen-pixel uv map
    // =====================================================================
    private void buildMeshAndUvMap() {
        int w = CP_W, h = CP_H, subDiv = SUB_DIV;
        int subDivM1 = subDiv - 1;
        int vertexWidth = (w - 1) * subDiv;
        int vertexHeight = (h - 1) * subDiv;
        int vertexCount = vertexWidth * vertexHeight;

        int cpCount = w * h;
        float[] locx = new float[cpCount], locy = new float[cpCount];
        float[] utx = new float[cpCount], uty = new float[cpCount];
        float[] vtx = new float[cpCount], vty = new float[cpCount];
        float uPower = 2f / (w - 1), vPower = 2f / (h - 1);
        for (int i = 0; i < cpCount; i++) {
            float ur = PRESET[i * 6 + 2] * (float) Math.PI / 180f;
            float vr = PRESET[i * 6 + 3] * (float) Math.PI / 180f;
            float up = uPower * PRESET[i * 6 + 4];
            float vp = vPower * PRESET[i * 6 + 5];
            locx[i] = PRESET[i * 6]; locy[i] = PRESET[i * 6 + 1];
            utx[i] = (float) Math.cos(ur) * up;
            uty[i] = (float) Math.sin(ur) * up;
            vtx[i] = -(float) Math.sin(vr) * vp;
            vty[i] = (float) Math.cos(vr) * vp;
        }

        float[] normPowers = new float[subDiv * 4];
        for (int i = 0; i < subDiv; i++) {
            float n = i / (float) subDivM1;
            normPowers[i * 4] = n * n * n;
            normPowers[i * 4 + 1] = n * n;
            normPowers[i * 4 + 2] = n;
            normPowers[i * 4 + 3] = 1f;
        }

        // uv-space vertex data (u,v in [0,1]) — positions are not needed for the map,
        // the screen-space grid is built straight from the uv interpolation in the
        // fragment shader: the quad covers the screen, so pixel (px,py) maps to clip
        // space and the mesh supplies (u,v) per vertex.
        float[] posX = new float[vertexCount], posY = new float[vertexCount];
        float[] uvX = new float[vertexCount], uvY = new float[vertexCount];
        float invTH = 1f / (subDivM1 * (w - 1));
        float invTW = 1f / (subDivM1 * (h - 1));

        float[] tempX = new float[16], tempY = new float[16];
        float[] v4 = new float[4];

        for (int x = 0; x < w - 1; x++) {
            for (int y = 0; y < h - 1; y++) {
                int p00 = y * w + x, p01 = (y + 1) * w + x;
                int p10 = y * w + (x + 1), p11 = (y + 1) * w + (x + 1);
                meshCoefficients(p00, p01, p10, p11, 0, tempX, locx, locy, utx, uty, vtx, vty);
                meshCoefficients(p00, p01, p10, p11, 1, tempY, locx, locy, utx, uty, vtx, vty);
                float[] accX = precompute(tempX);
                float[] accY = precompute(tempY);
                float sX = x / (float) (w - 1), sY = y / (float) (h - 1);
                int baseVx = y * subDiv, baseVy = x * subDiv;
                for (int u = 0; u < subDiv; u++) {
                    int uIdx = u * 4;
                    v4[0] = normPowers[uIdx]; v4[1] = normPowers[uIdx + 1];
                    v4[2] = normPowers[uIdx + 2]; v4[3] = normPowers[uIdx + 3];
                    float[] rx = transform4(v4, accX);
                    float[] ry = transform4(v4, accY);
                    for (int v = 0; v < subDiv; v++) {
                        int vIdx = v * 4;
                        float v0 = normPowers[vIdx], v1 = normPowers[vIdx + 1];
                        float v2 = normPowers[vIdx + 2], v3 = normPowers[vIdx + 3];
                        float px = v0 * rx[0] + v1 * rx[1] + v2 * rx[2] + v3 * rx[3];
                        float py = v0 * ry[0] + v1 * ry[1] + v2 * ry[2] + v3 * ry[3];
                        int idx = (baseVy + v) * vertexWidth + (baseVx + u);
                        posX[idx] = px; posY[idx] = py;
                        uvX[idx] = sX + v * invTH;
                        uvY[idx] = 1f - sY - u * invTW;
                    }
                }
            }
        }

        // rasterise the mesh triangles into the MAP_W x MAP_H grid; every pixel gets the
        // (u,v) of the last triangle that covers it (same "last wins" order as WebGL).
        mapU = new float[MAP_W * MAP_H];
        mapV = new float[MAP_W * MAP_H];
        java.util.Arrays.fill(mapU, Float.NaN);
        float aspect = (float) MAP_W / MAP_H;
        // aspect correction from mesh.vert.glsl on mesh positions
        for (int i = 0; i < vertexCount; i++) {
            if (aspect > 1f) posY[i] *= aspect; else posX[i] /= aspect;
        }
        for (int cy = 0; cy < vertexHeight - 1; cy++) {
            for (int cx = 0; cx < vertexWidth - 1; cx++) {
                int a = cy * vertexWidth + cx;
                rasterTri(a, a + 1, a + vertexWidth, posX, posY, uvX, uvY);
                rasterTri(a + 1, a + vertexWidth + 1, a + vertexWidth, posX, posY, uvX, uvY);
            }
        }
    }

    private void rasterTri(int i0, int i1, int i2, float[] px, float[] py, float[] ux, float[] uy) {
        float x0 = (px[i0] * 0.5f + 0.5f) * MAP_W, y0 = (1f - (py[i0] * 0.5f + 0.5f)) * MAP_H;
        float x1 = (px[i1] * 0.5f + 0.5f) * MAP_W, y1 = (1f - (py[i1] * 0.5f + 0.5f)) * MAP_H;
        float x2 = (px[i2] * 0.5f + 0.5f) * MAP_W, y2 = (1f - (py[i2] * 0.5f + 0.5f)) * MAP_H;
        float d = (y1 - y2) * (x0 - x2) + (x2 - x1) * (y0 - y2);
        if (Math.abs(d) < 1e-6f) return;
        float minx = Math.min(x0, Math.min(x1, x2)), maxx = Math.max(x0, Math.max(x1, x2));
        float miny = Math.min(y0, Math.min(y1, y2)), maxy = Math.max(y0, Math.max(y1, y2));
        int ix0 = Math.max(0, (int) Math.floor(minx)), ix1 = Math.min(MAP_W - 1, (int) Math.ceil(maxx));
        int iy0 = Math.max(0, (int) Math.floor(miny)), iy1 = Math.min(MAP_H - 1, (int) Math.ceil(maxy));
        float inv = 1f / d;
        for (int iy = iy0; iy <= iy1; iy++) {
            float fy = iy + 0.5f;
            for (int ix = ix0; ix <= ix1; ix++) {
                float fx = ix + 0.5f;
                float w0 = ((y1 - y2) * (fx - x2) + (x2 - x1) * (fy - y2)) * inv;
                float w1 = ((y2 - y0) * (fx - x2) + (x0 - x2) * (fy - y2)) * inv;
                float w2 = 1f - w0 - w1;
                if (w0 < 0f || w1 < 0f || w2 < 0f) continue;
                int k = iy * MAP_W + ix;
                mapU[k] = w0 * ux[i0] + w1 * ux[i1] + w2 * ux[i2];
                mapV[k] = w0 * uy[i0] + w1 * uy[i1] + w2 * uy[i2];
            }
        }
    }

    private static void meshCoefficients(int p00, int p01, int p10, int p11, int axis, float[] out,
                                         float[] locx, float[] locy, float[] utx, float[] uty,
                                         float[] vtx, float[] vty) {
        float[] l = axis == 0 ? locx : locy;
        float[] ut = axis == 0 ? utx : uty;
        float[] vt = axis == 0 ? vtx : vty;
        out[0] = l[p00]; out[1] = l[p01]; out[2] = vt[p00]; out[3] = vt[p01];
        out[4] = l[p10]; out[5] = l[p11]; out[6] = vt[p10]; out[7] = vt[p11];
        out[8] = ut[p00]; out[9] = ut[p01]; out[10] = 0; out[11] = 0;
        out[12] = ut[p10]; out[13] = ut[p11]; out[14] = 0; out[15] = 0;
    }

    private static float[] precompute(float[] m) {
        float[] out = transpose(m);
        out = mul(out, H);
        out = mul(HT, out);
        return out;
    }

    private static float[] transpose(float[] m) {
        float[] t = new float[16];
        for (int i = 0; i < 4; i++) for (int j = 0; j < 4; j++) t[j * 4 + i] = m[i * 4 + j];
        return t;
    }

    /** Column-major 4x4 multiply: c = a * b. */
    private static float[] mul(float[] a, float[] b) {
        float[] c = new float[16];
        for (int j = 0; j < 4; j++) {
            for (int i = 0; i < 4; i++) {
                float s = 0;
                for (int k = 0; k < 4; k++) s += a[k * 4 + i] * b[j * 4 + k];
                c[j * 4 + i] = s;
            }
        }
        return c;
    }

    /** Column-major Vec4.transformMat4. */
    private static float[] transform4(float[] v, float[] m) {
        float x = v[0], y = v[1], z = v[2], w = v[3];
        return new float[]{
                m[0] * x + m[4] * y + m[8] * z + m[12] * w,
                m[1] * x + m[5] * y + m[9] * z + m[13] * w,
                m[2] * x + m[6] * y + m[10] * z + m[14] * w,
                m[3] * x + m[7] * y + m[11] * z + m[15] * w};
    }

    // =====================================================================
    // per-frame shading: rotate uv around (0.2,0.2), mirror-sample, vignette
    // =====================================================================
    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!ready) return;
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (dirty) {
            dirty = false;
            shade();
        }
        dst.set(0, 0, w, h);
        canvas.drawBitmap(frameBmp, null, dst, blitPaint);
    }

    private void shade() {
        float uTime = frameTime / 10000f;   // upstream: frameTime / 10000
        float angle = uTime * 2f;           // (uTime + volume) * 2, volume = 0
        float sin = (float) Math.sin(angle), cos = (float) Math.cos(angle);
        int n = MAP_W * MAP_H;
        for (int i = 0; i < n; i++) {
            int ix = i % MAP_W, iy = i / MAP_W;
            float u = mapU[i];
            if (Float.isNaN(u)) { framePx[i] = 0xff000000; continue; }
            float v = mapV[i];
            float du = u - ANCHOR, dv = v - ANCHOR;
            float ru = cos * du - sin * dv;
            float rv = sin * du + cos * dv;
            int col = sampleBilinear(ru + 0.5f, rv + 0.5f);
            // vignette: mask = 0.6 + smoothstep(0.8, 0.3, dist) * 0.4 (scaled by the user's
            // vignette setting; 0 disables it entirely)
            float dx = u - 0.5f, dy = v - 0.5f;
            float dist = (float) Math.sqrt(dx * dx + dy * dy);
            float t = (0.8f - dist) / 0.5f;
            if (t < 0f) t = 0f; else if (t > 1f) t = 1f;
            float s = t * t * (3f - 2f * t);
            float mask = 1f - (1f - (0.6f + 0.4f * s)) * vignette;
            float r = (((col >> 16) & 0xff) * mask);
            float g = (((col >> 8) & 0xff) * mask);
            float b = ((col & 0xff) * mask);
            // brightness
            r *= brightness; g *= brightness; b *= brightness;
            // saturation (grey = 0.3r + 0.59g + 0.11b, same weights as upstream)
            if (saturation != 1f) {
                float grey = r * 0.3f + g * 0.59f + b * 0.11f;
                r = grey + (r - grey) * saturation;
                g = grey + (g - grey) * saturation;
                b = grey + (b - grey) * saturation;
            }
            // tint
            if (tintAmount > 0f) {
                float tr = ((tintColor >> 16) & 0xff);
                float tg = ((tintColor >> 8) & 0xff);
                float tb = (tintColor & 0xff);
                r = r * (1 - tintAmount) + (r * tr / 255f) * tintAmount * 2f;
                g = g * (1 - tintAmount) + (g * tg / 255f) * tintAmount * 2f;
                b = b * (1 - tintAmount) + (b * tb / 255f) * tintAmount * 2f;
            }
            // mesh.frag.glsl: dither = (gradientNoise(gl_FragCoord.xy) - 0.5) / 255 added to rgb,
            // to hide 8-bit banding in the smooth gradient (the visible "stripes").
            float d = (gradientNoise(ix + 0.5f, iy + 0.5f) - 0.5f) / 255f;
            r = clampf(r + d * 255f);
            g = clampf(g + d * 255f);
            b = clampf(b + d * 255f);
            framePx[i] = 0xff000000 | ((int) (r + 0.5f) << 16) | ((int) (g + 0.5f) << 8) | (int) (b + 0.5f);
        }
        frameBmp.setPixels(framePx, 0, MAP_W, 0, 0, MAP_W, MAP_H);
    }

    private static float clampf(float v) { return v < 0 ? 0 : (v > 255 ? 255 : v); }

    /** mesh.frag.glsl gradientNoise(): interleaved gradient noise on the pixel coordinate. */
    private static float gradientNoise(float x, float y) {
        float v = 52.9829189f * (x * 0.06711056f + y * 0.00583715f);
        return v - (float) Math.floor(v);
    }

    /** Bilinear sample of the 32x32 texture with GL MIRRORED_REPEAT wrapping on both axes. */
    private int sampleBilinear(float fu, float fv) {
        float x = mirror(fu) * TEX_SIZE - 0.5f;
        float y = mirror(fv) * TEX_SIZE - 0.5f;
        int x0 = (int) Math.floor(x), y0 = (int) Math.floor(y);
        float fx = x - x0, fy = y - y0;
        int xa = wrap(x0), xb = wrap(x0 + 1), ya = wrap(y0), yb = wrap(y0 + 1);
        int c00 = texPx[ya * TEX_SIZE + xa], c10 = texPx[ya * TEX_SIZE + xb];
        int c01 = texPx[yb * TEX_SIZE + xa], c11 = texPx[yb * TEX_SIZE + xb];
        int r = bilin(c00 >> 16 & 0xff, c10 >> 16 & 0xff, c01 >> 16 & 0xff, c11 >> 16 & 0xff, fx, fy);
        int g = bilin(c00 >> 8 & 0xff, c10 >> 8 & 0xff, c01 >> 8 & 0xff, c11 >> 8 & 0xff, fx, fy);
        int b = bilin(c00 & 0xff, c10 & 0xff, c01 & 0xff, c11 & 0xff, fx, fy);
        return 0xff000000 | (r << 16) | (g << 8) | b;
    }

    private static int bilin(int c00, int c10, int c01, int c11, float fx, float fy) {
        float a = c00 + (c10 - c00) * fx;
        float b = c01 + (c11 - c01) * fx;
        return Math.round(a + (b - a) * fy);
    }

    private static int wrap(int v) {
        int m = v % TEX_SIZE;
        if (m < 0) m += TEX_SIZE;
        return m;
    }

    /** GL MIRRORED_REPEAT fold of a normalized coordinate into [0,1). */
    private static float mirror(float v) {
        float m = v % 2f;
        if (m < 0) m += 2f;
        return m >= 1f ? 2f - m : m;
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        running = false;
        removeCallbacks(tick);
    }
}
