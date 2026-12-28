package com.maodou.amll;

/** Port of AMLL lyric-player/base/spring.ts getPosYSpringPolicy. */
public final class SpringPolicy {
    private static final double SLOW_STIFFNESS = 90, SLOW_DAMPING = 15;
    private static final double MEDIUM_STIFFNESS = 140, MEDIUM_DAMPING = 22;
    private static final double MIN_INTERVAL = 100, MAX_INTERVAL = 800;
    private static final double MIN_STIFFNESS = 170, MAX_STIFFNESS = 220;
    private static final double DAMPING_MULTIPLIER = 2.2;
    private static final double INTERVAL_EXPONENT = 0.2;

    public static void apply(Spring posY, boolean isSeeking, boolean isInterludeActive,
                             boolean hasInterval, double intervalMs, boolean isEndOfSong) {
        double stiffness, damping;
        if (isSeeking || isInterludeActive) {
            stiffness = SLOW_STIFFNESS; damping = SLOW_DAMPING;
        } else if (isEndOfSong) {
            stiffness = MEDIUM_STIFFNESS; damping = MEDIUM_DAMPING;
        } else if (!hasInterval) {
            stiffness = SLOW_STIFFNESS; damping = SLOW_DAMPING;
        } else {
            double clamped = Math.min(Math.max(intervalMs, MIN_INTERVAL), MAX_INTERVAL);
            double ratio = 1 - (clamped - MIN_INTERVAL) / (MAX_INTERVAL - MIN_INTERVAL);
            ratio = Math.pow(ratio, INTERVAL_EXPONENT);
            stiffness = MIN_STIFFNESS + ratio * (MAX_STIFFNESS - MIN_STIFFNESS);
            damping = Math.sqrt(stiffness) * DAMPING_MULTIPLIER;
        }
        posY.updateParams(1.0, damping, stiffness, false, 0);
    }
}
