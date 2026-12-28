package com.maodou.amll;

import java.util.ArrayList;
import java.util.List;

/** Port of AMLL utils/optimize-lyric.ts pipeline. Mutates the given list in place. */
public final class LyricOptimizer {
    public boolean normalizeSpaces = true;
    public boolean resetLineTimestamps = true;
    public boolean syncMainAndBackgroundLines = true;
    public boolean cleanUnintentionalOverlaps = true;
    public boolean tryAdvanceStartTime = true;

    public void optimize(List<LyricLine> lines) {
        if (normalizeSpaces) normalizeSpaces(lines);
        if (resetLineTimestamps) resetLineTimestamps(lines);
        convertExcessiveBackgroundLines(lines);
        if (syncMainAndBackgroundLines) syncMainAndBackgroundLines(lines);
        sortLyricLines(lines);
        if (cleanUnintentionalOverlaps) cleanUnintentionalOverlaps(lines, syncMainAndBackgroundLines);
        if (tryAdvanceStartTime) tryAdvanceStartTime(lines, syncMainAndBackgroundLines);
    }

    private static void normalizeSpaces(List<LyricLine> lines) {
        for (LyricLine line : lines) {
            for (LyricLine.Word w : line.words) {
                if (w.word != null) w.word = w.word.replaceAll("\\s+", " ");
            }
        }
    }

    private static void resetLineTimestamps(List<LyricLine> lines) {
        for (LyricLine line : lines) {
            if (line.words.size() == 1) {
                LyricLine.Word w = line.words.get(0);
                if (w.startTime == 0 && w.endTime == 0 && (line.startTime != 0 || line.endTime != 0)) {
                    w.startTime = line.startTime;
                    w.endTime = line.endTime;
                }
            } else if (line.words.size() > 0) {
                LyricLine.Word first = line.words.get(0);
                LyricLine.Word last = line.words.get(line.words.size() - 1);
                line.startTime = first.startTime;
                line.endTime = last.endTime;
            }
        }
    }

    private static void convertExcessiveBackgroundLines(List<LyricLine> lines) {
        int consecutiveBgCount = 0;
        for (int i = 0; i < lines.size(); i++) {
            LyricLine line = lines.get(i);
            if (line.isBG) {
                consecutiveBgCount++;
                if (i == 0 || consecutiveBgCount > 1) line.isBG = false;
            } else {
                consecutiveBgCount = 0;
            }
        }
    }

    private static void syncMainAndBackgroundLines(List<LyricLine> lines) {
        for (int i = lines.size() - 1; i >= 0; i--) {
            LyricLine line = lines.get(i);
            if (line.isBG) continue;
            if (i + 1 >= lines.size()) continue;
            LyricLine nextLine = lines.get(i + 1);
            if (!nextLine.isBG) continue;

            double finalStart = Math.min(line.startTime, nextLine.startTime);
            double finalEnd = Math.max(line.endTime, nextLine.endTime);
            List<LyricLine.Word> all = new ArrayList<LyricLine.Word>();
            all.addAll(line.words);
            all.addAll(nextLine.words);
            for (LyricLine.Word w : all) {
                if (w.word.trim().length() == 0) continue;
                finalStart = Math.min(finalStart, w.startTime);
                finalEnd = Math.max(finalEnd, w.endTime);
            }
            line.startTime = finalStart;
            line.endTime = finalEnd;
            nextLine.startTime = finalStart;
            nextLine.endTime = finalEnd;
        }
    }

    private static void sortLyricLines(List<LyricLine> lines) {
        List<List<LyricLine>> groups = new ArrayList<List<LyricLine>>();
        List<Double> starts = new ArrayList<Double>();
        List<Integer> origIdx = new ArrayList<Integer>();
        int i = 0;
        while (i < lines.size()) {
            LyricLine main = lines.get(i);
            List<LyricLine> grp = new ArrayList<LyricLine>();
            grp.add(main);
            if (!main.isBG && i + 1 < lines.size() && lines.get(i + 1).isBG) {
                grp.add(lines.get(i + 1));
                i += 2;
            } else {
                i++;
            }
            groups.add(grp);
            starts.add(main.startTime);
            origIdx.add(groups.size() - 1);
        }
        // stable sort by startTime
        List<Integer> order = new ArrayList<Integer>();
        for (int k = 0; k < groups.size(); k++) order.add(k);
        order.sort((a, b) -> {
            int c = Double.compare(starts.get(a), starts.get(b));
            return c != 0 ? c : Integer.compare(a, b);
        });
        lines.clear();
        for (int k : order) lines.addAll(groups.get(k));
    }

    private static void cleanUnintentionalOverlaps(List<LyricLine> lines, boolean syncBg) {
        for (int i = 0; i < lines.size() - 1; i++) {
            LyricLine line = lines.get(i);
            if (line.isBG) continue;
            for (int j = i + 1; j < lines.size(); j++) {
                LyricLine nextLine = lines.get(j);
                if (nextLine.isBG) continue;
                double overlap = line.endTime - nextLine.startTime;
                if (overlap <= 0) break;
                double nextDuration = nextLine.endTime - nextLine.startTime;
                double pctThreshold = nextDuration * 0.1;
                boolean intentional = overlap >= 500 || (overlap > 100 && overlap > pctThreshold);
                if (!intentional) {
                    line.endTime = nextLine.startTime;
                    if (i + 1 < lines.size() && syncBg && lines.get(i + 1).isBG) {
                        lines.get(i + 1).endTime = nextLine.startTime;
                    }
                    break;
                }
            }
        }
    }

    private static void tryAdvanceStartTime(List<LyricLine> lines, boolean syncBg) {
        double prevLineStartTime = 0, prevLineEndTime = 0;
        double prevGroupStart = 0, prevGroupEnd = 0;
        boolean hasPrev = false;
        for (int i = 0; i < lines.size(); i++) {
            LyricLine line = lines.get(i);
            if (line.isBG) continue;
            double origStart = line.startTime;
            double origEnd = line.endTime;
            double advance, safeBoundary;
            if (hasPrev) {
                boolean hadGap = origStart >= prevLineEndTime;
                if (hadGap) {
                    advance = 600;
                    safeBoundary = prevGroupEnd;
                } else {
                    double overlap = prevLineEndTime - origStart;
                    advance = overlap < 400 ? overlap * 0.7 : 400;
                    safeBoundary = prevLineStartTime;
                }
            } else {
                advance = 600;
                safeBoundary = 0;
            }
            double target = line.startTime - advance;
            double newStart = Math.max(safeBoundary, target);
            if (newStart < line.startTime) line.startTime = newStart;
            if (syncBg && i + 1 < lines.size() && lines.get(i + 1).isBG) {
                lines.get(i + 1).startTime = line.startTime;
            }
            if (hasPrev) {
                boolean overlaps = origStart < prevGroupEnd && origEnd > prevGroupStart;
                if (overlaps) {
                    prevGroupStart = Math.min(prevGroupStart, origStart);
                    prevGroupEnd = Math.max(prevGroupEnd, origEnd);
                } else {
                    prevGroupStart = origStart;
                    prevGroupEnd = origEnd;
                }
            } else {
                prevGroupStart = origStart;
                prevGroupEnd = origEnd;
            }
            prevLineStartTime = line.startTime;
            prevLineEndTime = origEnd;
            hasPrev = true;
        }
    }
}
