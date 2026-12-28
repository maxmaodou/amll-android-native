package com.maodou.amll;

import android.content.Context;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/**
 * Native Android canvas port of AMLL DomLyricPlayer pipeline:
 *  - TimelineController (highlight / scrollTo / interlude / end-of-song diffs)
 *  - LayoutCalculator (focal alignment, scroll bounds, viewport instructions)
 *  - LyricLineGroup (posY spring, bgSlideY spring, opacity/blur CSS transitions)
 *  - LyricLineEl (word-by-word fade mask, brightness cross-fade layers, emphasis glow/float,
 *    sub lines, scale spring, blur filter)
 *  - InterludeDots (three-dot breathing performance)
 *  - ScrollInteractionEngine (touch drag, inertia, auto-align suspend)
 */
public class PlayerView extends View implements TimelineController.HighlightListener {

    public interface OnLineClickedListener { void onLineClicked(int lineIndex); }
    private OnLineClickedListener clickListener;
    public void setOnLineClickedListener(OnLineClickedListener l) { clickListener = l; }

    /** Notified whenever multi-select mode or the selected line set changes. */
    public interface OnSelectionChangedListener { void onSelectionChanged(boolean selectionMode, int selectedCount); }
    private OnSelectionChangedListener selectionListener;
    public void setOnSelectionChangedListener(OnSelectionChangedListener l) { selectionListener = l; }

    /**
     * Notified when multi-select finishes (done button / back / last item unchecked).
     * Receives the selected lyric lines in document order, with their full text available
     * via {@link #lineText(LyricLine)}.
     */
    public interface OnSelectionFinishedListener { void onSelectionFinished(List<LyricLine> selectedLines); }
    private OnSelectionFinishedListener selectionFinishedListener;
    public void setOnSelectionFinishedListener(OnSelectionFinishedListener l) { selectionFinishedListener = l; }

    // ---------- constants ----------
    static final double MAX_FRAME_DELTA = 100;
    static final double EMPHASIZE_SETTLE_MS = 250;
    static final int BRIGHTNESS_WINDOW_LINES = 2;
    static final double BG_OPACITY = 0.4;
    static final double GROUP_PADDING_EM = 0.4;
    static final double GROUP_GAP_EM = 0.3;
    static final int ANIMATION_FRAME_QUANTITY = 32;

    static final int PLAYBACK_TICK = 0, RESIZE = 1, INTERACTION_START = 2, CONTINUOUS_SCROLL = 3,
            DISCRETE_SCROLL = 4, SEEK = 5, REBUILD_VIEW = 6, CONFIG_CHANGE = 7;

    static boolean disableStagger(int r) { return r != PLAYBACK_TICK; }
    static boolean resetInterludeStrategy(int r) { return r == SEEK || r == REBUILD_VIEW; }
    static boolean snapPosYStrategy(int r) { return r == CONTINUOUS_SCROLL; }

    // ---------- data ----------
    private List<Group> groups = new ArrayList<Group>();
    private boolean isNonDynamic = false;
    private boolean hasDuetLine = false;
    private final boolean hasContent = false;

    // ---------- config ----------
    public boolean enableBlur = true;
    public boolean enableScale = true;
    public boolean hidePassedLines = false;
    public boolean enableSpring = true;
    public double wordFadeWidth = 0.5;
    public boolean alwaysPostpositionBackground = false;
    public boolean showTranslation = true;   // display translatedLyric sub line
    public boolean showRomanization = true;  // display romanLyric sub line
    public boolean enableArcLayout = false;  // curved (arc) lyric layout
    public double arcAngleDeg = 6.0;         // max rotation per line, in degrees
    public double fontScale = 1.0;           // text size multiplier
    public boolean boldText = false;         // bold lyric text
    private String fontFamily = null;        // custom typeface family (null = default)
    public boolean enableTextGlow = false;   // soft glow behind the lyric text
    public double textGlowStrength = 0.6;    // glow intensity 0..1
    public int textColor = 0xffffffff;       // lyric text colour (ARGB, alpha ignored)
    public boolean enableLongPressSelection = true; // long press enters multi-select mode
    public boolean enableSungScale = true;   // slight grow for the already-sung part of the active line
    public double sungScaleAmount = 0.04;    // sung grow ratio (0.04 = +4%)

    // ---------- geometry ----------
    private double em = 48;
    private double paddingX = 48;
    private double dotsSizeW = 0, dotsSizeH = 0;

    // ---------- components ----------
    private final TimelineController timeline = new TimelineController();
    private final LayoutCalculator layoutCalc = new LayoutCalculator();
    private final LayoutCalculator.Config layoutConfig = new LayoutCalculator.Config();
    private final LayoutCalculator.Context layoutCtx = new LayoutCalculator.Context();
    private final LayoutCalculator.Session layoutSession = new LayoutCalculator.Session();
    private final InterludeDots interludeDots = new InterludeDots();
    private final ScrollInteractionEngine scrollEngine;

    private boolean isAutoAlignSuspended = false;
    private String suspendedBy = null;
    // auto realign: return to focal line 2.5s after the last scroll interaction
    static final long AUTO_REALIGN_DELAY_MS = 2500;
    private long lastScrollActivityAt = 0;

    private int focusType = LayoutCalculator.FocalTarget.TYPE_LINE;
    private int focusIndex = 0;

    private boolean isPlaying = false;
    private boolean heightRelayoutPending = false;
    private boolean isRelayingOut = false;

    private final Paint mainPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint subPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    // ---------- long-press selection ----------
    static final long LONG_PRESS_MS = 400;
    private boolean selectionMode = false;
    private final HashSet<Integer> selectedLines = new HashSet<Integer>();
    private double selectionInset = 0;            // horizontal space reserved for the checkbox column
    private final Paint selBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint selBoxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint selCheckPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF selRect = new RectF();
    private final android.graphics.Path selCheckPath = new android.graphics.Path();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private boolean longPressFired = false;
    private int downLineIndex = -1;
    // press / click feedback on a line (rounded background)
    static final double PRESS_FLASH_MS = 420;
    private int pressedLineIndex = -1;
    private int flashLineIndex = -1;
    private double flashRemainMs = 0;
    private final Runnable longPressRunnable = new Runnable() {
        @Override public void run() {
            if (selectionMode || downLineIndex < 0 || downLineIndex >= groups.size()) return;
            longPressFired = true;
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            enterSelectionMode(downLineIndex);
        }
    };

    private long lastFrameTime = 0;
    private boolean frameLoopStarted = false;

    public PlayerView(Context c) { this(c, null); }

    public PlayerView(Context c, AttributeSet a) {
        super(c, a);
        setBackgroundColor(0xFF101318);
        scrollEngine = new ScrollInteractionEngine(new ScrollInteractionEngine.Clock() {
            public long now() { return SystemClock.uptimeMillis(); }
        }, new ScrollInteractionEngine.Hooks() {
            public void onScrollUpdate(boolean isContinuous) {
                lastScrollActivityAt = SystemClock.uptimeMillis();
                calcLayout(isContinuous ? CONTINUOUS_SCROLL : DISCRETE_SCROLL);
            }
            public void onInteractionStart(String type) {
                isAutoAlignSuspended = true;
                suspendedBy = type;
                lastScrollActivityAt = SystemClock.uptimeMillis();
                calcLayout(INTERACTION_START);
            }
        });
        mainPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        mainPaint.setColor(Color.WHITE);
        bgPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        bgPaint.setColor(Color.WHITE);
        subPaint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        subPaint.setColor(Color.WHITE);
        dotPaint.setColor(Color.WHITE);
        dotPaint.setStyle(Paint.Style.FILL);
        selBgPaint.setStyle(Paint.Style.FILL);
        selBoxPaint.setStyle(Paint.Style.STROKE);
        selBoxPaint.setStrokeWidth(1.5f * getResources().getDisplayMetrics().density);
        selCheckPaint.setStyle(Paint.Style.STROKE);
        selCheckPaint.setStrokeCap(Paint.Cap.ROUND);
        selCheckPaint.setStrokeJoin(Paint.Join.ROUND);
        selCheckPaint.setColor(0xFF101318);
        float density = getResources().getDisplayMetrics().density;
        em = 24 * density;
        paddingX = em;
        setFocusable(true);
    }

    // =====================================================================
    // public API
    // =====================================================================
    public void setLyricLines(List<LyricLine> lines, double initialTime) {
        LyricOptimizer opt = new LyricOptimizer();
        List<LyricLine> processed = new ArrayList<LyricLine>();
        for (LyricLine l : lines) processed.add(l.copy());
        opt.optimize(processed);

        boolean nonDyn = !processed.isEmpty();
        boolean duet = false;
        for (LyricLine l : processed) {
            if (l.words.size() > 1) nonDyn = false;
            if (l.isDuet) duet = true;
        }
        isNonDynamic = nonDyn;
        hasDuetLine = duet;

        resetScroll();
        focusType = LayoutCalculator.FocalTarget.TYPE_LINE;
        focusIndex = 0;
        interludeDots.clearInterlude(true);

        groups = new ArrayList<Group>();
        for (LyricLine l : processed) {
            if (!l.isBG || groups.isEmpty()) {
                Group g = new Group(this, l);
                groups.add(g);
            } else {
                groups.get(groups.size() - 1).setBgLine(l);
            }
        }
        for (int i = 0; i < groups.size(); i++) groups.get(i).orderIndex = i;

        List<TimelineController.Bounds> bounds = new ArrayList<TimelineController.Bounds>();
        for (Group g : groups) bounds.add(new TimelineController.Bounds(g.line.startTime, g.line.endTime));
        timeline.setTimeBounds(bounds);

        double defaultHeight = Math.max(1.0, getHeight() / 5.0);
        layoutCalc.initHeights(groups.size(), defaultHeight);
        if (getWidth() > 0 && getHeight() > 0) {
            rebuildGeometry();
            for (int i = 0; i < groups.size(); i++) {
                Group g = groups.get(i);
                g.updateMetrics();
                layoutCalc.setLineHeight(i, g.height);
            }
        }
        applyScaleSpringParams();
        applyPosYSpringParams();
        heightRelayoutPending = false;
        setCurrentTime(initialTime, true);
        calcLayout(REBUILD_VIEW);
        invalidate();
    }

