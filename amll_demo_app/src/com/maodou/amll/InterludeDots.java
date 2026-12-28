package com.maodou.amll;

/** Port of AMLL lyric-player/base/interlude-dots.ts (三颗间奏点演出状态机). */
public class InterludeDots {
    private static final double DOT3_TRAILING_MS = 750;
    private static final double EXIT_PHASE1_MS = 750;
    private static final double EXIT_PHASE2_MS = 250;
    private static final double EXIT_TOTAL_MS = EXIT_PHASE1_MS + EXIT_PHASE2_MS;
    private static final double EXIT_FADE_MS = 250;
    private static final double DISMISS_FADE_MS = 150;
    private static final double ENTER_HOLD_MS = 500;
    private static final double ENTER_FADE_MS = 180;
    private static final double DOT_ENTER_FADE_MS = 750;
    private static final double DOT_ENTER_STAGGER_MS = 80;
    private static final double DOT_ENTER_TOTAL_MS = 2 * DOT_ENTER_STAGGER_MS + DOT_ENTER_FADE_MS;
    private static final double BREATHE_BASE_PERIOD_MS = 4000;
    private static final double FALLBACK_HOLD_THRESHOLD_MS = 3000;
    private static final double BREATHE_MAX_SCALE = 1.25;
    private static final double BREATHE_MIN_SCALE = 0.4;
    private static final double DOT_INACTIVE_OPACITY = 0.2;
    private static final double DOT_ACTIVE_OPACITY = 0.9;
    private static final int DOT_COUNT = 3;

    private static final Easing.Fn lightingEasing = Easing.bezier(0.56, 0.01, 0.45, 1);
    private static final Easing.Fn enterFadeEasing = Easing.bezier(0.59, 0.02, 0.07, 1);
    private static final Easing.Fn exitPhase1Easing = Easing.bezier(0.14, 0.06, 0.25, 1);
    private static final Easing.Fn exitPhase2Easing = Easing.bezier(0.29, 0.03, 1, 0.38);
    private static final Easing.Fn exitFadeEasing = Easing.bezier(0.43, 0.08, 0.83, 0.31);

    private static final int PHASE_IDLE = 0, PHASE_PERFORMING = 1, PHASE_FADING = 2;
    private static final int MODE_BREATHE = 0, MODE_FALLBACK_HOLD = 1;

    public double left = 0, top = 0;
    public final Spring posY = new Spring(0);
    private boolean shouldSnapPosY = true;

    public double currentTime = 0;
    private boolean playing = true;
    private int phase = PHASE_IDLE;
    private int mode = MODE_BREATHE;
    private double fadeElapsedMs = 0;
    private double fadeInitialOpacity = 0;
    private double startTime = 0, endTime = 0, anchorTime = 0;
    private double delayEndMs = 0, bodyEndMs = 0, totalEndMs = 0;
    private double breathePeriodMs = BREATHE_BASE_PERIOD_MS;
    private double segmentMs = 0;
    private double dot3DurationMs = 0;
    private double dot3Target = 0;

    // snapshot
    public boolean isActive = false;
    public final double[] dotOpacities = new double[] {0, 0, 0};
    public double scale = 1;
    public double opacity = 0;

    // ===== Momentum / UI flags =====
    public boolean visible = false;

    public boolean setInterlude(double s, double e, double curTime, boolean forceReset, int anchorLineIndex) {
        boolean isSame = startTime == s && endTime == e;
        if (!forceReset && isSame && phase != PHASE_FADING) return phase == PHASE_PERFORMING;

        startTime = s; endTime = e;
        currentTime = curTime; // caller always passes current time in this port
        if (forceReset) {
            anchorTime = currentTime;
            delayEndMs = ENTER_HOLD_MS;
        } else {
            anchorTime = startTime;
            delayEndMs = anchorLineIndex == -1 ? 0 : ENTER_HOLD_MS;
        }
        double remainingMs = Math.max(0, endTime - anchorTime);
        double bodyMs = remainingMs - delayEndMs - EXIT_TOTAL_MS;
        if (bodyMs < DOT_ENTER_TOTAL_MS) {
            hidePerformance();
            return false;
        }
        bodyEndMs = delayEndMs + bodyMs;
        totalEndMs = bodyEndMs + EXIT_TOTAL_MS;

        if (bodyMs < FALLBACK_HOLD_THRESHOLD_MS) {
            mode = MODE_FALLBACK_HOLD;
            dot3Target = 1.0;
        } else {
            mode = MODE_BREATHE;
            double breatheCycles = Math.max(1, Math.floor(bodyMs / BREATHE_BASE_PERIOD_MS));
            breathePeriodMs = bodyMs / breatheCycles;
            segmentMs = Math.round((bodyMs + DOT3_TRAILING_MS) / DOT_COUNT);
            dot3DurationMs = bodyMs - segmentMs * 2;
            dot3Target = dot3DurationMs / segmentMs;
        }
        phase = PHASE_PERFORMING;
        shouldSnapPosY = true;
        visible = true;
        return true;
    }

    public void clearInterlude(boolean immediate) {
        startTime = 0; endTime = 0;
        dismiss(immediate);
    }

    public void dismiss(boolean immediate) {
        if (phase == PHASE_IDLE) return;
        if (immediate || !playing) { hidePerformance(); return; }
        if (phase == PHASE_FADING) return;
        if (opacity <= 0) { hidePerformance(); return; }
        fadeElapsedMs = 0;
        fadeInitialOpacity = opacity;
        phase = PHASE_FADING;
    }

