package com.maodou.amll;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** NetEase Cloud Music official (public web) lyric/search API client. */
public final class NetEaseApi {
    private static final String UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36";
    private static final String REFERER = "https://music.163.com/";

    public static class Song {
        public long id;
        public String name = "";
        public String artist = "";
        public String album = "";
        public String coverUrl = "";
        public long durationMs = 0;
    }

    public static class LyricResult {
        public String yrc = "";
        public String lrc = "";
        public String tlyric = "";
        public String ytlrc = "";
        public String romalrc = "";
    }

    private static String encode(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; }
    }

    private static HttpURLConnection open(String url, String method) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(12000);
        c.setReadTimeout(12000);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Referer", REFERER);
        c.setRequestProperty("Accept", "*/*");
        c.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
        return c;
    }

    private static String readStream(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return new String(bos.toByteArray(), "UTF-8");
    }

    private static String get(String url) throws Exception {
        HttpURLConnection c = open(url, "GET");
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        String body = in == null ? "" : readStream(in);
        c.disconnect();
        if (code >= 400) throw new RuntimeException("HTTP " + code + " " + body);
        return body;
    }

    private static String post(String url, String body) throws Exception {
        HttpURLConnection c = open(url, "POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        byte[] data = body.getBytes("UTF-8");
        c.setFixedLengthStreamingMode(data.length);
        OutputStream os = c.getOutputStream();
        os.write(data);
        os.close();
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        String resp = in == null ? "" : readStream(in);
        c.disconnect();
        if (code >= 400) throw new RuntimeException("HTTP " + code + " " + resp);
        return resp;
    }

    /** POST https://music.163.com/api/cloudsearch/pc */
    public static List<Song> search(String keyword, int limit) throws Exception {
        String body = "s=" + encode(keyword) + "&type=1&limit=" + limit + "&offset=0&total=true";
        String resp = post("https://music.163.com/api/cloudsearch/pc", body);
        Map<String, Object> root = Json.asObj(Json.parse(resp));
        Map<String, Object> result = Json.getObj(root, "result");
        List<Object> songs = Json.getArr(result, "songs");
        List<Song> out = new ArrayList<Song>();
        if (songs == null) return out;
        for (Object so : songs) {
            Map<String, Object> sm = Json.asObj(so);
            if (sm == null) continue;
            Song song = new Song();
            song.id = (long) Json.asNum(sm.get("id"));
            song.name = Json.getStr(sm, "name");
            // modern cloudsearch returns ar/al/dt, older returns artists/album/duration
            List<Object> ar = Json.getArr(sm, "ar");
            if (ar == null) ar = Json.getArr(sm, "artists");
            if (ar != null) {
                StringBuilder sb = new StringBuilder();
                for (Object ao : ar) {
                    Map<String, Object> am = Json.asObj(ao);
                    if (am == null) continue;
                    if (sb.length() > 0) sb.append(" / ");
                    sb.append(Json.getStr(am, "name"));
                }
                song.artist = sb.toString();
            }
            Map<String, Object> al = Json.getObj(sm, "al");
            if (al == null) al = Json.getObj(sm, "album");
            if (al != null) {
                song.album = Json.getStr(al, "name");
                song.coverUrl = Json.getStr(al, "picUrl");
            }
            if (sm.containsKey("dt")) song.durationMs = (long) Json.asNum(sm.get("dt"));
            else if (sm.containsKey("duration")) song.durationMs = (long) Json.asNum(sm.get("duration"));
            out.add(song);
        }
        return out;
    }

    /** GET https://music.163.com/api/song/lyric?id=<id>&lv=-1&kv=-1&tv=-1&rv=-1&yv=-1&ytv=-1&yrv=-1 */
    public static LyricResult lyric(long id) throws Exception {
        String url = "https://music.163.com/api/song/lyric?id=" + id
                + "&lv=-1&kv=-1&tv=-1&rv=-1&yv=-1&ytv=-1&yrv=-1";
        String resp = get(url);
        Map<String, Object> root = Json.asObj(Json.parse(resp));
        LyricResult r = new LyricResult();
        Map<String, Object> lrc = Json.getObj(root, "lrc");
        if (lrc != null) r.lrc = Json.getStr(lrc, "lyric");
        Map<String, Object> yrc = Json.getObj(root, "yrc");
        if (yrc != null) r.yrc = Json.getStr(yrc, "lyric");
        Map<String, Object> tlyric = Json.getObj(root, "tlyric");
        if (tlyric != null) r.tlyric = Json.getStr(tlyric, "lyric");
        Map<String, Object> ytlrc = Json.getObj(root, "ytlrc");
        if (ytlrc != null) r.ytlrc = Json.getStr(ytlrc, "lyric");
        Map<String, Object> romalrc = Json.getObj(root, "romalrc");
        if (romalrc != null) r.romalrc = Json.getStr(romalrc, "lyric");
        return r;
    }

    /** GET https://music.163.com/api/song/enhance/player/url?id=<id>&ids=[<id>]&br=320000 */
    public static String songUrl(long id) {
        try {
            String url = "https://music.163.com/api/song/enhance/player/url?id=" + id
                    + "&ids=%5B" + id + "%5D&br=320000";
            String resp = get(url);
            Map<String, Object> root = Json.asObj(Json.parse(resp));
            List<Object> data = Json.getArr(root, "data");
            if (data != null && !data.isEmpty()) {
                Map<String, Object> d = Json.asObj(data.get(0));
                String u = Json.getStr(d, "url");
                if (u != null && u.length() > 0) return u;
            }
        } catch (Throwable ignored) { }
        return null;
    }
}
