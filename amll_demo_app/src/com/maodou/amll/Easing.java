package com.maodou.amll;

/** Cubic bezier easing matching CSS cubic-bezier(x1,y1,x2,y2). */
public final class Easing {
    public interface Fn { double at(double x); }

    public static Fn bezier(final double x1, final double y1, final double x2, final double y2) {
        return new Fn() {
            public double at(double x) {
                if (x <= 0) return 0;
                if (x >= 1) return 1;
                double lo = 0, hi = 1, t = x;
                for (int i = 0; i < 16; i++) {
                    double cx = 3 * x1, bx = 3 * (x2 - x1) - cx, ax = 1 - cx - bx;
                    double cur = ((ax * t + bx) * t + cx) * t;
                    double err = cur - x;
                    if (Math.abs(err) < 1e-6) break;
                    if (err > 0) hi = t; else lo = t;
                    double d = (3 * ax * t + 2 * bx) * t + cx;
                    double nt = d > 1e-6 ? t - err / d : (lo + hi) / 2;
                    if (nt < lo || nt > hi) nt = (lo + hi) / 2;
                    t = nt;
                }
                double cy = 3 * y1, by = 3 * (y2 - y1) - cy, ay = 1 - cy - by;
                return ((ay * t + by) * t + cy) * t;
            }
        };
    }

    public static double clamp01(double x) { return x < 0 ? 0 : (x > 1 ? 1 : x); }
    public static double clamp(double x, double min, double max) { return Math.min(Math.max(x, min), max); }
    public static double clampPositive(double x) { return Math.max(0, x); }

    public static final Fn EASE_OUT = bezier(0.0, 0.0, 0.58, 1.0);
    public static final Fn EASE = bezier(0.25, 0.1, 0.25, 1.0);
}
