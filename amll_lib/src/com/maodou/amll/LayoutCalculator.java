package com.maodou.amll;

/** Port of AMLL lyric-player/base/layout.ts (prefix sums, focal metrics, per-line render instructions). */
public class LayoutCalculator {
    public static final int ANCHOR_TOP = 0, ANCHOR_CENTER = 1, ANCHOR_BOTTOM = 2;

    public static class Config {
        public int alignAnchor = ANCHOR_CENTER;
        public double alignPosition = 0.35;
        public double overscanPx = 300;
    }

    public static class FocalTarget {
        public static final int TYPE_LINE = 0, TYPE_INTERLUDE = 1, TYPE_BOTTOM = 2;
        public int type;
        public int index;       // line index or interlude anchor index
        public FocalTarget(int type, int index) { this.type = type; this.index = index; }
        public static FocalTarget line(int i) { return new FocalTarget(TYPE_LINE, i); }
        public static FocalTarget interlude(int anchor) { return new FocalTarget(TYPE_INTERLUDE, anchor); }
        public static FocalTarget bottom() { return new FocalTarget(TYPE_BOTTOM, 0); }
    }

    public static class Context {
        public double containerHeight = 0;
        public double scrollOffset = 0;
        public FocalTarget target = FocalTarget.line(0);
        public double bottomLineHeight = 0;
        public boolean hasInterlude = false;
        public double interludeTotalHeight = 0;
        public int interludeAnchorIndex = 0;
    }

    public static class Instruction {
        public double y = 0, height = 0;
        public boolean isInViewport = false;
    }

    public static class Session {
        boolean isValid = false;
        double focalTopY = 0, anchorOffset = 0;
        double interludeTotalHeight = 0;
        int activeInterludeAnchor = -1;
        boolean hasActiveInterlude = false;
        double containerHeight, alignPosition, overscanPx, bottomLineHeight;
    }

    private double[] heights = new double[0];
    private double[] prefixSums = new double[0];
    private boolean[] isMeasured = new boolean[0];
    private Instruction[] pool = new Instruction[0];
    private boolean prefixSumDirty = true;
    private int lyricCount = 0;
    private double totalLyricHeight = 0;

    // results
    public int lineCount = 0;
    public boolean hasInterlude = false;
    public double interludeY = 0;
    public double bottomLineY = 0;
    public boolean isBottomLineInViewport = false;

    public void initHeights(int count, double defaultHeight) {
        lyricCount = count;
        lineCount = 0;
        hasInterlude = false;
        interludeY = 0;
        bottomLineY = 0;
        isBottomLineInViewport = false;
        if (heights.length < count) {
            heights = new double[count];
            prefixSums = new double[count + 1];
            isMeasured = new boolean[count];
        }
        for (int i = 0; i < count; i++) { heights[i] = defaultHeight; isMeasured[i] = false; }
        prefixSumDirty = true;
        if (count > pool.length) {
            Instruction[] np = new Instruction[count];
            for (int i = 0; i < pool.length; i++) np[i] = pool[i];
            for (int i = pool.length; i < count; i++) np[i] = new Instruction();
            pool = np;
        }
    }

    public int getLineCount() { return lyricCount; }

    public double getLineHeight(int index) {
        if (index < 0 || index >= lyricCount) return 0;
        ensurePrefixSums();
        return prefixSums[index + 1] - prefixSums[index];
    }

    public void setLineHeight(int index, double height) {
        if (index < 0 || index >= lyricCount) return;
        if (heights[index] != height || !isMeasured[index]) {
            heights[index] = height;
            isMeasured[index] = true;
            prefixSumDirty = true;
        }
    }

    public boolean isMeasured(int index) { return index >= 0 && index < lyricCount && isMeasured[index]; }

    public void updateUnmeasuredHeights(double defaultHeight) {
        boolean changed = false;
        for (int i = 0; i < lyricCount; i++) {
            if (!isMeasured[i] && heights[i] != defaultHeight) { heights[i] = defaultHeight; changed = true; }
        }
        if (changed) prefixSumDirty = true;
    }

    private void ensurePrefixSums() {
        if (!prefixSumDirty) return;
        double sum = 0;
        prefixSums[0] = 0;
        for (int i = 0; i < lyricCount; i++) {
            sum += heights[i];
            prefixSums[i + 1] = sum;
        }
        totalLyricHeight = sum;
        prefixSumDirty = false;
    }

