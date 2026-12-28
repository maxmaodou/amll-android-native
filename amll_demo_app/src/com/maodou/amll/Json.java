package com.maodou.amll;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Tiny dependency-free JSON parser (objects -> LinkedHashMap, arrays -> ArrayList, numbers -> Double). */
public final class Json {
    private final String s;
    private int i;

    private Json(String s) { this.s = s; }

    public static Object parse(String text) {
        if (text == null) return null;
        Json p = new Json(text);
        p.ws();
        Object v = p.value();
        return v;
    }

    private void ws() {
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') i++; else break;
        }
    }

    private Object value() {
        ws();
        if (i >= s.length()) return null;
        char c = s.charAt(i);
        if (c == '{') return obj();
        if (c == '[') return arr();
        if (c == '"') return str();
        if (c == 't' || c == 'f') return bool();
        if (c == 'n') { i += 4; return null; }
        return num();
    }

    private Map<String, Object> obj() {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        i++; // {
        while (true) {
            ws();
            if (i >= s.length()) break;
            if (s.charAt(i) == '}') { i++; break; }
            if (s.charAt(i) == ',') { i++; continue; }
            String k = str();
            ws();
            if (i < s.length() && s.charAt(i) == ':') i++;
            Object v = value();
            m.put(k, v);
        }
        return m;
    }

    private List<Object> arr() {
        List<Object> l = new ArrayList<Object>();
        i++; // [
        while (true) {
            ws();
            if (i >= s.length()) break;
            if (s.charAt(i) == ']') { i++; break; }
            if (s.charAt(i) == ',') { i++; continue; }
            l.add(value());
        }
        return l;
    }

    private String str() {
        ws();
        StringBuilder sb = new StringBuilder();
        if (i >= s.length() || s.charAt(i) != '"') return sb.toString();
        i++;
        while (i < s.length()) {
            char c = s.charAt(i++);
            if (c == '"') break;
            if (c == '\\' && i < s.length()) {
                char e = s.charAt(i++);
                switch (e) {
                    case 'n': sb.append('\n'); break;
                    case 't': sb.append('\t'); break;
                    case 'r': sb.append('\r'); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'u':
                        if (i + 4 <= s.length()) {
                            try {
                                sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            } catch (Exception ex) { }
                            i += 4;
                        }
                        break;
                    default: sb.append(e);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private Boolean bool() {
        if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
        i += 5;
        return Boolean.FALSE;
    }

    private Object num() {
        int start = i;
        while (i < s.length()) {
            char c = s.charAt(i);
            if ((c >= '0' && c <= '9') || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E') i++;
            else break;
        }
        try {
            return Double.valueOf(s.substring(start, i));
        } catch (Exception e) {
            return Double.valueOf(0);
        }
    }

    // ---------- typed access helpers ----------
    public static Map<String, Object> asObj(Object o) {
        if (o instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> m = (Map<String, Object>) o;
            return m;
        }
        return null;
    }

    public static List<Object> asArr(Object o) {
        if (o instanceof List) {
            @SuppressWarnings("unchecked")
            List<Object> l = (List<Object>) o;
            return l;
        }
        return null;
    }

    public static String asStr(Object o) {
        if (o == null) return "";
        if (o instanceof String) return (String) o;
        if (o instanceof Double) {
            double d = (Double) o;
            if (d == Math.rint(d) && !Double.isInfinite(d)) return String.valueOf((long) d);
            return String.valueOf(d);
        }
        return String.valueOf(o);
    }

    public static double asNum(Object o) {
        if (o instanceof Double) return (Double) o;
        if (o instanceof String) {
            try { return Double.parseDouble((String) o); } catch (Exception e) { return 0; }
        }
        return 0;
    }

    public static String getStr(Map<String, Object> m, String key) {
        if (m == null) return "";
        return asStr(m.get(key));
    }

    public static Map<String, Object> getObj(Map<String, Object> m, String key) {
        if (m == null) return null;
        return asObj(m.get(key));
    }

    public static List<Object> getArr(Map<String, Object> m, String key) {
        if (m == null) return null;
        return asArr(m.get(key));
    }
}
