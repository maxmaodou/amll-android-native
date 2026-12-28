package com.maodou.amll;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/** Port of AMLL lyric-player/base/timeline.ts */
public class TimelineController {
    public static final double MIN_INTERLUDE_GAP = 7000;

    public static class Bounds {
        public final double startTime, endTime;
        public Bounds(double s, double e) { startTime = s; endTime = e; }
    }

    public static class Interlude {
        public final double startTime, endTime;
        public final int anchorLineIndex;
        public Interlude(double s, double e, int a) { startTime = s; endTime = e; anchorLineIndex = a; }
    }

    public interface HighlightListener { void onHighlightRemoved(int index); void onHighlightAdded(int index); }

    private List<Bounds> lyricBounds = new ArrayList<Bounds>();
    private double maxEndTime = 0;
    private List<Interlude> precalculatedInterludes = new ArrayList<Interlude>();
    private int playbackCursor = 0;
    private int interludeCursor = 0;

    private HashSet<Integer> playingGroups = new HashSet<Integer>();
    private HashSet<Integer> highlightedGroups = new HashSet<Integer>();
    private HashSet<Integer> nextPlaying = new HashSet<Integer>();
    private HashSet<Integer> nextHighlighted = new HashSet<Integer>();

    public final List<Integer> addedPlayingIds = new ArrayList<Integer>();
    public final List<Integer> addedHighlightedIds = new ArrayList<Integer>();
    public final List<Integer> removedHighlightedIds = new ArrayList<Integer>();
    private List<Integer> expiredHighlightedIds = new ArrayList<Integer>();

    // snapshot fields
    public double currentTime = 0;
    public int scrollToIndex = 0;
    public Integer latestHighlightedIndex = null;
    public boolean isEndOfSong = false;
    public Interlude activeInterlude = null;

    // diff fields
    public boolean hasChanged = false;
    public boolean isTimeJumped = false;
    public boolean isInterludeChanged = false;
    public boolean isScrollToChanged = false;
    public boolean isEndOfSongChanged = false;

    public HashSet<Integer> getPlayingGroups() { return playingGroups; }
    public HashSet<Integer> getHighlightedGroups() { return highlightedGroups; }

    public void setTimeBounds(List<Bounds> bounds) {
        lyricBounds = bounds;
        precalculatedInterludes = calculateInterludes(bounds);
        double maxEnd = 0;
        for (Bounds b : bounds) maxEnd = Math.max(maxEnd, b.endTime);
        maxEndTime = maxEnd;
        reset();
    }

    private List<Interlude> calculateInterludes(List<Bounds> bounds) {
        List<Interlude> out = new ArrayList<Interlude>();
        double maxEnd = 0;
        for (int i = -1; i < bounds.size() - 1; i++) {
            if (i >= 0) maxEnd = Math.max(maxEnd, bounds.get(i).endTime);
            double gapEnd = Math.max(maxEnd, bounds.get(i + 1).startTime);
            if (gapEnd - maxEnd >= MIN_INTERLUDE_GAP) {
                out.add(new Interlude(maxEnd, gapEnd, i));
            }
        }
        return out;
    }

    public void sync(double time, boolean forceSeek, HighlightListener l) {
        addedPlayingIds.clear();
        addedHighlightedIds.clear();
        removedHighlightedIds.clear();

        Interlude prevInterlude = activeInterlude;
        int prevScrollTo = scrollToIndex;
        boolean prevEnd = isEndOfSong;

        boolean isJump = forceSeek;
        Interlude inter = resolveActiveInterlude(time, isJump);
        activeInterlude = inter;

        boolean isPastLastLine = lyricBounds.size() > 0 && time >= maxEndTime;

        if (isJump) {
            performSeek(time, inter != null || isPastLastLine);
        } else {
            performPlayback(time);
        }

        if (inter != null && playingGroups.isEmpty()) flushAllHighlighted();
        if (isPastLastLine) flushAllHighlighted();

        isInterludeChanged = prevInterlude != inter;
        isScrollToChanged = prevScrollTo != scrollToIndex;
        isEndOfSongChanged = isPastLastLine != prevEnd;

        hasChanged = isJump || !addedPlayingIds.isEmpty() || !addedHighlightedIds.isEmpty()
                || !removedHighlightedIds.isEmpty() || isInterludeChanged || isScrollToChanged || isEndOfSongChanged;

        currentTime = time;

        if (!highlightedGroups.isEmpty()) {
            int maxIndex = -1;
            for (int id : highlightedGroups) if (id > maxIndex) maxIndex = id;
            latestHighlightedIndex = maxIndex;
        } else {
            latestHighlightedIndex = null;
        }
        isEndOfSong = isPastLastLine;
        isTimeJumped = isJump;

        // notify UI listeners
        if (l != null) {
            for (int i = 0; i < removedHighlightedIds.size(); i++) l.onHighlightRemoved(removedHighlightedIds.get(i));
            if (isJump) {
                for (int id : highlightedGroups) l.onHighlightAdded(id);
            } else {
                for (int i = 0; i < addedHighlightedIds.size(); i++) l.onHighlightAdded(addedHighlightedIds.get(i));
            }
        }
    }