    /** returns [min, max] */
    public double[] beginFrame(Context ctx, Config config, Session session) {
        ensurePrefixSums();
        final double[] bounds = new double[2];
        session.isValid = false;
        session.interludeTotalHeight = ctx.hasInterlude ? ctx.interludeTotalHeight : 0;
        session.hasActiveInterlude = ctx.hasInterlude;
        session.activeInterludeAnchor = ctx.hasInterlude ? ctx.interludeAnchorIndex : -1;
        session.containerHeight = ctx.containerHeight;
        session.alignPosition = config.alignPosition;
        session.overscanPx = config.overscanPx;
        session.bottomLineHeight = ctx.bottomLineHeight;
        bounds[0] = 0; bounds[1] = 0;

        if (lyricCount == 0
                || (ctx.target.type == FocalTarget.TYPE_LINE && (ctx.target.index < 0 || ctx.target.index >= lyricCount))
                || (ctx.target.type == FocalTarget.TYPE_INTERLUDE && (ctx.target.index < -1 || ctx.target.index >= lyricCount - 1))) {
            session.focalTopY = 0;
            session.anchorOffset = 0;
            return bounds;
        }

        double focalTopY = 0, targetHeight = 0;
        int anchor = session.activeInterludeAnchor;
        if (ctx.target.type == FocalTarget.TYPE_LINE) {
            focalTopY = prefixSums[ctx.target.index];
            if (session.hasActiveInterlude && ctx.target.index > anchor) focalTopY += session.interludeTotalHeight;
            targetHeight = prefixSums[ctx.target.index + 1] - prefixSums[ctx.target.index];
        } else if (ctx.target.type == FocalTarget.TYPE_INTERLUDE) {
            focalTopY = prefixSums[ctx.target.index + 1];
            targetHeight = session.interludeTotalHeight;
        } else {
            focalTopY = totalLyricHeight;
            if (session.hasActiveInterlude) focalTopY += session.interludeTotalHeight;
            targetHeight = ctx.bottomLineHeight;
        }
        session.focalTopY = focalTopY;
        session.anchorOffset = calculateAnchorOffset(config.alignAnchor, targetHeight);
        session.isValid = true;

        double minOffset = Math.min(0, -focalTopY);
        double basePosWithoutScroll = -focalTopY + ctx.containerHeight * config.alignPosition - session.anchorOffset;
        double totalContentHeight = totalLyricHeight;
        if (session.hasActiveInterlude) totalContentHeight += session.interludeTotalHeight;
        double rawMaxOffset = basePosWithoutScroll + totalContentHeight - ctx.containerHeight / 2;
        double maxOffset = Math.max(0, rawMaxOffset);
        bounds[0] = minOffset;
        bounds[1] = maxOffset;
        return bounds;
    }

    public void commit(Session session, double scrollOffset) {
        ensurePrefixSums();
        if (!session.isValid) {
            lineCount = 0;
            hasInterlude = false;
            interludeY = 0; bottomLineY = 0; isBottomLineInViewport = false;
            return;
        }
        lineCount = lyricCount;
        double viewportStartY = session.containerHeight * session.alignPosition - session.anchorOffset - scrollOffset - session.focalTopY;
        double motionBuffer = session.containerHeight * 0.4;
        double viewportTopBound = -session.overscanPx - motionBuffer;
        double viewportBottomBound = session.containerHeight + session.overscanPx + motionBuffer;

        for (int i = 0; i < lyricCount; i++) {
            Instruction ins = pool[i];
            double lineY = viewportStartY + prefixSums[i];
            double lineH = prefixSums[i + 1] - prefixSums[i];
            if (session.hasActiveInterlude && i > session.activeInterludeAnchor) lineY += session.interludeTotalHeight;
            ins.y = lineY;
            ins.height = lineH;
            ins.isInViewport = lineY <= viewportBottomBound && lineY + lineH >= viewportTopBound;
        }

        if (session.hasActiveInterlude) {
            hasInterlude = true;
            interludeY = viewportStartY + prefixSums[session.activeInterludeAnchor + 1];
        } else {
            hasInterlude = false;
            interludeY = 0;
        }

        double bottomY = viewportStartY + totalLyricHeight;
        if (session.hasActiveInterlude) bottomY += session.interludeTotalHeight;
        bottomLineY = bottomY;
        isBottomLineInViewport = bottomY <= viewportBottomBound && bottomY + session.bottomLineHeight >= viewportTopBound;
    }

    public Instruction getInstruction(int i) { return pool[i]; }

    private static double calculateAnchorOffset(int alignAnchor, double targetHeight) {
        if (targetHeight <= 0) return 0;
        if (alignAnchor == ANCHOR_TOP) return 0;
        if (alignAnchor == ANCHOR_CENTER) return targetHeight / 2;
        return targetHeight;
    }
}
