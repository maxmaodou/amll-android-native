package com.maodou.amll;

import android.graphics.Paint;

import java.util.ArrayList;
import java.util.List;

/**
 * Layout model for one lyric line, mirroring AMLL chunkAndSplitLyricWords + buildWord:
 *  - split every word by whitespace / CJK codepoints into atoms
 *  - consecutive non-space non-CJK atoms form one emphasis chunk (merged timestamps)
 *  - wrap atoms into rows with line-height 1.2em
 *  - emphasized chunks split into per-character elements with global chunk char index
 */
public class LineLayout {
    public static class Atom {
        public String text = "";
        public double startTime, endTime;
        public float x, width;
        public float rowTop;
        public float rowLineHeight;
        public int row;
        public boolean isSpace;
        public boolean emphasized;
        public List<Atom> chars;          // per-char elements when emphasized
        public int chunkId = -1;
        public double chunkStart, chunkEnd;
        public String chunkText = "";
        public boolean chunkIsLast;
        public int chunkCharOffset;       // index of first char of this atom inside chunk
        public int chunkCharCount;        // total characters of chunk (anchorCharCount)
        public int maskIndex = -1;        // index into mask word list (-1 for spaces)
        public float chunkX, chunkWidth;  // horizontal extent of this chunk (for synchronized emphasize sweep)
    }

    public final List<Atom> atoms = new ArrayList<Atom>();
    public float contentWidth, mainHeight, fontSize, lineHeight;
    public int rowCount;
    public boolean isBG, isDuet, nonDynamic, alignRight;

    public static boolean isCJKChar(int cp) {
        Character.UnicodeBlock b = Character.UnicodeBlock.of(cp);
        if (b == null) return false;
        return b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                || b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_B
                || b == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS
                || b == Character.UnicodeBlock.HIRAGANA
                || b == Character.UnicodeBlock.KATAKANA
                || b == Character.UnicodeBlock.HANGUL_SYLLABLES
                || b == Character.UnicodeBlock.HANGUL_JAMO
                || b == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION
                || b == Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS
                || b == Character.UnicodeBlock.CJK_RADICALS_SUPPLEMENT;
    }