    private void performPlayback(double time) {
        List<Integer> toRemove = new ArrayList<Integer>();
        for (int id : playingGroups) {
            if (id < 0 || id >= lyricBounds.size()) { toRemove.add(id); continue; }
            Bounds b = lyricBounds.get(id);
            if (time < b.startTime || b.endTime <= time) toRemove.add(id);
        }
        playingGroups.removeAll(toRemove);

        int cursor = Math.max(0, playbackCursor);
        int len = lyricBounds.size();
        while (cursor < len) {
            Bounds b = lyricBounds.get(cursor);
            if (b.startTime > time) break;
            if (b.startTime <= time && b.endTime > time && !playingGroups.contains(cursor)) {
                playingGroups.add(cursor);
                addedPlayingIds.add(cursor);
            }
            cursor++;
        }
        playbackCursor = cursor;

        expiredHighlightedIds.clear();
        for (int id : highlightedGroups) {
            if (!playingGroups.contains(id)) expiredHighlightedIds.add(id);
        }

        int addedPlayingCount = addedPlayingIds.size();
        int expiredCount = expiredHighlightedIds.size();

        for (int i = 0; i < addedPlayingCount; i++) {
            int id = addedPlayingIds.get(i);
            highlightedGroups.add(id);
            addedHighlightedIds.add(id);
        }

        if (addedPlayingCount > 0) {
            for (int i = 0; i < expiredCount; i++) {
                int id = expiredHighlightedIds.get(i);
                highlightedGroups.remove(id);
                removedHighlightedIds.add(id);
            }
            int minHighlighted = Integer.MAX_VALUE;
            for (int id : highlightedGroups) if (id < minHighlighted) minHighlighted = id;
            if (minHighlighted != Integer.MAX_VALUE) scrollToIndex = minHighlighted;
        }
    }

    private void performSeek(double time, boolean dropLingeringWhenIdle) {
        nextPlaying.clear();
        nextHighlighted.clear();

        int left = 0, right = lyricBounds.size() - 1, firstGreater = lyricBounds.size();
        while (left <= right) {
            int mid = (left + right) >> 1;
            if (lyricBounds.get(mid).startTime > time) { firstGreater = mid; right = mid - 1; }
            else left = mid + 1;
        }

        int anchorIndex = -1;
        for (int i = firstGreater - 1; i >= 0; i--) {
            Bounds b = lyricBounds.get(i);
            if (b.endTime > b.startTime) { anchorIndex = i; break; }
        }

        if (anchorIndex == -1) {
            playbackCursor = firstGreater;
            scrollToIndex = 0;
            commitSeekDiff();
            return;
        }

        double anchorStart = lyricBounds.get(anchorIndex).startTime;
        int minPlaying = -1, minHighlighted = -1;

        for (int i = anchorIndex; i >= 0; i--) {
            Bounds b = lyricBounds.get(i);
            if (b.endTime <= anchorStart) continue;
            if (b.startTime <= time && b.endTime > time) {
                nextPlaying.add(i);
                minPlaying = i;
            }
            nextHighlighted.add(i);
            minHighlighted = i;
        }

        if (dropLingeringWhenIdle && nextPlaying.isEmpty()) nextHighlighted.clear();

        playbackCursor = minPlaying == -1 ? firstGreater : minPlaying;
        scrollToIndex = minHighlighted;

        commitSeekDiff();
    }

    private void commitSeekDiff() {
        List<Integer> removePlaying = new ArrayList<Integer>();
        for (int id : playingGroups) if (!nextPlaying.contains(id)) removePlaying.add(id);
        playingGroups.removeAll(removePlaying);
        for (int id : nextPlaying) {
            if (!playingGroups.contains(id)) { playingGroups.add(id); addedPlayingIds.add(id); }
        }
        List<Integer> removeHi = new ArrayList<Integer>();
        for (int id : highlightedGroups) if (!nextHighlighted.contains(id)) { removeHi.add(id); }
        for (int id : removeHi) { highlightedGroups.remove(id); removedHighlightedIds.add(id); }
        for (int id : nextHighlighted) {
            if (!highlightedGroups.contains(id)) { highlightedGroups.add(id); addedHighlightedIds.add(id); }
        }
    }

    private void flushAllHighlighted() {
        if (highlightedGroups.isEmpty()) return;
        for (int id : highlightedGroups) removedHighlightedIds.add(id);
        highlightedGroups.clear();
    }

    private Interlude resolveActiveInterlude(double time, boolean isSeek) {
        if (precalculatedInterludes.isEmpty()) return null;
        if (isSeek) {
            int cursor = precalculatedInterludes.size();
            int left = 0, right = precalculatedInterludes.size() - 1;
            while (left <= right) {
                int mid = (left + right) >> 1;
                Interlude in = precalculatedInterludes.get(mid);
                if (in.endTime > time) { cursor = mid; right = mid - 1; } else left = mid + 1;
            }
            interludeCursor = cursor;
            if (cursor < precalculatedInterludes.size()) {
                Interlude in = precalculatedInterludes.get(cursor);
                if (time >= in.startTime && time < in.endTime) return in;
            }
            return null;
        }
        while (interludeCursor < precalculatedInterludes.size()) {
            Interlude in = precalculatedInterludes.get(interludeCursor);
            if (time >= in.startTime && time < in.endTime) return in;
            if (time >= in.endTime) interludeCursor++;
            else break;
        }
        return null;
    }

    private void reset() {
        playbackCursor = 0;
        interludeCursor = 0;
        playingGroups.clear();
        highlightedGroups.clear();
        nextPlaying.clear();
        nextHighlighted.clear();
        currentTime = 0;
        scrollToIndex = 0;
        latestHighlightedIndex = null;
        isEndOfSong = false;
        activeInterlude = null;
    }
}
