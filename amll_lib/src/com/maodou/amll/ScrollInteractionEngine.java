package com.maodou.amll;

/** Port of AMLL lyric-player/base/scroll.ts interaction engine (touch drag, inertia, wheel, boundaries). */
public class ScrollInteractionEngine {
    public interface Hooks {
        void onScrollUpdate(boolean isContinuous);
        void onInteractionStart(String type);
    }

    private static final double AUTO_ALIGN_RESUME_DELAY_MS = 500;
    private static final double WHEEL_IDLE_TIMEOUT_MS = 150;
    private static final double BASE_FRAME_DURATION = 1000.0 / 60.0;
    private static final double MAX_INERTIA_FRAME_DELTA_MS = 100;

    private double offset = 0;
    private double minOffset = 0, maxOffset = 0;

    private double tStartY = 0, tStartX = 0, tLastY = 0, tStartOffset = 0;
    private double tSpeed = 0;
    private long tLastTimestamp = 0;
    private boolean tIntentConfirmed = false;

    private boolean hadInertia = false, hadTimer = false, wasInteracting = false;

    private boolean hasInertia = false;
    private double inertiaSpeed = 0;
    private long inertiaLastFrame = 0;

    private long scrollEndTime = -1;
    private boolean isInteracting = false;
    private String activeInputType = null;
    private boolean hasWheelTimer = false;
    private long wheelTimerEnd = 0;

    private Hooks hooks;
    private long nowProvider = 0;

    public interface Clock { long now(); }
    private Clock clock;
    private boolean inertiaActive = false;

    public ScrollInteractionEngine(Clock clock, Hooks hooks) {
        this.clock = clock;
        this.hooks = hooks;
    }

    public double getOffset() { return offset; }
    public boolean isTouchInteractionActive() { return isInteracting && "touch".equals(activeInputType); }
    public boolean isInteracting() { return isInteracting; }

    private void startInteraction(String type) {
        scrollEndTime = -1;
        if (isInteracting && type.equals(activeInputType)) return;
        isInteracting = true;
        activeInputType = type;
        hooks.onInteractionStart(type);
    }

    private void endInteraction() {
        isInteracting = false;
        activeInputType = null;
        clearTimers();
        scrollEndTime = clock.now();
    }

    private void clearTimers() {
        inertiaActive = false;
        hasWheelTimer = false;
    }

    public void onTouchStart(double screenX, double screenY) {
        hadInertia = inertiaActive;
        hadTimer = hasWheelTimer;
        wasInteracting = isInteracting;
        clearTimers();
        tStartY = screenY; tStartX = screenX; tLastY = screenY;
        tStartOffset = offset; tLastTimestamp = clock.now(); tSpeed = 0; tIntentConfirmed = false;
    }

    public void onTouchMove(double screenX, double screenY) {
        double deltaY = screenY - tStartY;
        double deltaX = screenX - tStartX;
        if (!tIntentConfirmed) {
            if (Math.abs(deltaY) > 10 || Math.abs(deltaX) > 10) {
                tIntentConfirmed = true;
                startInteraction("touch");
            } else return;
        }
        offset = clampOffset(tStartOffset - (screenY - tStartY));
        long now = clock.now();
        double dt = now - tLastTimestamp;
        if (dt > 0) tSpeed = (screenY - tLastY) / dt;
        tLastY = screenY; tLastTimestamp = now;
        hooks.onScrollUpdate(true);
    }

    public void onTouchCancel() {
        if (!tIntentConfirmed) {
            if (hadInertia || hadTimer || wasInteracting) endInteraction();
            return;
        }
        tSpeed = 0; tStartY = 0;
        endInteraction();
    }

    public void onTouchEnd() {
        if (!tIntentConfirmed) {
            if (hadInertia || hadTimer || wasInteracting) endInteraction();
            return;
        }
        tIntentConfirmed = false; tStartY = 0;
        if (Math.abs(tSpeed) < 0.1) tSpeed = 0;
        if (Math.abs(tSpeed) > 0.05) {
            inertiaSpeed = tSpeed;
            inertiaActive = true;
            inertiaLastFrame = clock.now();
        } else {
            endInteraction();
        }
    }

    /** Call from the frame loop while an inertia animation is running. */
    public void stepInertia(long now) {
        if (!inertiaActive) return;
        double dt = now - inertiaLastFrame;
        inertiaLastFrame = now;
        if (dt <= 0 || dt > MAX_INERTIA_FRAME_DELTA_MS) return;
        if (Math.abs(inertiaSpeed) > 0.05) {
            offset -= inertiaSpeed * dt;
            offset = clampOffset(offset);
            double steps = dt / BASE_FRAME_DURATION;
            inertiaSpeed *= Math.pow(0.95, steps);
            hooks.onScrollUpdate(true);
        } else {
            inertiaActive = false;
            endInteraction();
        }
    }

    public boolean isInertiaActive() { return inertiaActive; }

    public void onWheel(double deltaY, boolean isPixelMode) {
        clearTimers();
        startInteraction("wheel");
        offset = clampOffset(offset + (isPixelMode ? deltaY : deltaY * 50));
        hooks.onScrollUpdate(false);
        hasWheelTimer = true;
        wheelTimerEnd = clock.now() + (long) WHEEL_IDLE_TIMEOUT_MS;
    }

    /** Call each frame to expire wheel idle timers. */
    public void stepTimers() {
        if (hasWheelTimer && clock.now() >= wheelTimerEnd) {
            hasWheelTimer = false;
            endInteraction();
        }
    }

    private double clampOffset(double val) {
        double min = Math.min(minOffset, maxOffset);
        double max = Math.max(minOffset, maxOffset);
        return Math.min(Math.max(val, min), max);
    }

    public boolean canResumeAutoAlign() {
        return scrollEndTime >= 0 && clock.now() - scrollEndTime >= AUTO_ALIGN_RESUME_DELAY_MS;
    }

    public double updateBoundary(double min, double max) {
        minOffset = Math.min(0, min);
        maxOffset = Math.max(0, max);
        offset = clampOffset(offset);
        return offset;
    }

    public void resetScroll(double targetOffset) {
        clearTimers();
        scrollEndTime = -1;
        isInteracting = false;
        activeInputType = null;
        tIntentConfirmed = false; tSpeed = 0; tStartY = 0; tLastY = 0; tLastTimestamp = 0;
        offset = clampOffset(targetOffset);
    }
}