    public static boolean isCJK(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (!isCJKChar(cp)) return false;
        }
        return true;
    }

    /** AMLL LyricLineBase.shouldEmphasize */
    public static boolean shouldEmphasize(String word, double duration) {
        if (isCJK(word)) return duration >= 1000;
        String t = word.trim();
        return duration >= 1000 && t.length() <= 7 && t.length() > 1;
    }

    public void build(LyricLine line, Paint paint, float availableWidth, float em, boolean nonDynamic) {
        atoms.clear();
        this.nonDynamic = nonDynamic;
        this.isBG = line.isBG;
        this.isDuet = line.isDuet;
        alignRight = line.isDuet;
        fontSize = em;
        lineHeight = em * 1.2f;

        if (nonDynamic) {
            // Still split into wrap-able atoms (non-dynamic lines only skip word timing/mask).
            List<Atom> raw = new ArrayList<Atom>();
            for (LyricLine.Word w : line.words) {
                if (w.word == null || w.word.length() == 0) continue;
                splitWord(w, raw);
            }
            for (Atom a : raw) {
                if (!a.isSpace) a.text = a.text.trim();
                if (a.text.isEmpty()) { a.isSpace = true; a.width = 0; }
                else a.width = paint.measureText(a.text);
                a.rowLineHeight = lineHeight;
                atoms.add(a);
            }
            layoutRows(availableWidth, paint, em);
            return;
        }

        // 1. split words into raw atoms (whitespace / CJK codepoint / latin token)
        List<Atom> raw = new ArrayList<Atom>();
        for (LyricLine.Word w : line.words) {
            if (w.word == null || w.word.length() == 0) continue;
            splitWord(w, raw);
        }

        // 2. chunk grouping (consecutive non-space non-CJK atoms merge into a chunk)
        String lastWordText = line.words.isEmpty() ? ""
                : line.words.get(line.words.size() - 1).word;
        int i = 0, chunkId = 0;
        while (i < raw.size()) {
            Atom a = raw.get(i);
            boolean mergeable = !a.isSpace && !isCJK(a.text);
            if (!mergeable) {
                a.chunkId = chunkId++;
                a.chunkStart = a.startTime;
                a.chunkEnd = a.endTime;
                a.chunkText = a.text;
                a.chunkIsLast = !a.isSpace && lastWordText.length() > 0
                        && a.text.contains(lastWordText.trim());
                if (!a.isSpace) a.emphasized = shouldEmphasize(a.text, a.endTime - a.startTime);
                atoms.add(a);
                i++;
                continue;
            }
            int j = i;
            StringBuilder sb = new StringBuilder();
            double minStart = Double.MAX_VALUE, maxEnd = -Double.MAX_VALUE;
            while (j < raw.size()) {
                Atom b = raw.get(j);
                if (b.isSpace || isCJK(b.text)) break;
                sb.append(b.text);
                minStart = Math.min(minStart, b.startTime);
                maxEnd = Math.max(maxEnd, b.endTime);
                j++;
            }
            String merged = sb.toString();
            boolean emp = shouldEmphasize(merged, maxEnd - minStart);
            boolean isLast = lastWordText.length() > 0 && merged.contains(lastWordText.trim());
            int cid = chunkId++;
            for (int k = i; k < j; k++) {
                Atom b = raw.get(k);
                b.chunkId = cid;
                b.chunkStart = minStart;
                b.chunkEnd = maxEnd;
                b.chunkText = merged;
                b.chunkIsLast = isLast;
                b.emphasized = emp;
                atoms.add(b);
            }
            i = j;
        }

        // 3. measure widths of non-space atoms on trimmed text
        int maskIdx = 0;
        for (Atom a : atoms) {
            if (!a.isSpace) {
                a.text = a.text.trim();
                if (a.text.isEmpty()) { a.isSpace = true; a.width = 0; continue; }
                a.width = paint.measureText(a.text);
                a.maskIndex = maskIdx++;
            } else {
                a.width = paint.measureText(a.text);
            }
            a.rowLineHeight = lineHeight;
        }
        layoutRows(availableWidth, paint, em);

        // 4. per-character split for emphasized chunks
        for (Atom a : atoms) {
            if (a.emphasized && a.chars == null) splitChars(a, paint);
        }
        // 5. chunk-wide char offsets & totals
        int k = 0;
        while (k < atoms.size()) {
            Atom a = atoms.get(k);
            int cid = a.chunkId;
            int total = 0;
            int j = k;
            while (j < atoms.size() && atoms.get(j).chunkId == cid) {
                Atom b = atoms.get(j);
                b.chunkCharOffset = total;
                total += b.chars != null ? b.chars.size() : 0;
                j++;
            }
            for (int m = k; m < j; m++) atoms.get(m).chunkCharCount = total;
            k = j;
        }
    }

    private static void splitWord(LyricLine.Word w, List<Atom> out) {
        String word = w.word;
        double start = w.startTime, end = w.endTime;
        int n = word.length();
        int totalLen = 0;
        for (int k = 0; k < n; k++) if (!Character.isWhitespace(word.charAt(k))) totalLen++;
        if (totalLen == 0) totalLen = 1;
        double perUnit = (end - start) / totalLen;
        int cursor = 0, i = 0;
        while (i < n) {
            char c = word.charAt(i);
            if (Character.isWhitespace(c)) {
                int j = i;
                while (j < n && Character.isWhitespace(word.charAt(j))) j++;
                Atom a = new Atom();
                a.text = word.substring(i, j);
                a.isSpace = true;
                a.startTime = start + cursor * perUnit;
                a.endTime = a.startTime;
                out.add(a);
                i = j;
                continue;
            }
            int cp = word.codePointAt(i);
            if (isCJKChar(cp)) {
                int cc = Character.charCount(cp);
                Atom a = new Atom();
                a.text = word.substring(i, i + cc);
                a.startTime = start + cursor * perUnit;
                a.endTime = a.startTime + cc * perUnit;
                out.add(a);
                cursor += cc;
                i += cc;
                continue;
            }
            int j = i;
            while (j < n) {
                int p = word.codePointAt(j);
                if (Character.isWhitespace((char) p) || isCJKChar(p)) break;
                j += Character.charCount(p);
            }
            Atom a = new Atom();
            a.text = word.substring(i, j);
            a.startTime = start + cursor * perUnit;
            a.endTime = a.startTime + (j - i) * perUnit;
            out.add(a);
            cursor += (j - i);
            i = j;
        }
    }

    private void layoutRows(float availableWidth, Paint paint, float em) {
        float lineH = em * 1.2f;
        float x = 0;
        int row = 0;
        float maxW = 0;
        for (Atom a : atoms) {
            boolean wrap = !a.isSpace && x > 0 && x + a.width > availableWidth;
            if (wrap) { row++; x = 0; }
            a.row = row;
            a.x = x;
            a.rowLineHeight = lineH;
            x += a.width;
            maxW = Math.max(maxW, x);
        }
        rowCount = atoms.isEmpty() ? 0 : row + 1;
        if (alignRight && rowCount > 0) {
            for (int r = 0; r < rowCount; r++) {
                float rowW = 0;
                for (Atom a : atoms) if (a.row == r) rowW = Math.max(rowW, a.x + a.width);
                float shift = availableWidth - rowW;
                for (Atom a : atoms) if (a.row == r) a.x += shift;
            }
            maxW = availableWidth;
        }
        for (Atom a : atoms) a.rowTop = a.row * lineH;
        contentWidth = maxW;
        mainHeight = rowCount * lineH;
    }

    private static void splitChars(Atom a, Paint paint) {
        String trimmed = a.text.trim();
        List<String> cs = new ArrayList<String>();
        for (int i = 0; i < trimmed.length(); ) {
            int cp = trimmed.codePointAt(i);
            int cc = Character.charCount(cp);
            cs.add(trimmed.substring(i, i + cc));
            i += cc;
        }
        a.chars = new ArrayList<Atom>();
        float cx = 0;
        for (int i = 0; i < cs.size(); i++) {
            Atom c = new Atom();
            c.text = cs.get(i);
            c.width = paint.measureText(c.text);
            c.x = cx;
            c.row = a.row;
            c.rowTop = a.rowTop;
            c.rowLineHeight = a.rowLineHeight;
            c.startTime = a.startTime;
            c.endTime = a.endTime;
            a.chars.add(c);
            cx += c.width;
        }
    }

    /** Plain text layout used for translation / romanization sub lines. */
    public static LineLayout buildText(String text, Paint paint, float availableWidth,
                                       float fontSize, float lineHeight, boolean alignRight) {
        LineLayout ll = new LineLayout();
        ll.fontSize = fontSize;
        ll.lineHeight = lineHeight;
        ll.alignRight = alignRight;
        if (text == null || text.length() == 0) return ll;
        int row = 0;
        float x = 0, maxW = 0;
        int i = 0, n = text.length();
        while (i < n) {
            int cp = text.codePointAt(i);
            int cc = Character.charCount(cp);
            String ch = text.substring(i, i + cc);
            i += cc;
            if (cp == '\n') { row++; x = 0; continue; }
            float w = paint.measureText(ch);
            if (x > 0 && x + w > availableWidth) { row++; x = 0; }
            Atom a = new Atom();
            a.text = ch;
            a.width = w;
            a.x = x;
            a.row = row;
            a.rowLineHeight = lineHeight;
            a.rowTop = row * lineHeight;
            ll.atoms.add(a);
            x += w;
            maxW = Math.max(maxW, x);
        }
        ll.rowCount = row + 1;
        if (alignRight) {
            for (int r = 0; r < ll.rowCount; r++) {
                float rowW = 0;
                for (Atom a : ll.atoms) if (a.row == r) rowW = Math.max(rowW, a.x + a.width);
                float shift = availableWidth - rowW;
                for (Atom a : ll.atoms) if (a.row == r) a.x += shift;
            }
            maxW = availableWidth;
        }
        ll.contentWidth = maxW;
        ll.mainHeight = ll.rowCount * lineHeight;
        return ll;
    }
}