    public void setCurrentTime(double time, boolean isSeek) {
        boolean wasInInterlude = timeline.activeInterlude != null;
        timeline.sync(time, isSeek, this);
        interludeDots.syncClock(time);
        if (!timeline.hasChanged) return;

        boolean isTimeJumped = timeline.isTimeJumped;
        if (isTimeJumped) {
            if (!"touch".equals(suspendedBy)) resetScroll();
        } else if ((timeline.isScrollToChanged || wasInInterlude) && timeline.activeInterlude == null
                && isAutoAlignSuspended && scrollEngine.canResumeAutoAlign()
                && timeline.scrollToIndex >= 0 && timeline.scrollToIndex < groups.size()
                && groups.get(timeline.scrollToIndex).isInRenderRange(false)) {
            resetScroll();
        }
        if (timeline.isInterludeChanged || timeline.isScrollToChanged || timeline.isEndOfSongChanged || isTimeJumped) {
            updateSpringParams(timeline.activeInterlude != null, isTimeJumped, timeline.isEndOfSong);
        }
        calcLayout(isTimeJumped ? SEEK : PLAYBACK_TICK);
    }

    public double getCurrentTime() { return timeline.currentTime; }

    public void setPlaying(boolean playing) {
        if (isPlaying == playing) return;
        isPlaying = playing;
        if (playing) interludeDots.resume(); else interludeDots.pause();
        calcLayout(CONFIG_CHANGE);
    }
    public boolean isPlaying() { return isPlaying; }
    public boolean isNonDynamic() { return isNonDynamic; }
    public boolean hasDuetLine() { return hasDuetLine; }

    public void setWordFadeWidth(double w) {
        wordFadeWidth = Math.max(0.0001, w);
        for (Group g : groups) g.rebuildMasks();
        invalidate();
    }
    public void setEnableScale(boolean b) { if (enableScale == b) return; enableScale = b; calcLayout(CONFIG_CHANGE); }
    public void setEnableBlur(boolean b) { if (enableBlur == b) return; enableBlur = b; calcLayout(CONFIG_CHANGE); }
    public void setHidePassedLines(boolean b) { if (hidePassedLines == b) return; hidePassedLines = b; calcLayout(CONFIG_CHANGE); }
    public void setEnableSpring(boolean b) { if (enableSpring == b) return; enableSpring = b; calcLayout(CONFIG_CHANGE); }
    public void setAlwaysPostpositionBackground(boolean b) {
        if (alwaysPostpositionBackground == b) return;
        alwaysPostpositionBackground = b;
        for (Group g : groups) g.updateMetrics();
        calcLayout(CONFIG_CHANGE);
    }

    /** Shows or hides the translation sub line (translatedLyric). */
    public void setShowTranslation(boolean b) {
        if (showTranslation == b) return;
        showTranslation = b;
        for (int i = 0; i < groups.size(); i++) {
            Group g = groups.get(i);
            g.buildLayouts(availableWidthForLayout());
            g.updateMetrics();
            layoutCalc.setLineHeight(i, g.height);
        }
        calcLayout(CONFIG_CHANGE);
        invalidate();
    }

    /** Shows or hides the romanization sub line (romanLyric). */
    public void setShowRomanization(boolean b) {
        if (showRomanization == b) return;
        showRomanization = b;
        for (int i = 0; i < groups.size(); i++) {
            Group g = groups.get(i);
            g.buildLayouts(availableWidthForLayout());
            g.updateMetrics();
            layoutCalc.setLineHeight(i, g.height);
        }
        calcLayout(CONFIG_CHANGE);
        invalidate();
    }

    private float availableWidthForLayout() {
        float inset = selectionMode ? (float) selectionInset : 0f;
        float leafWidth = (float) (getWidth() - paddingX * 2 - inset);
        return hasDuetLine ? leafWidth * 0.85f : leafWidth;
    }
    public boolean isShowingTranslation() { return showTranslation; }
    public boolean isShowingRomanization() { return showRomanization; }

    /** Enables or disables the curved (arc) lyric layout. */
    public void setEnableArcLayout(boolean b) {
        if (enableArcLayout == b) return;
        enableArcLayout = b;
        invalidate();
    }

    /** Sets the arc rotation in degrees per line away from the focal line. */
    public void setArcAngleDeg(double deg) {
        arcAngleDeg = Math.max(0, Math.min(45, deg));
        invalidate();
    }
    public boolean isArcLayoutEnabled() { return enableArcLayout; }
    public double getArcAngleDeg() { return arcAngleDeg; }

    /** Applies font scale, bold and custom typeface to the three lyric paints. */
    private void applyTextStyle() {
        float density = getResources().getDisplayMetrics().density;
        float scale = (float) Math.max(0.5, Math.min(2.5, fontScale));
        float mainSize = (float) em * scale;
        float bgSize = Math.max((float) em * 0.7f, 10 * density) * scale;
        float subSize = Math.max((float) em * 0.5f, 10 * density) * scale;
        mainPaint.setTextSize(mainSize);
        bgPaint.setTextSize(bgSize);
        subPaint.setTextSize(subSize);

        Typeface base = fontFamily == null || fontFamily.length() == 0
                ? Typeface.create("sans-serif-medium", Typeface.NORMAL)
                : Typeface.create(fontFamily, Typeface.NORMAL);
        Typeface subBase = fontFamily == null || fontFamily.length() == 0
                ? Typeface.create("sans-serif", Typeface.NORMAL)
                : Typeface.create(fontFamily, Typeface.NORMAL);
        if (boldText) {
            base = Typeface.create(base, Typeface.BOLD);
            subBase = Typeface.create(subBase, Typeface.BOLD);
        }
        mainPaint.setTypeface(base);
        bgPaint.setTypeface(base);
        subPaint.setTypeface(subBase);
    }

    /** Changes the lyric text size (multiplier applied on top of the adaptive root size). */
    public void setFontScale(double scale) {
        fontScale = Math.max(0.5, Math.min(2.5, scale));
        rebuildGeometry();
        for (int i = 0; i < groups.size(); i++) {
            Group g = groups.get(i);
            g.updateMetrics();
            layoutCalc.setLineHeight(i, g.height);
        }
        calcLayout(CONFIG_CHANGE);
        invalidate();
    }

    public void setBoldText(boolean b) {
        if (boldText == b) return;
        boldText = b;
        rebuildGeometry();
        for (int i = 0; i < groups.size(); i++) {
            Group g = groups.get(i);
            g.updateMetrics();
            layoutCalc.setLineHeight(i, g.height);
        }
        calcLayout(CONFIG_CHANGE);
        invalidate();
    }

    /** Sets a custom typeface family (e.g. "serif", "monospace", "sans-serif-condensed"). */
    public void setFontFamily(String family) {
        fontFamily = family;
        rebuildGeometry();
        for (int i = 0; i < groups.size(); i++) {
            Group g = groups.get(i);
            g.updateMetrics();
            layoutCalc.setLineHeight(i, g.height);
        }
        calcLayout(CONFIG_CHANGE);
        invalidate();
    }

    public double getFontScale() { return fontScale; }
    public boolean isBoldText() { return boldText; }
    public String getFontFamily() { return fontFamily == null ? "" : fontFamily; }

    /** Enables or disables the soft glow behind the lyric text. */
    public void setEnableTextGlow(boolean b) {
        if (enableTextGlow == b) return;
        enableTextGlow = b;
        invalidate();
    }

    /** Sets the glow intensity (0..1). */
    public void setTextGlowStrength(double s) {
        textGlowStrength = Math.max(0.05, Math.min(1.0, s));
        invalidate();
    }
    public boolean isTextGlowEnabled() { return enableTextGlow; }
    public double getTextGlowStrength() { return textGlowStrength; }

    /** Enables or disables the slight grow of the already-sung part of the active line. */
    public void setEnableSungScale(boolean b) {
        if (enableSungScale == b) return;
        enableSungScale = b;
        invalidate();
    }

    /** Sets the sung-part grow ratio (0..0.3, e.g. 0.04 = +4%). */
    public void setSungScaleAmount(double amount) {
        sungScaleAmount = Math.max(0, Math.min(0.3, amount));
        invalidate();
    }
    public boolean isSungScaleEnabled() { return enableSungScale; }
    public double getSungScaleAmount() { return sungScaleAmount; }

    /** Sets the lyric text colour (RGB). */
    public void setTextColor(int color) {
        textColor = 0xff000000 | (color & 0x00ffffff);
        invalidate();
    }
    public int getTextColor() { return textColor; }

    /** Replacement colour with the given alpha, using the current text colour's RGB. */
    static int withTextAlpha(int color, int alpha) {
        return (alpha << 24) | (color & 0x00ffffff);
    }
    public int getLineCount() { return groups.size(); }
    public boolean isInInterlude() { return timeline.activeInterlude != null; }

    // ---------- long-press selection API ----------
    public boolean isSelectionMode() { return selectionMode; }

    /** Enables or disables long-press multi-select (disabled: long press does nothing). */
    public void setEnableLongPressSelection(boolean b) {
        enableLongPressSelection = b;
        if (!b) {
            uiHandler.removeCallbacks(longPressRunnable);
            if (selectionMode) exitSelectionMode();
        }
    }
    public boolean isLongPressSelectionEnabled() { return enableLongPressSelection; }

    public List<Integer> getSelectedLineIndices() {
        List<Integer> out = new ArrayList<Integer>();
        for (int i = 0; i < groups.size(); i++) if (selectedLines.contains(i)) out.add(i);
        return out;
    }

    /** Returns the lyric lines currently selected in multi-select mode (document order). */
    public List<LyricLine> getSelectedLines() {
        List<LyricLine> out = new ArrayList<LyricLine>();
        for (int i = 0; i < groups.size(); i++) {
            if (selectedLines.contains(i)) out.add(groups.get(i).line);
        }
        return out;
    }

    /** Plain text of a lyric line (words + translation / romanization, if any). */
    public static String lineText(LyricLine line) {
        if (line == null) return "";
        StringBuilder sb = new StringBuilder();
        for (LyricLine.Word w : line.words) sb.append(w.word);
        return sb.toString();
    }

    /**
     * Finishes multi-select: reports the chosen lines to the listener and leaves the mode.
     * Called by the "done" action, or automatically when the last selected item is unchecked.
     */
    public void finishSelection() {
        if (!selectionMode) return;
        List<LyricLine> picked = getSelectedLines();
        selectionMode = false;
        selectedLines.clear();
        if (isAutoAlignSuspended) lastScrollActivityAt = SystemClock.uptimeMillis();
        onSelectionChanged();
        if (selectionFinishedListener != null) {
            selectionFinishedListener.onSelectionFinished(picked);
        }
    }

    /** Cancels multi-select without notifying the finish listener. */
    public void exitSelectionMode() {
        if (!selectionMode) return;
        selectionMode = false;
        selectedLines.clear();
        if (isAutoAlignSuspended) lastScrollActivityAt = SystemClock.uptimeMillis();
        onSelectionChanged();
    }

