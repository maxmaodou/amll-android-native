package com.maodou.amll;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parses NetEase Cloud Music YRC (word-by-word) and LRC (line-by-line) lyric text. */
public final class LyricParser {
    private static final Pattern LINE_PATTERN = Pattern.compile("^\\[(\\d+),(\\d+)\\]");
    private static final Pattern WORD_PATTERN = Pattern.compile("^(.*?)\\((\\d+),(\\d+),0\\)");

    /** Ported from AMLL packages/lyric/src/formats/yrc.ts parseYrc */
    public static List<LyricLine> parseYrc(String yrc) {
        List<LyricLine> out = new ArrayList<LyricLine>();
        if (yrc == null) return out;
        String[] lines = yrc.split("\\r?\\n");
        for (String raw : lines) {
            String lineStr = raw.trim();
            if (lineStr.isEmpty()) continue;
            Matcher lm = LINE_PATTERN.matcher(lineStr);
            if (!lm.find()) continue;
            double lineStart = Double.parseDouble(lm.group(1));
            double lineDur = Double.parseDouble(lm.group(2));
            String lineContent = lineStr.substring(lm.end()).trim();
            if (lineContent.isEmpty()) continue;

            List<LyricLine.Word> words = new ArrayList<LyricLine.Word>();
            double lastStart = -1, lastEnd = -1;
            while (true) {
                Matcher wm = WORD_PATTERN.matcher(lineContent);
                if (!wm.find()) break;
                String lastText = wm.group(1);
                double wordStart = Double.parseDouble(wm.group(2));
                double wordDur = Double.parseDouble(wm.group(3));
                if (lastText != null && !lastText.isEmpty() && lastStart != -1) {
                    words.add(new LyricLine.Word(lastText, lastStart, lastEnd));
                }
                lastStart = wordStart;
                lastEnd = wordStart + wordDur;
                lineContent = lineContent.substring(wm.end());
            }
            if (lastStart != -1 && !lineContent.isEmpty()) {
                words.add(new LyricLine.Word(lineContent, lastStart, lastEnd));
            }
            if (words.isEmpty()) continue;

            boolean isBG = isBackgroundLine(words);
            if (isBG) trimBackgroundParens(words);

            LyricLine line = new LyricLine();
            line.startTime = lineStart;
            line.endTime = lineStart + lineDur;
            line.words.addAll(words);
            line.isBG = isBG;
            out.add(line);
        }
        return out;
    }

    private static boolean isBackgroundLine(List<LyricLine.Word> words) {
        if (words.isEmpty()) return false;
        String first = words.get(0).word;
        String last = words.get(words.size() - 1).word;
        return startsWithOpenParen(first) && endsWithCloseParen(last);
    }

    private static boolean startsWithOpenParen(String s) {
        if (s == null || s.isEmpty()) return false;
        char c = s.charAt(0);
        return c == '(' || c == '（';
    }

    private static boolean endsWithCloseParen(String s) {
        if (s == null || s.isEmpty()) return false;
        char c = s.charAt(s.length() - 1);
        return c == ')' || c == '）';
    }

    private static void trimBackgroundParens(List<LyricLine.Word> words) {
        LyricLine.Word first = words.get(0);
        LyricLine.Word last = words.get(words.size() - 1);
        first.word = first.word.substring(1);
        last.word = last.word.substring(0, last.word.length() - 1);
    }

    private static final Pattern LRC_TIME = Pattern.compile("\\[(\\d+):(\\d+)(?:[.:](\\d+))?\\]");

    /** Simple LRC parser producing one-word lines (non-dynamic fallback). */
    public static List<LyricLine> parseLrc(String lrc) {
        List<LyricLine> out = new ArrayList<LyricLine>();
        if (lrc == null) return out;
        String[] lines = lrc.split("\\r?\\n");
        for (String raw : lines) {
            String s = raw.trim();
            if (s.isEmpty()) continue;
            Matcher m = LRC_TIME.matcher(s);
            List<Double> times = new ArrayList<Double>();
            int lastEnd = 0;
            while (m.find()) {
                int min = Integer.parseInt(m.group(1));
                int sec = Integer.parseInt(m.group(2));
                String frac = m.group(3);
                double fracVal = 0;
                if (frac != null) {
                    if (frac.length() == 1) fracVal = Integer.parseInt(frac) / 10.0;
                    else if (frac.length() == 2) fracVal = Integer.parseInt(frac) / 100.0;
                    else fracVal = Integer.parseInt(frac) / 1000.0;
                }
                times.add(min * 60000.0 + sec * 1000.0 + fracVal * 1000.0);
                lastEnd = m.end();
            }
            String text = s.substring(lastEnd).trim();
            if (text.isEmpty() || times.isEmpty()) continue;
            for (double t : times) {
                LyricLine line = new LyricLine();
                line.startTime = t;
                line.endTime = -1; // filled later
                LyricLine.Word w = new LyricLine.Word(text, t, -1);
                line.words.add(w);
                out.add(line);
            }
        }
        out.sort((a, b) -> Double.compare(a.startTime, b.startTime));
        for (int i = 0; i < out.size(); i++) {
            double end = i + 1 < out.size() ? out.get(i + 1).startTime : out.get(i).startTime + 4000;
            LyricLine l = out.get(i);
            l.endTime = end;
            l.words.get(0).endTime = end;
        }
        return out;
    }

    /** Merge translation lines [mm:ss.xx]text onto main lines by start time (nearest match). */
    public static void attachTranslations(List<LyricLine> lines, String tlrc) {
        if (tlrc == null || tlrc.trim().isEmpty()) return;
        List<LyricLine> tlines = parseLrc(tlrc);
        for (LyricLine tl : tlines) {
            int bestIdx = -1;
            double bestDist = 1500;
            for (int i = 0; i < lines.size(); i++) {
                LyricLine l = lines.get(i);
                if (l.isBG) continue;
                double d = Math.abs(l.startTime - tl.startTime);
                if (d < bestDist) { bestDist = d; bestIdx = i; }
            }
            if (bestIdx >= 0) {
                lines.get(bestIdx).translatedLyric = joinText(tl);
            }
        }
    }

    /** Merge romanization lines [mm:ss.xx]text onto main lines by nearest start time. */
    public static void attachRomanizations(List<LyricLine> lines, String romalrc) {
        if (romalrc == null || romalrc.trim().isEmpty()) return;
        List<LyricLine> rlines = parseLrc(romalrc);
        for (LyricLine rl : rlines) {
            int bestIdx = -1;
            double bestDist = 1500;
            for (int i = 0; i < lines.size(); i++) {
                LyricLine l = lines.get(i);
                if (l.isBG) continue;
                double d = Math.abs(l.startTime - rl.startTime);
                if (d < bestDist) { bestDist = d; bestIdx = i; }
            }
            if (bestIdx >= 0) {
                lines.get(bestIdx).romanLyric = joinText(rl);
            }
        }
    }

    private static String joinText(LyricLine l) {
        StringBuilder sb = new StringBuilder();
        for (LyricLine.Word w : l.words) sb.append(w.word);
        return sb.toString();
    }
}
