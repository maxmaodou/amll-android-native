package com.maodou.amll;

import java.util.ArrayList;
import java.util.List;

/** Lyric data model aligned with AMLL LyricLine / LyricWord (interfaces.ts). */
public class LyricLine {
    public static class Word {
        public String word;
        public String romanWord = "";
        public double startTime;
        public double endTime;
        public boolean isBG = false; // only used while parsing

        public Word(String word, double startTime, double endTime) {
            this.word = word;
            this.startTime = startTime;
            this.endTime = endTime;
        }
    }

    public final List<Word> words = new ArrayList<Word>();
    public String translatedLyric = "";
    public String romanLyric = "";
    public double startTime;
    public double endTime;
    public boolean isBG = false;
    public boolean isDuet = false;

    public LyricLine copy() {
        LyricLine l = new LyricLine();
        l.translatedLyric = translatedLyric;
        l.romanLyric = romanLyric;
        l.startTime = startTime;
        l.endTime = endTime;
        l.isBG = isBG;
        l.isDuet = isDuet;
        for (Word w : words) {
            Word nw = new Word(w.word, w.startTime, w.endTime);
            nw.romanWord = w.romanWord;
            l.words.add(nw);
        }
        return l;
    }
}