    private void enterSelectionMode(int index) {
        selectionMode = true;
        selectedLines.clear();
        if (index >= 0 && index < groups.size()) selectedLines.add(index);
        onSelectionChanged();
    }

    private void toggleSelection(int index) {
        if (index < 0 || index >= groups.size()) return;
        if (selectedLines.contains(index)) selectedLines.remove(index);
        else selectedLines.add(index);
        if (selectedLines.isEmpty()) {
            // last item unchecked -> selection is finished with an empty result
            finishSelection();
            return;
        }
        onSelectionChanged();
    }

    private void onSelectionChanged() {
        rebuildGeometry();
        for (int i = 0; i < groups.size(); i++) {
            Group g = groups.get(i);
            g.updateMetrics();
            layoutCalc.setLineHeight(i, g.height);
        }
        calcLayout(CONFIG_CHANGE);
        invalidate();
        if (selectionListener != null) {
            selectionListener.onSelectionChanged(selectionMode, selectedLines.size());
        }
    }

    @Override
    public void onHighlightRemoved(int index) { /* render mode is driven by calcLayout setTransform */ }
    @Override
    public void onHighlightAdded(int index) { }

    // =====================================================================
    // geometry
    // =====================================================================
    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w == 0 || h == 0) return;
        rebuildGeometry();
        if (!groups.isEmpty()) {
            for (int i = 0; i < groups.size(); i++) {
                Group g = groups.get(i);
                g.updateMetrics();
                layoutCalc.setLineHeight(i, g.height);
            }
            layoutCalc.updateUnmeasuredHeights(Math.max(1.0, h / 5.0));
            heightRelayoutPending = false;
            calcLayout(RESIZE);
        }
        startFrameLoop();
    }

    /** Computes root font size (CSS), padding and rebuilds every layout / mask. */
    private void rebuildGeometry() {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        float density = getResources().getDisplayMetrics().density;
        double wCss = w / density, hCss = h / density;
        double rootCss = (wCss <= 768) ? Math.max(0.08 * wCss, 12.0)
                : Math.max(Math.max(0.05 * hCss, 0.025 * wCss), 12.0);
        em = rootCss * density;
        paddingX = (wCss <= 500) ? 20 * density : em;
        mainPaint.setTextSize((float) em);
        bgPaint.setTextSize((float) Math.max(em * 0.7, 10 * density));
        subPaint.setTextSize((float) Math.max(em * 0.5, 10 * density));
        applyTextStyle();
        selectionInset = em * 1.25;
        float available = availableWidthForLayout();
        for (Group g : groups) g.buildLayouts(available);
        double dotsClamp = Math.min(Math.max(0.5 * em, 0.01 * h), 3 * em);
        dotsSizeH = dotsClamp + 0.8 * em;
        dotsSizeW = 3 * 0.3 * em + 2 * 0.18 * em + 2 * paddingX;
    }

    private void resetScroll() {
        scrollEngine.resetScroll(0);
        isAutoAlignSuspended = false;
        suspendedBy = null;
        lastScrollActivityAt = 0;
    }

    private void applyPosYSpringParams() {
        updatePosYSpringParams(0.9, 15, 90);
    }

    private void updatePosYSpringParams(double mass, double damping, double stiffness) {
        interludeDots.posY.updateParams(mass, damping, stiffness, false, 0);
        for (Group g : groups) {
            g.posY.updateParams(mass, damping, stiffness, false, 0);
            g.bgSlideY.updateParams(mass, damping, stiffness, false, 0);
        }
    }

    private void applyScaleSpringParams() {
        for (Group g : groups) {
            g.mainLine.scale.updateParams(2, 25, 100, false, 0);
            if (g.bgLine != null) g.bgLine.scale.updateParams(1, 20, 50, false, 0);
        }
    }

    private void updateSpringParams(boolean interludeActive, boolean isSeeking, boolean isEnd) {
        if (!enableSpring || groups.isEmpty()) return;
        int idx = timeline.scrollToIndex;
        boolean hasInterval = idx > 0 && idx < groups.size();
        double interval = hasInterval ? groups.get(idx).line.startTime - groups.get(idx - 1).line.startTime : 0;
        SpringPolicy.apply(interludeDots.posY, isSeeking, interludeActive, hasInterval, interval, isEnd);
        for (Group g : groups) {
            SpringPolicy.apply(g.posY, isSeeking, interludeActive, hasInterval, interval, isEnd);
            SpringPolicy.apply(g.bgSlideY, isSeeking, interludeActive, hasInterval, interval, isEnd);
        }
    }

    void notifyGroupHeightChanged(Group g) {
        if (g.orderIndex >= 0 && g.orderIndex < layoutCalc.getLineCount()) {
            layoutCalc.setLineHeight(g.orderIndex, g.height);
            heightRelayoutPending = true;
        }
    }

    // =====================================================================
    // calcLayout — port of LyricPlayerBase.calcLayout
    // =====================================================================
    private void calcLayout(int reason) {
        boolean canDisplayInterlude = false;
        TimelineController.Interlude interlude = timeline.activeInterlude;
        if (interlude != null) {
            canDisplayInterlude = interludeDots.setInterlude(interlude.startTime, interlude.endTime,
                    timeline.currentTime, resetInterludeStrategy(reason), interlude.anchorLineIndex);
        } else {
            interludeDots.clearInterlude(false);
        }

        LayoutCalculator.FocalTarget target = resolveFocus(canDisplayInterlude);

        double dotMargin = em * 0.4;
        double totalInterludeHeight = dotsSizeH + dotMargin * 2;

        layoutCtx.containerHeight = getHeight();
        layoutCtx.target = target;
        layoutCtx.bottomLineHeight = 0;

        int interludeAnchor = -1;
        if (canDisplayInterlude && interlude != null) interludeAnchor = interlude.anchorLineIndex;
        else if (target.type == LayoutCalculator.FocalTarget.TYPE_INTERLUDE) interludeAnchor = target.index;
        if (interludeAnchor != -1) {
            layoutCtx.hasInterlude = true;
            layoutCtx.interludeTotalHeight = totalInterludeHeight;
            layoutCtx.interludeAnchorIndex = interludeAnchor;
        } else {
            layoutCtx.hasInterlude = false;
        }

        double[] bounds = layoutCalc.beginFrame(layoutCtx, layoutConfig, layoutSession);
        layoutCtx.scrollOffset = scrollEngine.updateBoundary(bounds[0], bounds[1]);
        layoutCalc.commit(layoutSession, layoutCtx.scrollOffset);

        if (layoutCalc.hasInterlude && canDisplayInterlude && interlude != null) {
            int nextLineIndex = interlude.anchorLineIndex + 1;
            boolean isNextDuet = nextLineIndex >= 0 && nextLineIndex < groups.size()
                    && groups.get(nextLineIndex).line.isDuet;
            double targetX = isNextDuet ? getWidth() - dotsSizeW : 0;
            interludeDots.setTransform(targetX, layoutCalc.interludeY + dotMargin,
                    snapPosYStrategy(reason) || !enableSpring);
        }

        boolean isNarrowViewport = getWidth() <= 1024;
        int windowEarliest = timeline.scrollToIndex, windowLatest = timeline.scrollToIndex;
        for (int idx : timeline.getHighlightedGroups()) {
            if (idx < windowEarliest) windowEarliest = idx;
            if (idx > windowLatest) windowLatest = idx;
        }
        int brightnessFrom = windowEarliest - BRIGHTNESS_WINDOW_LINES;
        int brightnessTo = windowLatest + BRIGHTNESS_WINDOW_LINES;

        double delay = 0;
        double baseDelay = disableStagger(reason) ? 0 : 0.05 * 1000;
        int lineCount = layoutCalc.lineCount;
        for (int i = 0; i < lineCount && i < groups.size(); i++) {
            Group g = groups.get(i);
            LayoutCalculator.Instruction ins = layoutCalc.getInstruction(i);
            double curPos = ins.y;
            boolean isInViewport = ins.isInViewport;
            boolean isActive = resolveIsActive(i);
            g.setTransform(curPos, snapPosYStrategy(reason), delay, isActive,
                    resolveOpacity(i, isInViewport),
                    resolveBlurLevel(i, isActive, isInViewport, isNarrowViewport),
                    i >= brightnessFrom && i <= brightnessTo);
            double lineH = ins.height;
            if (curPos + lineH >= 0) {
                delay += baseDelay;
                if (i >= timeline.scrollToIndex) baseDelay /= 1.05;
            }
        }

        if (heightRelayoutPending && !isRelayingOut) {
            heightRelayoutPending = false;
            isRelayingOut = true;
            try {
                calcLayout(resetInterludeStrategy(reason) ? CONFIG_CHANGE : reason);
            } finally {
                isRelayingOut = false;
            }
        }
    }

    private LayoutCalculator.FocalTarget resolveFocus(boolean canDisplayInterlude) {
        LayoutCalculator.FocalTarget next;
        int lineCount = groups.size();
        if (isAutoAlignSuspended) {
            if (focusType == LayoutCalculator.FocalTarget.TYPE_INTERLUDE) {
                boolean active = timeline.activeInterlude != null && canDisplayInterlude;
                if (!active) next = LayoutCalculator.FocalTarget.line(clampIndex(focusIndex + 1, lineCount));
                else next = LayoutCalculator.FocalTarget.interlude(focusIndex);
            } else if (focusType == LayoutCalculator.FocalTarget.TYPE_BOTTOM) {
                next = LayoutCalculator.FocalTarget.bottom();
            } else {
                next = LayoutCalculator.FocalTarget.line(clampIndex(focusIndex, lineCount));
            }
        } else {
            if (timeline.activeInterlude != null) {
                if (!canDisplayInterlude) {
                    next = LayoutCalculator.FocalTarget.line(
                            clampIndex(timeline.activeInterlude.anchorLineIndex + 1, lineCount));
                } else {
                    next = LayoutCalculator.FocalTarget.interlude(timeline.activeInterlude.anchorLineIndex);
                }
            } else if (timeline.isEndOfSong) {
                if (hasContent) next = LayoutCalculator.FocalTarget.bottom();
                else next = LayoutCalculator.FocalTarget.line(clampIndex(lineCount - 1, lineCount));
            } else {
                next = LayoutCalculator.FocalTarget.line(clampIndex(timeline.scrollToIndex, lineCount));
            }
        }
        focusType = next.type;
        focusIndex = next.index;
        return next;
    }

    private static int clampIndex(int idx, int count) {
        if (count <= 0) return 0;
        return Math.min(Math.max(0, idx), count - 1);
    }

    private boolean resolveIsActive(int index) {
        int latest = timeline.latestHighlightedIndex != null ? timeline.latestHighlightedIndex : timeline.scrollToIndex;
        return timeline.getHighlightedGroups().contains(index)
                || (index >= timeline.scrollToIndex && index < latest);
    }

    private double resolveOpacity(int index, boolean isInViewport) {
        if (!isInViewport) return 0;
        if (hidePassedLines && isPlaying) {
            int passedBoundary = timeline.activeInterlude != null
                    ? timeline.activeInterlude.anchorLineIndex + 1 : timeline.scrollToIndex;
            if (index < passedBoundary) return 1e-4;
        }
        if (timeline.getHighlightedGroups().contains(index)) return 0.85;
        return isNonDynamic ? 0.2 : 1;
    }

    private double resolveBlurLevel(int index, boolean isFocused, boolean isInViewport, boolean isNarrow) {
        if (!enableBlur || !isInViewport) return 0;
        // selection mode turns blur off so the lines are readable while picking
        if (selectionMode) return 0;
        if (scrollEngine.isTouchInteractionActive() || isFocused) return 0;
        int scrollToIndex = timeline.scrollToIndex;
        int latest = timeline.latestHighlightedIndex != null ? timeline.latestHighlightedIndex : timeline.scrollToIndex;
        int distance = index < scrollToIndex ? Math.abs(scrollToIndex - index) + 1 : Math.abs(index - latest);
        double level = 1 + distance;
        return isNarrow ? level * 0.8 : level;
    }

    // =====================================================================
    // frame loop
    // =====================================================================
    private void startFrameLoop() {
        if (frameLoopStarted) return;
        frameLoopStarted = true;
        lastFrameTime = SystemClock.uptimeMillis();
        postOnAnimation(frameRunnable);
    }

    private final Runnable frameRunnable = new Runnable() {
        @Override public void run() {
            long now = SystemClock.uptimeMillis();
            double delta = Math.min(now - lastFrameTime, MAX_FRAME_DELTA);
            if (delta < 0) delta = 0;
            lastFrameTime = now;
            advance(delta);
            invalidate();
            postOnAnimation(this);
        }
    };

    private void advance(double delta) {
        scrollEngine.stepInertia(SystemClock.uptimeMillis());
        scrollEngine.stepTimers();
        long now = SystemClock.uptimeMillis();
        if (scrollEngine.isInteracting() || scrollEngine.isInertiaActive()) {
            lastScrollActivityAt = now;
        } else if (isAutoAlignSuspended && lastScrollActivityAt > 0
                && now - lastScrollActivityAt >= AUTO_REALIGN_DELAY_MS) {
            lastScrollActivityAt = 0;
            resetScroll();
            calcLayout(CONFIG_CHANGE);
        }
        interludeDots.update(delta);
        if (flashLineIndex >= 0) {
            flashRemainMs -= delta;
            if (flashRemainMs <= 0) {
                flashLineIndex = -1;
                flashRemainMs = 0;
            }
        }
        for (Group g : groups) g.update(delta);
    }

    // =====================================================================
    // touch
    // =====================================================================
    private int activePointerId = -1;
    private float downX, downY;
    private boolean didDrag = false;

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                activePointerId = ev.getPointerId(0);
                downX = ev.getX(); downY = ev.getY();
                didDrag = false;
                longPressFired = false;
                downLineIndex = findLineAt(ev.getX(), downY);
                pressedLineIndex = downLineIndex;
                scrollEngine.onTouchStart(ev.getRawX(), ev.getRawY());
                uiHandler.removeCallbacks(longPressRunnable);
                if (enableLongPressSelection && !selectionMode && downLineIndex >= 0) {
                    uiHandler.postDelayed(longPressRunnable, LONG_PRESS_MS);
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                if (ev.findPointerIndex(activePointerId) >= 0) {
                    scrollEngine.onTouchMove(ev.getRawX(), ev.getRawY());
                    if (Math.abs(ev.getY() - downY) > 10) {
                        didDrag = true;
                        pressedLineIndex = -1;
                        uiHandler.removeCallbacks(longPressRunnable);
                    }
                }
                return true;
            case MotionEvent.ACTION_UP:
                uiHandler.removeCallbacks(longPressRunnable);
                pressedLineIndex = -1;
                if (!didDrag && !longPressFired) {
                    if (selectionMode) {
                        toggleSelection(downLineIndex);
                    } else if (clickListener != null) {
                        handleClick(ev.getX(), ev.getY());
                    }
                }
                scrollEngine.onTouchEnd();
                activePointerId = -1;
                downLineIndex = -1;
                return true;
            case MotionEvent.ACTION_CANCEL:
                uiHandler.removeCallbacks(longPressRunnable);
                pressedLineIndex = -1;
                scrollEngine.onTouchCancel();
                activePointerId = -1;
                downLineIndex = -1;
                return true;
            default:
                return super.onTouchEvent(ev);
        }
    }

    private int findLineAt(float y) {
        return findLineAt(0f, y);
    }

    /** Arc rotation (degrees) of a group as drawn: rotates around (0, focalY). */
    float arcDegFor(Group g, double curY) {
        if (!enableArcLayout) return 0f;
        double focalY = getHeight() * layoutConfig.alignPosition;
        double lineCenter = curY + g.mainTop + g.leafHeight * 0.5;
        double halfH = Math.max(1.0, getHeight() * 0.5);
        double dir = (lineCenter - focalY) / halfH;   // -1..1 across the screen
        float deg = (float) (dir * arcAngleDeg);
        if (deg > 75f) deg = 75f;
        if (deg < -75f) deg = -75f;
        return deg;
    }

    /**
     * Hit-tests a screen point against the (possibly rotated) lines.
     * In arc layout every group is rotated around the left pivot, so the point is
     * inverse-rotated by that group's angle before the vertical band test.
     */
    private int findLineAt(float x, float y) {
        double focalY = enableArcLayout ? getHeight() * layoutConfig.alignPosition : 0;
        for (int i = 0; i < groups.size(); i++) {
            Group g = groups.get(i);
            if (g.height <= 0) continue;
            double curY = g.posY.getCurrentPosition();
            double uy = y;
            if (enableArcLayout) {
                float deg = arcDegFor(g, curY);
                if (Math.abs(deg) > 0.01f) {
                    double rad = Math.toRadians(-deg);
                    double c = Math.cos(rad), s = Math.sin(rad);
                    double dx = x, dy = y - focalY;
                    uy = (dx * s + dy * c) + focalY;
                }
            }
            if (uy >= curY && uy <= curY + g.height) return i;
        }
        return -1;
    }

    private void handleClick(float x, float y) {
        int idx = findLineAt(x, y);
        if (idx >= 0) {
            // brief rounded-background flash so the tapped line stays visibly "pressed"
            flashLineIndex = idx;
            flashRemainMs = PRESS_FLASH_MS;
            invalidate();
        }
        if (idx >= 0 && clickListener != null) clickListener.onLineClicked(idx);
    }

    // =====================================================================
    // drawing
    // =====================================================================
    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (groups.isEmpty()) return;
        for (int i = 0; i < groups.size(); i++) {
            Group g = groups.get(i);
            if (!g.isInRenderRange(true)) continue;
            g.draw(canvas);
        }
        drawInterludeDots(canvas);
    }

    private void drawInterludeDots(Canvas cv) {
        if (!interludeDots.isActive) return;
        if (interludeDots.opacity <= 0.0005) return;
        double dotsEm = em * fontScale;
        double dotD = 0.3 * dotsEm;
        double gap = 0.18 * dotsEm;
        double cx = interludeDots.left + dotsSizeW / 2.0;
        double cy = interludeDots.posY.getCurrentPosition() + dotsSizeH / 2.0;
        double s = interludeDots.scale;
        cv.save();
        cv.translate((float) cx, (float) cy);
        cv.scale((float) s, (float) s);
        for (int i = 0; i < 3; i++) {
            double a = interludeDots.dotOpacities[i] * interludeDots.opacity;
            if (a <= 0.001) continue;
            dotPaint.setColor(Color.argb(clamp255(a), 255, 255, 255));
            cv.drawCircle((float) ((i - 1) * (dotD + gap)), 0, (float) (dotD / 2.0), dotPaint);
        }
        cv.restore();
    }

    static int clamp255(double a) {
        if (a <= 0) return 0;
        if (a >= 1) return 255;
        return (int) Math.round(a * 255);
    }

    static double clamp01(double x) { return x < 0 ? 0 : (x > 1 ? 1 : x); }

    static float clamp(float v, float lo, float hi) { return v < lo ? lo : (v > hi ? hi : v); }

    // =====================================================================
    // Group — port of LyricLineGroupBase / DomLyricLineGroup
    // =====================================================================
    static class Group {
        final PlayerView player;
        final LyricLine line;
        LyricLine bgLineData;
        LineLayout mainLayout, bgLayout, transLayout, romanLayout;
        final Spring posY = new Spring(0);
        final Spring bgSlideY = new Spring(-80);
        final LineState mainLine;
        LineState bgLine;

        int orderIndex = 0;
        boolean isActive = false;
        boolean isBgFirst = false;
        boolean isInViewport = true;
        boolean inBrightnessWindow = true;

        double opacityTarget = 1, opacityShown = 1;
        double blurTarget = 0, blurShown = 0;
        double top = 0, delay = 0;
        double mainTop = 0, bgTop = 0, height = 0, leafHeight = 0;

        Group(PlayerView p, LyricLine l) {
            player = p;
            line = l;
            mainLine = new LineState(this, l, false);
            posY.setPosition(p.getHeight() * 2.0);
        }

        void setBgLine(LyricLine bg) {
            bgLineData = bg;
            if (line.isDuet) bgLineData.isDuet = true;
            bgLine = new LineState(this, bg, true);
            double bgStart = bg.words.isEmpty() ? bg.startTime : bg.words.get(0).startTime;
            double mainStart = line.words.isEmpty() ? line.startTime : line.words.get(0).startTime;
            isBgFirst = bgStart < mainStart;
        }

        void buildLayouts(float availableWidth) {
            mainLayout = new LineLayout();
            mainLayout.build(line, player.mainPaint, availableWidth,
                    player.mainPaint.getTextSize(), player.isNonDynamic);
            if (bgLineData != null) {
                bgLayout = new LineLayout();
                bgLayout.build(bgLineData, player.bgPaint, availableWidth,
                        player.bgPaint.getTextSize(), player.isNonDynamic);
            } else bgLayout = null;
            transLayout = (player.showTranslation
                    && line.translatedLyric != null && line.translatedLyric.length() > 0)
                    ? LineLayout.buildText(line.translatedLyric, player.subPaint, availableWidth,
                    player.subPaint.getTextSize(), player.subPaint.getTextSize() * 1.5f, line.isDuet)
                    : null;
            romanLayout = (player.showRomanization
                    && line.romanLyric != null && line.romanLyric.length() > 0)
                    ? LineLayout.buildText(line.romanLyric, player.subPaint, availableWidth,
                    player.subPaint.getTextSize(), player.subPaint.getTextSize() * 1.5f, line.isDuet)
                    : null;
            double leafH = mainLayout.mainHeight
                    + (transLayout != null ? transLayout.mainHeight : 0)
                    + (romanLayout != null ? romanLayout.mainHeight : 0);
            leafHeight = leafH;
            mainLine.prepareMask();
            if (bgLine != null) bgLine.prepareMask();
        }

        void rebuildMasks() {
            mainLine.prepareMask();
            if (bgLine != null) bgLine.prepareMask();
        }

        /** Recomputes group geometry; notifies layout calculator when height changes. */
        void updateMetrics() {
            if (mainLayout == null) return;
            double pad = GROUP_PADDING_EM * player.em;
            double gap = GROUP_GAP_EM * player.em;
            boolean hasBg = bgLine != null;
            boolean shouldBgFirst = hasBg && !player.alwaysPostpositionBackground && isBgFirst;
            double bgH = hasBg && bgLayout != null ? bgLayout.mainHeight : 0;
            boolean bgInFlow = hasBg && (shouldBgFirst || isActive || !player.isPlaying);
            double mTop = pad / 2.0 + (shouldBgFirst ? bgH + gap : 0);
            double bTop = shouldBgFirst ? pad / 2.0 : mTop + leafHeight + gap;
            double h = pad + leafHeight + (bgInFlow ? bgH + gap : 0);
            boolean changed = Math.abs(h - height) > 0.001;
            mainTop = mTop; bgTop = bTop; height = h;
            if (changed && orderIndex >= 0 && orderIndex < player.layoutCalc.getLineCount()) {
                player.notifyGroupHeightChanged(this);
            }
        }

        void setTransform(double top, boolean immediate, double delay, boolean isActive,
                          double opacity, double blur, boolean inBrightnessWindow) {
            this.top = top;
            this.delay = delay;
            this.isActive = isActive;
            this.opacityTarget = opacity;
            this.blurTarget = blur;
            this.inBrightnessWindow = inBrightnessWindow;

            boolean playing = player.isPlaying;
            int mode = isActive ? LineState.MODE_GRADIENT : LineState.MODE_SOLID;
            double scaleAspect = player.enableScale ? 97 : 100;
            double mainScale = (!isActive && playing) ? scaleAspect : 100;
            mainLine.setMode(mode);
            if (player.enableSpring) mainLine.scale.setTargetPosition(mainScale);
            else mainLine.scale.setPosition(mainScale);
            if (bgLine != null) {
                bgLine.setMode(mode);
                double bgScale = (!isActive && playing) ? 75 : 100;
                if (player.enableSpring) bgLine.scale.setTargetPosition(bgScale);
                else bgLine.scale.setPosition(bgScale);
            }

            boolean shouldBgFirst = !player.alwaysPostpositionBackground && isBgFirst;
            double hiddenSlideY = shouldBgFirst ? 80 : -80;
            double targetBgSlide = (isActive || !playing) ? 0 : hiddenSlideY;

            if (immediate || !player.enableSpring) {
                posY.setPosition(top);
                bgSlideY.setPosition(targetBgSlide);
            } else {
                posY.setTargetPosition(top, delay);
                bgSlideY.setTargetPosition(targetBgSlide, delay);
            }
            updateMetrics();
        }

        void update(double delta) {
            if (player.enableSpring) {
                posY.update(delta);
                bgSlideY.update(delta);
                mainLine.scale.update(delta);
                if (bgLine != null) bgLine.scale.update(delta);
            }
            // CSS transitions: opacity 0.4s ease, filter 0.4s ease
            opacityShown = approach(opacityShown, opacityTarget, delta, 400);
            blurShown = approach(blurShown, blurTarget, delta, 400);
            mainLine.update(delta);
            if (bgLine != null) bgLine.update(delta);
        }

        static double approach(double cur, double target, double delta, double durationMs) {
            if (Math.abs(target - cur) < 1e-5) return target;
            double tau = durationMs / 3.0;
            return cur + (target - cur) * (1 - Math.exp(-delta / tau));
        }

        boolean isInRenderRange(boolean includeOverscan) {
            double top = posY.getCurrentPosition();
            double vh = player.getHeight();
            if (vh <= 0 || height <= 0) return false;
            double overscan = includeOverscan ? player.layoutConfig.overscanPx : 0;
            return top < vh + overscan && top + height > -overscan;
        }

        void draw(Canvas cv) {
            double curY = posY.getCurrentPosition();
            float alpha = (float) clamp01(opacityShown);
            double blurCss = (player.enableBlur && blurShown > 0.01) ? Math.min(5.0, blurShown) : 0;

            // Arc (fan) layout: rotate every line around a pivot at the left edge of the screen,
            // at the same height as the focal line. The angle grows linearly with the signed
            // distance from the focal line (normalised by half the view height, so the max
            // angle is reached at the screen edge), like the reference sketch.
            boolean arc = player.enableArcLayout;
            if (arc) {
                double focalY = player.getHeight() * player.layoutConfig.alignPosition;
                float arcDeg = player.arcDegFor(this, curY);
                cv.save();
                cv.rotate(arcDeg, 0f, (float) focalY);
            }

            // Selection chrome: rounded background + checkbox in front of the line.
            boolean selected = player.selectionMode && player.selectedLines.contains(orderIndex);
            if (player.selectionMode || selected) {
                drawSelectionChrome(cv, curY, alpha, selected);
            } else if (orderIndex == player.pressedLineIndex || orderIndex == player.flashLineIndex) {
                drawPressChrome(cv, curY, alpha);
            }

            float mainY = (float) (curY + mainTop);
            float subTop = (float) (curY + mainTop + (mainLayout != null ? mainLayout.mainHeight : 0));
            mainLine.draw(cv, mainY, alpha, blurCss, transLayout, romanLayout, subTop);

            if (bgLine != null && bgLayout != null) {
                double slideY = bgSlideY.getCurrentPosition();
                double bgH = bgLayout.mainHeight;
                double activeProgress = clamp01(1 - Math.abs(slideY) / 80.0);
                bgLine.presentationScale = 0.8 + activeProgress * 0.2;
                double bgY = curY + bgTop + (slideY / 100.0) * bgH;
                boolean bgVisible = !player.isPlaying || isActive;
                boolean shouldFirst = !player.alwaysPostpositionBackground && isBgFirst;
                double targetHiddenY = shouldFirst ? 80 : -80;
                boolean hidden = Math.abs(slideY - targetHiddenY) < 0.1 && !isActive;
                if (bgVisible && !hidden) {
                    bgLine.draw(cv, (float) bgY, (float) (alpha * BG_OPACITY), blurCss, null, null, 0);
                }
            }
            if (arc) cv.restore();
        }

        /** Rounded row background shown while pressed / right after a tap (no checkbox). */
        void drawPressChrome(Canvas cv, double curY, float lineAlpha) {
            final PlayerView p = player;
            final double em = p.em;
            final float radius = (float) (0.25 * em);
            final float padX = (float) (p.paddingX - 0.35 * em);
            float alpha = lineAlpha;
            if (orderIndex == p.flashLineIndex && PRESS_FLASH_MS > 0 && orderIndex != p.pressedLineIndex) {
                alpha *= (float) Math.max(0, Math.min(1, p.flashRemainMs / PRESS_FLASH_MS));
            }
            float left = padX;
            float right = p.getWidth() - padX;
            float top = (float) (curY + mainTop - 0.15 * em);
            float bottom = (float) (curY + mainTop + leafHeight + 0.15 * em);
            p.selBgPaint.setColor(Color.argb(clamp255(0.12 * alpha), 255, 255, 255));
            p.selRect.set(left, top, right, bottom);
            cv.drawRoundRect(p.selRect, radius, radius, p.selBgPaint);
        }

        /** Rounded row background used in selection mode; checkbox sits in front of the line. */
        void drawSelectionChrome(Canvas cv, double curY, float lineAlpha, boolean selected) {
            final PlayerView p = player;
            final float density = p.getResources().getDisplayMetrics().density;
            final double em = p.em;
            final float radius = (float) (0.25 * em);
            final float padX = (float) (p.paddingX - 0.35 * em);
            float left = padX;
            float right = p.getWidth() - padX;
            float top = (float) (curY + mainTop - 0.15 * em);
            float bottom = (float) (curY + mainTop + leafHeight + 0.15 * em);

            if (selected) {
                p.selBgPaint.setColor(Color.argb(clamp255(0.16 * lineAlpha), 255, 255, 255));
            } else {
                p.selBgPaint.setColor(Color.argb(clamp255(0.06 * lineAlpha), 255, 255, 255));
            }
            p.selRect.set(left, top, right, bottom);
            cv.drawRoundRect(p.selRect, radius, radius, p.selBgPaint);

            float boxSize = (float) (0.55 * em);
            float boxLeft = (float) (p.paddingX + (p.selectionInset - boxSize) * 0.45);
            float boxTop = (float) (curY + mainTop + mainLayout.lineHeight * 0.5 - boxSize * 0.5);
            float boxRadius = boxSize * 0.28f;
            p.selRect.set(boxLeft, boxTop, boxLeft + boxSize, boxTop + boxSize);
            if (selected) {
                p.selBgPaint.setColor(Color.argb(clamp255(lineAlpha), 255, 255, 255));
                cv.drawRoundRect(p.selRect, boxRadius, boxRadius, p.selBgPaint);
                p.selCheckPaint.setStrokeWidth(2.0f * density);
                p.selCheckPaint.setColor(Color.argb(clamp255(lineAlpha), 0x10, 0x13, 0x18));
                p.selCheckPath.reset();
                p.selCheckPath.moveTo(boxLeft + boxSize * 0.24f, boxTop + boxSize * 0.52f);
                p.selCheckPath.lineTo(boxLeft + boxSize * 0.43f, boxTop + boxSize * 0.72f);
                p.selCheckPath.lineTo(boxLeft + boxSize * 0.76f, boxTop + boxSize * 0.30f);
                cv.drawPath(p.selCheckPath, p.selCheckPaint);
            } else {
                p.selBoxPaint.setStrokeWidth(1.6f * density);
                p.selBoxPaint.setColor(Color.argb(clamp255(0.55 * lineAlpha), 255, 255, 255));
                cv.drawRoundRect(p.selRect, boxRadius, boxRadius, p.selBoxPaint);
            }
        }
    }

    // =====================================================================
    // LineState — word mask, brightness crossfade, emphasis & float animations
    // =====================================================================
    static class LineState {
        static final int MODE_SOLID = 0, MODE_GRADIENT = 1;

        final Group group;
        final LyricLine data;
        final boolean isBG;
        final Spring scale = new Spring(100);
        double presentationScale = 1;
        int mode = MODE_SOLID;
        double activeProgress = 0;   // 0 = solid (dim 0.2), 1 = gradient (mask 1/0.4)
        double settleBlend = 0;      // emphasis settle factor after disable
        double frozenRelTime = 0;    // animation time frozen when disabled
        MaskTimeline mask;

        LineState(Group g, LyricLine l, boolean isBG) {
            group = g;
            data = l;
            this.isBG = isBG;
        }

        void prepareMask() {
            LineLayout layout = isBG ? group.bgLayout : group.mainLayout;
            if (layout == null || layout.nonDynamic) { mask = null; return; }
            mask = MaskTimeline.build(layout, data, layout.fontSize, group.player.wordFadeWidth);
        }

        void setMode(int m) {
            if (m == mode) return;
            if (mode == MODE_GRADIENT && m == MODE_SOLID) {
                frozenRelTime = group.player.timeline.currentTime - data.startTime;
                settleBlend = 1.0;
            }
            mode = m;
            if (m == MODE_GRADIENT) settleBlend = 1.0;
        }

        void update(double delta) {
            double target = mode == MODE_GRADIENT ? 1 : 0;
            double dur = mode == MODE_GRADIENT ? 300 : 450;
            activeProgress = Group.approach(activeProgress, target, delta, dur);
            if (mode == MODE_SOLID && settleBlend > 0) {
                settleBlend = Math.max(0, settleBlend - delta / EMPHASIZE_SETTLE_MS);
            }
        }

        void draw(Canvas canvas, float lineTop, float groupAlpha, double blurCss,
                  LineLayout trans, LineLayout roman, float subTopY) {
            final LineLayout layout = isBG ? group.bgLayout : group.mainLayout;
            if (layout == null || layout.mainHeight <= 0) return;
            final PlayerView player = group.player;
            double sc = (scale.getCurrentPosition() / 100.0) * presentationScale;
            float density = player.getResources().getDisplayMetrics().density;
            float width = player.getWidth();
            float left = (float) player.paddingX;
            float right = width - left;
            float pivotX = data.isDuet ? right : left;
            float leafH = (float) (isBG ? layout.mainHeight : group.leafHeight);
            float pivotY = lineTop + leafH / 2f;
            canvas.save();
            canvas.translate(pivotX, pivotY);
            canvas.scale((float) sc, (float) sc);
            canvas.translate(-pivotX, -pivotY);
            canvas.translate(left, 0);
            if (player.selectionMode) canvas.translate((float) player.selectionInset, 0);

            final Paint paint = isBG ? player.bgPaint : player.mainPaint;
            paint.setShader(null);
            paint.clearShadowLayer();
            BlurMaskFilter bmf = blurCss > 0.01
                    ? new BlurMaskFilter((float) (blurCss * density), BlurMaskFilter.Blur.NORMAL) : null;
            paint.setMaskFilter(bmf);
            Paint.FontMetrics fm = paint.getFontMetrics();
            float baseOff = layout.lineHeight / 2f - (fm.ascent + fm.descent) / 2f;
            double p = activeProgress;
            boolean dyn = !layout.nonDynamic;
            boolean useMask = dyn && mask != null;
            double k = (mode == MODE_GRADIENT) ? 1.0 : settleBlend;
            final double sungGrow = player.enableSungScale ? player.sungScaleAmount : 0.0;
            double relTime = (mode == MODE_GRADIENT)
                    ? (player.timeline.currentTime - data.startTime) : frozenRelTime;
            double fontSize = layout.fontSize;
            // LRC (non-dynamic) lines have no word timings: sweep the whole line linearly by
            // time, same as the translation/romanization sub lines, so every line type wipes.
            float lrcDur = (float) Math.max(0, data.endTime - data.startTime);
            double lrcFrac = (mode == MODE_GRADIENT && !dyn && lrcDur > 0)
                    ? clamp01(relTime / lrcDur) : 0.0;
            float[] rowWidths = null;
            float[] rowFracs = null;
            if (!dyn && lrcFrac > 0) {
                int rc = Math.max(1, layout.rowCount);
                rowWidths = new float[rc];
                rowFracs = new float[rc];
                computeRowAllocation(layout, lrcFrac, rowWidths, rowFracs);
            }

            // Edge glow pass: stroke-only text with a blur, drawn before the fill so the
            // halo hugs the glyph outline instead of brightening the glyph's centre.
            if (player.enableTextGlow) {
                float glowAlpha = (float) (player.textGlowStrength * groupAlpha * (0.28 + 0.72 * p));
                if (glowAlpha > 0.004f) {
                    Paint gp = player.glowPaint;
                    gp.setShader(null);
                    gp.setTypeface(paint.getTypeface());
                    gp.setTextSize(paint.getTextSize());
                    gp.clearShadowLayer();
                    gp.setStyle(Paint.Style.STROKE);
                    gp.setStrokeWidth(Math.max(1f, (float) (fontSize * 0.09)));
                    gp.setStrokeJoin(Paint.Join.ROUND);
                    gp.setMaskFilter(new BlurMaskFilter((float) (fontSize * 0.20),
                            BlurMaskFilter.Blur.NORMAL));
                    int grgb = player.textColor & 0x00ffffff;
                    gp.setColor(Color.argb(clamp255(glowAlpha),
                            Color.red(grgb), Color.green(grgb), Color.blue(grgb)));
                    for (int i = 0; i < layout.atoms.size(); i++) {
                        LineLayout.Atom a = layout.atoms.get(i);
                        if (a.isSpace || a.text.length() == 0) continue;
                        float baseline = lineTop + a.rowTop + baseOff;
                        canvas.drawText(a.text, a.x, baseline, gp);
                    }
                    gp.setMaskFilter(null);
                    gp.setStyle(Paint.Style.FILL);
                }
            }

            for (int i = 0; i < layout.atoms.size(); i++) {
                LineLayout.Atom a = layout.atoms.get(i);
                if (a.isSpace || a.text.length() == 0) continue;
                float baseline = lineTop + a.rowTop + baseOff;
                float sx = 0, fw = 0;
                if (useMask && a.maskIndex >= 0 && a.maskIndex < mask.count) {
                    double maskPos = mask.sample(a.maskIndex, relTime);
                    sx = (float) (a.x + a.width + layout.fontSize + maskPos);
                    fw = (float) mask.fadeWidths[a.maskIndex];
                }
                EmphParams ep = (a.emphasized && a.chars != null && a.chars.size() > 0)
                        ? computeEmph(a, data) : null;
                if (ep != null) {
                    int totalChars = ep.anchorCharCount;
                    paint.setShader(null);
                    for (int ci = 0; ci < a.chars.size(); ci++) {
                        LineLayout.Atom ch = a.chars.get(ci);
                        int charIdx = a.chunkCharOffset + ci;
                        // 强调(放大/辉光/上浮)不再走独立时间轴，而是跟随该字的扫光进度，
                        // 避免出现“字先放大再被扫光”的错位感。
                        double charLeft = a.x + ch.x;
                        double sweep = 1.0;
                        if (useMask) {
                            sweep = fw > 0
                                    ? clamp01((sx + fw - charLeft) / (ch.width + fw))
                                    : 0.0;
                        }
                        double transX = sweep <= 0 ? 0 : emphasizedTransX(sweep) * k;
                        double glowLevel = transX * ep.blur;
                        double amount = ep.amount;
                        double sScale = (1 + transX * 0.1 * amount) * (1 + sungGrow * k * sweep);
                        double offX = -transX * 0.03 * amount * (totalChars / 2.0 - charIdx) * fontSize;
                        double offY = -transX * 0.025 * amount * fontSize;
                        double fy = emphasizedFloat(sweep, isBG) * fontSize * k;
                        float cx = a.x + ch.x + ch.width / 2f;
                        float cy = baseline + (fm.ascent + fm.descent) / 2f;
                        canvas.save();
                        canvas.translate((float) offX, (float) (offY + fy));
                        canvas.translate(cx, cy);
                        canvas.scale((float) sScale, (float) sScale);
                        canvas.translate(-cx, -cy);
                        // DOM 里 mask 作用在整个词元素上，text-shadow 也会被遮罩压暗；
                        // 这里把辉光 alpha 乘上该字当前的扫光亮度，避免字还没被扫亮就先冒出辉光
                        double lit = alphaAt(a.x + ch.x + ch.width / 2f, sx, fw, p);
                        paint.clearShadowLayer();
                        if (glowLevel * lit > 0.005) {
                            double glowAlpha = Math.min(1.0, glowLevel * lit);
                            float radius = (float) (Math.min(0.3, ep.blur * 0.3) * fontSize);
                            int trgb = player.textColor & 0x00ffffff;
                            paint.setShadowLayer(radius, 0, 0,
                                    Color.argb(clamp255(glowAlpha * groupAlpha),
                                            Color.red(trgb), Color.green(trgb), Color.blue(trgb)));
                        }
                        applyAlpha(paint, a.x + ch.x, a.x + ch.x + ch.width, sx, fw, p, groupAlpha, dyn, useMask);
                        canvas.drawText(ch.text, a.x + ch.x, baseline, paint);
                        canvas.restore();
                    }
                    paint.clearShadowLayer();
                } else {
                    double yOff = 0;
                    if (dyn) {
                        double delay = a.startTime - data.startTime;
                        double dur = Math.max(1000, a.endTime - a.startTime);
                        double prog = dur > 0 ? clamp01((relTime - delay) / dur) : 1;
                        double eased = Easing.EASE_OUT.at(prog);
                        double up = (isBG ? 0.1 : 0.05) * fontSize;
                        yOff = -up * eased * k;
                    }
                    paint.clearShadowLayer();
                    if (!dyn && lrcFrac > 0) {
                        // LRC line: wipe the whole line left-to-right over its own duration
                        float rowW = (rowWidths != null && a.row >= 0 && a.row < rowWidths.length)
                                ? rowWidths[a.row] : (a.x + a.width);
                        double rowFrac = (rowFracs != null && a.row >= 0 && a.row < rowFracs.length)
                                ? rowFracs[a.row] : lrcFrac;
                        float front = rowW * (float) rowFrac;
                        float lfw = Math.max(1f, layout.fontSize * 1.6f);
                        double sweep = clamp01((front + lfw - a.x) / (a.width + lfw));
                        double grow = 1.0 + sungGrow * k * sweep;
                        if (grow > 1.0005) {
                            float cx = a.x + a.width / 2f;
                            float cy = baseline + (fm.ascent + fm.descent) / 2f;
                            canvas.save();
                            canvas.translate(cx, cy);
                            canvas.scale((float) grow, (float) grow);
                            canvas.translate(-cx, -cy);
                            drawPlainSweep(canvas, layout, paint, a, baseline, lrcFrac, rowWidths, rowFracs, groupAlpha);
                            canvas.restore();
                        } else {
                            drawPlainSweep(canvas, layout, paint, a, baseline, lrcFrac, rowWidths, rowFracs, groupAlpha);
                        }
                    } else {
                        // 正在播放的行：已唱（已扫过）的词稍微放大一点，未唱的部分保持原字号
                        double grow = 1.0;
                        if (useMask) {
                            double sweep = fw > 0 ? clamp01((sx + fw - a.x) / (a.width + fw)) : 0.0;
                            grow = 1.0 + sungGrow * k * sweep;
                        }
                        if (grow > 1.0005) {
                            float cx = a.x + a.width / 2f;
                            float cy = baseline + (float) yOff + (fm.ascent + fm.descent) / 2f;
                            canvas.save();
                            canvas.translate(cx, cy);
                            canvas.scale((float) grow, (float) grow);
                            canvas.translate(-cx, -cy);
                            applyAlpha(paint, a.x, a.x + a.width, sx, fw, p, groupAlpha, dyn, useMask);
                            canvas.drawText(a.text, a.x, baseline + (float) yOff, paint);
                            canvas.restore();
                        } else {
                            applyAlpha(paint, a.x, a.x + a.width, sx, fw, p, groupAlpha, dyn, useMask);
                            canvas.drawText(a.text, a.x, baseline + (float) yOff, paint);
                        }
                    }
                }
            }

            // translation / romanization sub lines (main line only); the whole line leaf
            // is blurred in AMLL (filter is on the parent element), so sub lines share the
            // same blur filter as the main line.
            if (!isBG && (trans != null || roman != null)) {
                Paint sp = player.subPaint;
                sp.setShader(null);
                sp.setMaskFilter(bmf);
                sp.clearShadowLayer();
                Paint.FontMetrics sfm = sp.getFontMetrics();
                float lineH = sp.getTextSize() * 1.5f;
                float sbase = lineH / 2f - (sfm.ascent + sfm.descent) / 2f;
                float fadeW = Math.max(1f, sp.getTextSize() * 1.6f);
                // Sub lines are line-timed (no per-word timings exist for translations),
                // so the wipe front advances linearly over the line's duration and every
                // character brightens as the front passes it — same look as the word wipe.
                // Non-dynamic (LRC) lines have no mask, so fall back to the line's own
                // start/end duration for the sweep.
                float dur = (mask != null && mask.totalDuration > 0)
                        ? (float) mask.totalDuration
                        : (float) Math.max(0, data.endTime - data.startTime);
                double frac = (mode == MODE_GRADIENT && dur > 0)
                        ? clamp01(relTime / dur) : 0.0;
                drawSubLine(canvas, trans, sp, subTopY, sbase, fadeW, frac, groupAlpha);
                if (roman != null && roman.mainHeight > 0) {
                    float y2 = subTopY + (trans != null ? trans.mainHeight : 0);
                    drawSubLine(canvas, roman, sp, y2, sbase, fadeW, frac, groupAlpha);
                }
            }
            canvas.restore();
        }

        /** Draws one LRC (non-dynamic) atom with a smooth left-to-right sweep over its own row. */
        private void drawPlainSweep(Canvas canvas, LineLayout layout, Paint paint,
                                           LineLayout.Atom a, float baseline, double frac,
                                           float[] rowWidths, float[] rowFracs, float groupAlpha) {
            final int rgb = group.player.textColor & 0x00ffffff;
            float rowW = (rowWidths != null && a.row >= 0 && a.row < rowWidths.length)
                    ? rowWidths[a.row] : (a.x + a.width);
            double rowFrac = (rowFracs != null && a.row >= 0 && a.row < rowFracs.length)
                    ? rowFracs[a.row] : frac;
            float front = rowW * (float) rowFrac;
            float fadeW = Math.max(1f, layout.fontSize * 1.6f);
            float x0 = a.x, x1 = a.x + a.width;
            paint.setShader(null);
            if (rowFrac >= 1.0) {
                paint.setColor(Color.argb(clamp255(groupAlpha), Color.red(rgb), Color.green(rgb), Color.blue(rgb)));
                canvas.drawText(a.text, a.x, baseline, paint);
                return;
            }
            if (rowFrac <= 0.0 || front <= x0) {
                paint.setColor(Color.argb(clamp255(0.3 * groupAlpha), Color.red(rgb), Color.green(rgb), Color.blue(rgb)));
                canvas.drawText(a.text, a.x, baseline, paint);
                return;
            }
            float len = x1 - x0;
            if (len <= 0.0001f) len = 0.0001f;
            // stops: atom start, sweep start (front - fadeW), sweep end (front), atom end.
            // Everything left of the front stays lit (t = 1), the band just ahead of the
            // front ramps 0.3 -> 1, everything right of it stays at the rest alpha.
            float[] xs = new float[] { x0, clamp(front - fadeW, x0, x1), clamp(front, x0, x1), x1 };
            float[] pos = new float[4];
            int[] cols = new int[4];
            int n = 0;
            for (int i = 0; i < 4; i++) {
                float posI = (xs[i] - x0) / len;
                double t = clamp01((front - xs[i]) / fadeW);
                double alpha = 0.3 + 0.7 * t;
                int color = Color.argb(clamp255(alpha * groupAlpha), Color.red(rgb), Color.green(rgb), Color.blue(rgb));
                if (n > 0 && Math.abs(posI - pos[n - 1]) < 0.0005f) {
                    cols[n - 1] = color;
                    pos[n - 1] = posI;
                    continue;
                }
                pos[n] = posI;
                cols[n] = color;
                n++;
            }
            if (n <= 1) {
                paint.setColor(cols[0]);
                canvas.drawText(a.text, a.x, baseline, paint);
                return;
            }
            float[] pArr = new float[n];
            int[] cArr = new int[n];
            System.arraycopy(pos, 0, pArr, 0, n);
            System.arraycopy(cols, 0, cArr, 0, n);
            for (int i = 1; i < n; i++) {
                if (pArr[i] <= pArr[i - 1]) pArr[i] = pArr[i - 1] + 0.0005f;
            }
            paint.setAlpha(255);
            paint.setShader(new LinearGradient(x0, 0, x1, 0, cArr, pArr, Shader.TileMode.CLAMP));
            canvas.drawText(a.text, a.x, baseline, paint);
            paint.setShader(null);
        }

        private static void computeRowAllocation(LineLayout ll, double frac,
                                                float[] rowWidths, float[] rowFracs) {
            int rc = rowWidths.length;
            for (int r = 0; r < rc; r++) rowWidths[r] = 0f;
            for (int i = 0; i < ll.atoms.size(); i++) {
                LineLayout.Atom a = ll.atoms.get(i);
                if (a.row >= 0 && a.row < rc) {
                    rowWidths[a.row] = Math.max(rowWidths[a.row], a.x + a.width);
                }
            }
            double totalW = 0;
            for (int r = 0; r < rc; r++) totalW += Math.max(1f, rowWidths[r]);
            double acc = 0;
            for (int r = 0; r < rc; r++) {
                double share = Math.max(1f, rowWidths[r]) / totalW;
                rowFracs[r] = (float) clamp01((frac - acc) / share);
                acc += share;
            }
        }

        /** Draws one sub line (translation / romanization) with a left-to-right per-char wipe. */
        private void drawSubLine(Canvas canvas, LineLayout ll, Paint sp, float topY, float sbase,
                                       float fadeW, double frac, float groupAlpha) {
            if (ll == null || ll.mainHeight <= 0) return;
            final int rgb = group.player.textColor & 0x00ffffff;
            int rc = Math.max(1, ll.rowCount);
            float[] rw = new float[rc];
            float[] rf = new float[rc];
            computeRowAllocation(ll, frac, rw, rf);
            for (int i = 0; i < ll.atoms.size(); i++) {
                LineLayout.Atom a = ll.atoms.get(i);
                double rowFrac = (a.row >= 0 && a.row < rc) ? rf[a.row] : frac;
                float rowW = (a.row >= 0 && a.row < rc) ? rw[a.row] : ll.contentWidth;
                float front = rowW * (float) rowFrac;
                double t = rowFrac >= 1.0 ? 1.0 : (rowFrac <= 0.0 ? 0.0
                        : clamp01((front - a.x) / fadeW));
                double alpha = 0.3 + 0.7 * t;
                sp.setColor(Color.argb(clamp255(alpha * groupAlpha), Color.red(rgb), Color.green(rgb), Color.blue(rgb)));
                canvas.drawText(a.text, a.x, topY + a.rowTop + sbase, sp);
            }
        }

        /** Sets Paint shader (piecewise-linear alpha) or falls back to uniform color. */
        private void applyAlpha(Paint paint, float x0, float x1, float sx, float fw,
                                       double p, float groupAlpha, boolean dyn, boolean useMask) {
            final int rgb = group.player.textColor & 0x00ffffff;
            if (!dyn) {
                paint.setShader(null);
                paint.setColor(Color.argb(clamp255(groupAlpha), Color.red(rgb), Color.green(rgb), Color.blue(rgb)));
                return;
            }
            if (!useMask) {
                double a = (p + 0.2 * (1 - p)) * groupAlpha;
                paint.setShader(null);
                paint.setColor(Color.argb(clamp255(a), Color.red(rgb), Color.green(rgb), Color.blue(rgb)));
                return;
            }
            float len = x1 - x0;
            if (len <= 0.0001f) len = 0.0001f;
            float ax = clamp(sx, x0, x1);
            float bx = clamp(sx + fw, x0, x1);
            // 4 candidate stops (x0, ax, bx, x1) — dedupe equal positions
            float[] xs = new float[] { x0, ax, bx, x1 };
            float[] pos = new float[4];
            int[] cols = new int[4];
            int n = 0;
            for (int i = 0; i < 4; i++) {
                float posI = (xs[i] - x0) / len;
                double a = alphaAt(xs[i], sx, fw, p) * groupAlpha;
                int color = Color.argb(clamp255(a), Color.red(rgb), Color.green(rgb), Color.blue(rgb));
                if (n > 0 && Math.abs(posI - pos[n - 1]) < 0.0005f) {
                    cols[n - 1] = color;
                    pos[n - 1] = posI;
                    continue;
                }
                pos[n] = posI;
                cols[n] = color;
                n++;
            }
            if (n <= 1 || (cols[0] == cols[n - 1] && n <= 2)) {
                paint.setShader(null);
                paint.setColor(cols[0]);
                return;
            }
            float[] pArr = new float[n];
            int[] cArr = new int[n];
            System.arraycopy(pos, 0, pArr, 0, n);
            System.arraycopy(cols, 0, cArr, 0, n);
            // ensure strictly increasing positions
            for (int i = 1; i < n; i++) {
                if (pArr[i] <= pArr[i - 1]) pArr[i] = pArr[i - 1] + 0.0005f;
            }
            if (pArr[n - 1] > 1f) {
                // clamp: rescale
                float maxP = pArr[n - 1];
                for (int i = 0; i < n; i++) pArr[i] = pArr[i] / maxP;
            }
            // Paint alpha is multiplied into shader colors, so it must be 255 here;
            // the previous atom may have left a dim alpha (0.2 / 0.4) in paint.color.
            paint.setAlpha(255);
            paint.setShader(new LinearGradient(x0, 0, x1, 0, cArr, pArr, Shader.TileMode.CLAMP));
        }

        static double alphaAt(double x, double sx, double fw, double p) {
            double t = fw > 0 ? clamp01((x - sx) / fw) : 1;
            double grad = 1.0 + (0.4 - 1.0) * t;
            return p * grad + 0.2 * (1 - p);
        }
    }

    // =====================================================================
    // Emphasis helpers (port of dom/animation/emphasize)
    // =====================================================================
    static final class EmphParams {
        double amount, blur, de, du, animateDu;
        int anchorCharCount;
    }

    static EmphParams computeEmph(LineLayout.Atom a, LyricLine data) {
        EmphParams ep = new EmphParams();
        double duration = a.chunkEnd - a.chunkStart;
        double delay = a.chunkStart - data.startTime;
        double de = Math.max(0, delay);
        double du = Math.max(1000, duration);
        int anchor = Math.max(1, a.chunkCharCount);
        double amount = du / 2000.0;
        amount = amount > 1 ? Math.sqrt(amount) : amount * amount * amount;
        double blur = du / 3000.0;
        blur = blur > 1 ? Math.sqrt(blur) : blur * blur * blur;
        amount *= 0.6;
        blur *= 0.5;
        if (a.chunkIsLast) { amount *= 1.6; blur *= 1.5; du *= 1.2; }
        amount = Math.min(1.2, amount);
        blur = Math.min(0.8, blur);
        ep.amount = amount;
        ep.blur = blur;
        ep.de = de;
        ep.du = du;
        ep.animateDu = du;
        ep.anchorCharCount = anchor;
        return ep;
    }

    static final Easing.Fn EMP_BEZ_IN = Easing.bezier(0.2, 0.4, 0.58, 1.0);
    static final Easing.Fn EMP_BEZ_OUT = Easing.bezier(0.3, 0.0, 0.58, 1.0);

    static double empEasing(double x) {
        if (x <= 0) return 0;
        if (x >= 1) return 1;
        if (x < 0.5) return EMP_BEZ_IN.at(x / 0.5);
        return 1 - EMP_BEZ_OUT.at((x - 0.5) / 0.5);
    }

    static double emphasizedTransX(double prog) {
        prog = clamp01(prog);
        double idx = prog * ANIMATION_FRAME_QUANTITY - 1.0;
        if (idx <= 0) return empEasing(1.0 / ANIMATION_FRAME_QUANTITY);
        if (idx >= ANIMATION_FRAME_QUANTITY - 1) return empEasing(1.0);
        int i = (int) idx;
        double frac = idx - i;
        double a = empEasing((i + 1) / (double) ANIMATION_FRAME_QUANTITY);
        double b = empEasing((i + 2) / (double) ANIMATION_FRAME_QUANTITY);
        return a + (b - a) * frac;
    }

    static double floatKey(double x, boolean isBG) {
        double y = Math.sin(x * Math.PI);
        double up = 0.05;
        if (isBG) { y *= 2; up *= 2; }
        return -(y * 0.05 + x * up);
    }

    static double emphasizedFloat(double prog, boolean isBG) {
        prog = clamp01(prog);
        double idx = prog * ANIMATION_FRAME_QUANTITY - 1.0;
        if (idx <= 0) return floatKey(1.0 / ANIMATION_FRAME_QUANTITY, isBG);
        if (idx >= ANIMATION_FRAME_QUANTITY - 1) return floatKey(1.0, isBG);
        int i = (int) idx;
        double frac = idx - i;
        double a = floatKey((i + 1) / (double) ANIMATION_FRAME_QUANTITY, isBG);
        double b = floatKey((i + 2) / (double) ANIMATION_FRAME_QUANTITY, isBG);
        return a + (b - a) * frac;
    }

    // =====================================================================
    // MaskTimeline — port of dom/animation/mask/animator-web.ts
    // =====================================================================
    static final class MaskTimeline {
        int count;
        double totalDuration;
        double padding;
        double[] widths;
        double[] fadeWidths;
        double[][] frameTimes;
        double[][] framePositions;

        static MaskTimeline build(LineLayout layout, LyricLine data, double fontSize, double wordFadeWidth) {
            List<LineLayout.Atom> words = new ArrayList<LineLayout.Atom>();
            for (int i = 0; i < layout.atoms.size(); i++) {
                LineLayout.Atom a = layout.atoms.get(i);
                if (!a.isSpace && a.text != null && a.text.length() > 0) words.add(a);
            }
            if (words.isEmpty()) return null;
            MaskTimeline mt = new MaskTimeline();
            int n = words.size();
            double lineStart = data.startTime;
            double maxEnd = data.endTime;
            for (int i = 0; i < n; i++) maxEnd = Math.max(maxEnd, words.get(i).endTime);
            double total = maxEnd - lineStart;
            if (!(total > 0)) total = 1;
            mt.totalDuration = total;
            mt.padding = fontSize;
            mt.count = n;
            mt.widths = new double[n];
            mt.fadeWidths = new double[n];
            mt.frameTimes = new double[n][];
            mt.framePositions = new double[n][];
            for (int i = 0; i < n; i++) {
                LineLayout.Atom w = words.get(i);
                mt.widths[i] = w.width;
                mt.fadeWidths[i] = w.rowLineHeight * wordFadeWidth;
            }
            for (int i = 0; i < n; i++) {
                double fw = mt.fadeWidths[i];
                double w = mt.widths[i];
                double minOffset = -(w + fontSize * 2 + fw);
                double widthBefore = fw;
                for (int k = 0; k < i; k++) widthBefore += mt.widths[k];
                double initialPos = -widthBefore - w - fontSize - fw;
                Cursor c = new Cursor(initialPos, minOffset, total);
                c.pushClamped();
                for (int j = 0; j < n; j++) {
                    LineLayout.Atom other = words.get(j);
                    double curStamp = other.startTime - lineStart;
                    double staticDur = curStamp - c.lastTimeStamp;
                    if (staticDur > 0) c.step(staticDur, 0);
                    c.lastTimeStamp = curStamp;
                    double dur = Math.max(0, other.endTime - other.startTime);
                    double movePx = mt.widths[j];
                    if (j == 0) movePx += fw * 1.5;
                    if (j == n - 1) movePx += fw * 0.5;
                    c.step(dur, movePx);
                    c.lastTimeStamp += dur;
                }
                int sz = c.times.size();
                mt.frameTimes[i] = new double[sz];
                mt.framePositions[i] = new double[sz];
                for (int k = 0; k < sz; k++) {
                    mt.frameTimes[i][k] = c.times.get(k);
                    mt.framePositions[i][k] = c.poss.get(k);
                }
            }
            return mt;
        }

        /** Samples mask position (px) of word `index` at relative time (ms). */
        double sample(int index, double relTimeMs) {
            if (index < 0 || index >= count) return 0;
            double t = relTimeMs;
            if (t < 0) t = 0;
            if (t > totalDuration) t = totalDuration;
            double nrm = t / totalDuration;
            double[] ts = frameTimes[index];
            double[] ps = framePositions[index];
            int last = ts.length - 1;
            if (last < 0) return 0;
            if (nrm <= ts[0]) return ps[0];
            if (nrm >= ts[last]) return ps[last];
            for (int i = 0; i < last; i++) {
                if (nrm <= ts[i + 1]) {
                    double span = ts[i + 1] - ts[i];
                    double f = span > 1e-12 ? (nrm - ts[i]) / span : 0;
                    return ps[i] + (ps[i + 1] - ps[i]) * f;
                }
            }
            return ps[last];
        }

        static final class Cursor {
            double curPos, lastPos;
            double timeOffset = 0, lastTime = 0, lastTimeStamp = 0;
            final double minOffset, total;
            final ArrayList<Double> times = new ArrayList<Double>();
            final ArrayList<Double> poss = new ArrayList<Double>();

            Cursor(double initialPos, double minOffset, double total) {
                this.curPos = initialPos;
                this.lastPos = initialPos;
                this.minOffset = minOffset;
                this.total = total;
            }

            double clampPos(double pos) {
                if (pos < minOffset) return minOffset;
                if (pos > 0) return 0;
                return pos;
            }

            void pushClamped() {
                double moveOffset = curPos - lastPos;
                double time = clamp01(timeOffset);
                double duration = time - lastTime;
                double msPerPixel = moveOffset != 0 ? Math.abs(duration / moveOffset) : 0;
                if (curPos > minOffset && lastPos < minOffset) {
                    double staticTime = Math.abs(lastPos - minOffset) * msPerPixel;
                    times.add(lastTime + staticTime);
                    poss.add(clampPos(lastPos));
                }
                if (curPos > 0 && lastPos < 0) {
                    double staticTime = Math.abs(lastPos) * msPerPixel;
                    times.add(lastTime + staticTime);
                    poss.add(clampPos(curPos));
                }
                times.add(time);
                poss.add(clampPos(curPos));
                lastPos = curPos;
                lastTime = time;
            }

            void step(double duration, double movePx) {
                timeOffset += duration / total;
                curPos += movePx;
                if (duration > 0) pushClamped();
            }
        }
    }
}