    public void setTransform(double l, double t, boolean immediate) {
        left = l; top = t;
        boolean shouldAnimate = !immediate && phase != PHASE_IDLE && !shouldSnapPosY;
        if (shouldAnimate) posY.setTargetPosition(t);
        else { shouldSnapPosY = false; posY.setPosition(t); }
        update(0);
    }

    public void pause() { playing = false; if (phase == PHASE_FADING) hidePerformance(); }
    public void resume() { playing = true; }
    public void syncClock(double t) { currentTime = t; }
    public boolean isPhaseIdle() { return phase == PHASE_IDLE; }

    public void update(double delta) {
        if (phase == PHASE_IDLE) return;
        if (phase == PHASE_FADING) {
            fadeElapsedMs += delta;
            double progress = Easing.clamp01(fadeElapsedMs / DISMISS_FADE_MS);
            if (progress >= 1) { hidePerformance(); return; }
            opacity = fadeInitialOpacity * (1 - exitFadeEasing.at(progress));
            isActive = true;
            posY.update(delta);
            return;
        }
        if (playing) currentTime += delta;
        double elapsed = Math.max(0, currentTime - anchorTime);
        resolveSnapshot(elapsed);
        posY.update(delta);
        if (!isActive) { phase = PHASE_IDLE; visible = false; }
    }

    private void hidePerformance() {
        phase = PHASE_IDLE;
        isActive = false;
        visible = false;
        scale = 1; opacity = 0;
        dotOpacities[0] = dotOpacities[1] = dotOpacities[2] = 0;
    }

    private void resolveSnapshot(double elapsedMs) {
        if (elapsedMs >= totalEndMs) {
            isActive = false; scale = 1; opacity = 0;
            dotOpacities[0] = dotOpacities[1] = dotOpacities[2] = 0;
            return;
        }
        isActive = true;
        if (elapsedMs < delayEndMs) {
            opacity = 0; scale = 1;
            dotOpacities[0] = dotOpacities[1] = dotOpacities[2] = 0;
            return;
        }
        double internalMs = elapsedMs - delayEndMs;

        if (elapsedMs >= bodyEndMs) {
            double exitElapsed = elapsedMs - bodyEndMs;
            double fadeT = Easing.clamp01((exitElapsed - (EXIT_TOTAL_MS - EXIT_FADE_MS)) / EXIT_FADE_MS);
            opacity = enterOpacity(internalMs) * (1 - exitFadeEasing.at(fadeT));
            if (exitElapsed < EXIT_PHASE1_MS) {
                scale = 1 + exitPhase1Easing.at(exitElapsed / EXIT_PHASE1_MS) * (BREATHE_MAX_SCALE - 1);
            } else {
                double phase2T = Easing.clamp01((exitElapsed - EXIT_PHASE1_MS) / EXIT_PHASE2_MS);
                scale = BREATHE_MAX_SCALE - exitPhase2Easing.at(phase2T) * (BREATHE_MAX_SCALE - BREATHE_MIN_SCALE);
            }
            double trailing = Easing.clamp01(exitElapsed / DOT3_TRAILING_MS);
            writeDotOpacities(internalMs, 1, 1, dot3Target + (1 - dot3Target) * trailing);
            return;
        }

        opacity = enterOpacity(internalMs);
        if (mode == MODE_FALLBACK_HOLD) {
            scale = 1;
            writeDotOpacities(internalMs, 1, 1, 1);
            return;
        }
        double cycleT = (internalMs % breathePeriodMs) / breathePeriodMs;
        double progress = breathingProgress(cycleT);
        scale = progress <= 0.5
                ? 1 + (progress / 0.5) * (BREATHE_MAX_SCALE - 1)
                : BREATHE_MAX_SCALE - ((progress - 0.5) / 0.5) * (BREATHE_MAX_SCALE - 1);
        writeDotOpacities(internalMs,
                computeDotFraction(0, segmentMs, internalMs, 1),
                computeDotFraction(segmentMs, segmentMs, internalMs, 1),
                computeDotFraction(segmentMs * 2, dot3DurationMs, internalMs, dot3Target));
    }

    private void writeDotOpacities(double internalMs, double f0, double f1, double f2) {
        dotOpacities[0] = dotOpacity(f0) * dotEnterAlpha(0, internalMs);
        dotOpacities[1] = dotOpacity(f1) * dotEnterAlpha(1, internalMs);
        dotOpacities[2] = dotOpacity(f2) * dotEnterAlpha(2, internalMs);
    }

    private static double breathingProgress(double t) {
        if (t <= 0) return 0;
        if (t >= 1) return 1;
        double angle = 4.0 * Math.PI * t;
        double s = Math.sin(angle), c = Math.cos(angle);
        return t - 0.084 * s + 0.008 * (1 - c) + 0.0046 * s * (c - s);
    }

    private static double dotOpacity(double fraction) {
        return DOT_INACTIVE_OPACITY + (DOT_ACTIVE_OPACITY - DOT_INACTIVE_OPACITY) * Easing.clamp01(fraction);
    }

    private static double enterOpacity(double internalMs) {
        return enterFadeEasing.at(Easing.clamp01(internalMs / ENTER_FADE_MS));
    }

    private static double dotEnterAlpha(int index, double internalMs) {
        double t = Easing.clamp01((internalMs - index * DOT_ENTER_STAGGER_MS) / DOT_ENTER_FADE_MS);
        return t * t;
    }

    private static double computeDotFraction(double startDelay, double duration, double internalMs, double target) {
        if (internalMs <= startDelay) return 0;
        double localT = (internalMs - startDelay) / duration;
        return lightingEasing.at(Easing.clamp01(localT)) * target;
    }
}
