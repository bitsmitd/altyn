package kg.altyn.camp.seed;

import kg.altyn.camp.engine.Norm;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Чтение CSV кейса: UTF-8 (с BOM или без), разделитель «;» или «,», значения могут быть в кавычках. */
public final class Csv {
    private Csv() {}

    /** Строка файла: значения по нормализованным названиям столбцов. */
    public static final class Rec {
        private final Map<String, String> byKey = new LinkedHashMap<>();
        public final int line;
        Rec(int line) { this.line = line; }

        /** Значение столбца, название которого содержит одно из переданных слов. */
        public String get(String... names) {
            for (String n : names) {
                String k = Norm.key(n);
                String v = byKey.get(k);
                if (v != null) return v;
            }
            for (String n : names) {
                String k = Norm.key(n);
                for (Map.Entry<String, String> e : byKey.entrySet()) if (e.getKey().contains(k)) return e.getValue();
            }
            return null;
        }
    }

    public static List<Rec> read(Path file) throws IOException {
        String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        if (!text.isEmpty() && text.charAt(0) == '﻿') text = text.substring(1);
        List<List<String>> rows = split(text);
        List<Rec> out = new ArrayList<>();
        if (rows.isEmpty()) return out;
        List<String> header = rows.get(0);
        for (int i = 1; i < rows.size(); i++) {
            List<String> r = rows.get(i);
            if (r.stream().allMatch(v -> v == null || v.isBlank())) continue;
            Rec rec = new Rec(i + 1);
            for (int c = 0; c < header.size(); c++) {
                String v = c < r.size() ? Norm.clean(r.get(c)) : null;
                rec.byKey.put(Norm.key(header.get(c)), v);
            }
            out.add(rec);
        }
        return out;
    }

    private static List<List<String>> split(String text) {
        int nl = text.indexOf('\n');
        String first = nl < 0 ? text : text.substring(0, nl);
        char sep = count(first, ';') >= count(first, ',') ? ';' : ',';
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (quoted) {
                if (ch == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') { cur.append('"'); i++; }
                    else quoted = false;
                } else cur.append(ch);
            } else if (ch == '"' && cur.length() == 0) quoted = true;
            else if (ch == sep) { row.add(cur.toString()); cur.setLength(0); }
            else if (ch == '\n') { row.add(cur.toString()); cur.setLength(0); rows.add(row); row = new ArrayList<>(); }
            else if (ch != '\r') cur.append(ch);
        }
        if (cur.length() > 0 || !row.isEmpty()) { row.add(cur.toString()); rows.add(row); }
        return rows;
    }

    private static int count(String s, char c) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) == c) n++;
        return n;
    }

    /** Находит файл в папке по части названия, например «комнаты» или «заселение». */
    public static Path find(Path dir, String part) throws IOException {
        if (!Files.isDirectory(dir)) return null;
        String k = Norm.key(part);
        try (var st = Files.list(dir)) {
            return st.filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".csv"))
                    .filter(p -> Norm.key(java.text.Normalizer.normalize(p.getFileName().toString(), java.text.Normalizer.Form.NFC)).contains(k))
                    .sorted().findFirst().orElse(null);
        }
    }
}
