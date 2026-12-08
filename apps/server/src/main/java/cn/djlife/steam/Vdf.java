package cn.djlife.steam;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Bounded KeyValues (VDF) reader for Steam's local text metadata. */
final class Vdf {
    private Vdf() {}

    static Map<String, Object> parse(String source) {
        List<String> tokens = tokenize(source);
        Cursor cursor = new Cursor(tokens);
        Map<String, Object> result = object(cursor, false);
        if (cursor.position != tokens.size()) throw new IllegalArgumentException("Trailing VDF content");
        return result;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> child(Map<String, Object> parent, String key) {
        Object value = value(parent, key);
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    static String string(Map<String, Object> parent, String key) {
        Object value = value(parent, key);
        return value instanceof String text ? text : null;
    }

    private static Object value(Map<String, Object> parent, String key) {
        for (var entry : parent.entrySet()) if (entry.getKey().equalsIgnoreCase(key)) return entry.getValue();
        return null;
    }

    private static Map<String, Object> object(Cursor cursor, boolean nested) {
        Map<String, Object> result = new LinkedHashMap<>();
        while (cursor.position < cursor.tokens.size()) {
            String key = cursor.next();
            if ("}".equals(key)) {
                if (!nested) throw new IllegalArgumentException("Unexpected VDF close");
                return result;
            }
            if ("{".equals(key) || cursor.position == cursor.tokens.size()) throw new IllegalArgumentException("Invalid VDF entry");
            String next = cursor.next();
            result.put(key, "{".equals(next) ? object(cursor, true) : next);
        }
        if (nested) throw new IllegalArgumentException("Unclosed VDF object");
        return result;
    }

    private static List<String> tokenize(String source) {
        List<String> result = new ArrayList<>();
        int length = source.length();
        for (int i = 0; i < length;) {
            char c = source.charAt(i);
            if (Character.isWhitespace(c) || c == '\ufeff') { i++; continue; }
            if (c == '/' && i + 1 < length && source.charAt(i + 1) == '/') {
                while (i < length && source.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '{' || c == '}') { result.add(String.valueOf(c)); i++; continue; }
            if (c == '"') {
                i++;
                StringBuilder token = new StringBuilder();
                boolean closed = false;
                while (i < length) {
                    c = source.charAt(i++);
                    if (c == '"') { closed = true; break; }
                    if (c == '\\' && i < length) {
                        char escaped = source.charAt(i++);
                        // Steam paths in quoted strings may contain either escaped or literal backslashes.
                        if (escaped == '\\' || escaped == '"') token.append(escaped);
                        else { token.append('\\'); token.append(escaped); }
                    } else token.append(c);
                }
                if (!closed) throw new IllegalArgumentException("Unclosed VDF quote");
                result.add(token.toString());
                continue;
            }
            int start = i;
            while (i < length && !Character.isWhitespace(source.charAt(i)) && source.charAt(i) != '{' && source.charAt(i) != '}') i++;
            result.add(source.substring(start, i));
            if (result.size() > 200_000) throw new IllegalArgumentException("VDF too large");
        }
        return result;
    }

    private static final class Cursor {
        private final List<String> tokens;
        private int position;
        private Cursor(List<String> tokens) { this.tokens = tokens; }
        private String next() { return tokens.get(position++); }
    }
}
