package kg.altyn.camp.excel;

import kg.altyn.camp.engine.Model.Issue;
import kg.altyn.camp.engine.Model.ParsedList;
import kg.altyn.camp.engine.Model.Row;
import kg.altyn.camp.engine.Norm;
import org.apache.poi.ss.usermodel.*;

import java.io.InputStream;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Разбор списка на вахту от отдела кадров.
 * Файл может быть неаккуратным: шапка не в четвёртой строке, пустые строки, дубли,
 * даты текстом или в формате Excel, листы названы иначе. Парсер не падает:
 * всё, что не смог прочитать, он возвращает списком замечаний.
 */
public final class ShiftListParser {
    private ShiftListParser() {}

    private static final Pattern DATE_RU = Pattern.compile("(\\d{1,2}\\.\\d{1,2}\\.\\d{4})");
    private static final Pattern DATE_ISO = Pattern.compile("(\\d{4}-\\d{2}-\\d{2})");

    /** Какие слова в шапке какому полю соответствуют. Порядок важен: первое совпадение побеждает. */
    private static final LinkedHashMap<String, List<String>> COLUMNS = new LinkedHashMap<>();
    static {
        COLUMNS.put("tab", List.of("таб", "tab", "персональный номер", "личный номер"));
        COLUMNS.put("fio", List.of("фио", "ф и о", "фамилия", "сотрудник", "работник"));
        COLUMNS.put("sex", List.of("пол"));
        COLUMNS.put("department", List.of("подразделение", "отдел", "служба", "цех", "участок"));
        COLUMNS.put("position", List.of("должность", "профессия"));
        COLUMNS.put("shift", List.of("смена"));
        COLUMNS.put("camp", List.of("лагерь", "поселок", "место проживания"));
        COLUMNS.put("dateIn", List.of("дата заезда", "заезд", "дата прибытия", "прибытие"));
        COLUMNS.put("dateOut", List.of("дата выезда", "выезд", "дата убытия", "убытие"));
        COLUMNS.put("note", List.of("примечание", "комментарий", "заметка"));
        // ФИО бывает разнесено по трём столбцам: «Фамилия | Имя | Отчество».
        COLUMNS.put("name1", List.of("имя"));
        COLUMNS.put("name2", List.of("отчество"));
    }

    public static ParsedList parse(InputStream in, String fileName) {
        ParsedList out = new ParsedList();
        out.fileName = fileName;
        try (Workbook wb = WorkbookFactory.create(in)) {
            DataFormatter fmt = new DataFormatter(new Locale("ru"));
            FormulaEvaluator ev = wb.getCreationHelper().createFormulaEvaluator();

            Sheet arrivals = null, departures = null;
            // Второй лист заезда или выезда (например, по лагерям) тоже читается, а не пропадает молча.
            List<Sheet> moreIn = new ArrayList<>(), moreOut = new ArrayList<>();
            for (Sheet s : wb) {
                String n = Norm.key(s.getSheetName());
                if (n.contains("заезд") || n.contains("заезж") || n.contains("прибы") || n.contains("arriv")) { if (arrivals == null) arrivals = s; else moreIn.add(s); }
                else if (n.contains("выезд") || n.contains("выезж") || n.contains("убы") || n.contains("depart")) { if (departures == null) departures = s; else moreOut.add(s); }
            }
            // Листы названы иначе: пробуем понять по заголовку документа, затем по порядку.
            if (arrivals == null || departures == null) {
                for (Sheet s : wb) {
                    if (s == arrivals || s == departures) continue;
                    String title = Norm.key(titleText(s, fmt, ev));
                    if (departures == null && (title.contains("убы") || title.contains("выезд") || title.contains("выезж"))) departures = s;
                    else if (arrivals == null && (title.contains("заезд") || title.contains("заезж") || title.contains("прибы"))) arrivals = s;
                }
            }
            if (arrivals == null) {
                for (Sheet s : wb) if (s != departures) { arrivals = s; break; }
                if (arrivals != null) out.issues.add(new Issue("WARN", arrivals.getSheetName(), null,
                        "Лист «Заезд» не найден по названию, вместо него взят лист «" + arrivals.getSheetName() + "»"));
            }
            if (departures == null && wb.getNumberOfSheets() > 1) {
                for (Sheet s : wb) if (s != arrivals) { departures = s; break; }
                if (departures != null) out.issues.add(new Issue("WARN", departures.getSheetName(), null,
                        "Лист «Выезд» не найден по названию, вместо него взят лист «" + departures.getSheetName() + "»"));
            }
            if (arrivals == null) {
                out.issues.add(new Issue("ERROR", null, null, "В файле нет ни одного листа"));
                return out;
            }
            if (departures == null) out.issues.add(new Issue("WARN", null, null, "В файле нет листа «Выезд»: никто не выселяется"));

            out.arrivalsSheet = arrivals.getSheetName();
            out.arrivalsHeaderRow = readSheet(arrivals, fmt, ev, out.arrivals, out.issues);
            if (departures != null) {
                out.departuresSheet = departures.getSheetName();
                out.departuresHeaderRow = readSheet(departures, fmt, ev, out.departures, out.issues);
            }
            for (Sheet s : moreIn) readMore(s, fmt, ev, out.arrivals, out.issues, "заезд");
            for (Sheet s : moreOut) readMore(s, fmt, ev, out.departures, out.issues, "выезд");

            Set<String> leaving = new HashSet<>();
            for (Row r : out.departures) leaving.add(r.tab);
            for (Row r : out.arrivals) {
                if (leaving.contains(r.tab)) out.issues.add(new Issue("WARN", r.sheet, r.rowNo,
                        "Таб. № " + r.tab + " есть и в листе «Заезд», и в листе «Выезд»"));
            }

            out.date = detectDate(out, arrivals, departures, fmt, ev, fileName);
            if (out.date == null) out.issues.add(new Issue("WARN", null, null,
                    "Не удалось определить дату списка: её нет ни в строках, ни в заголовке, ни в имени файла"));
        } catch (Exception e) {
            out.issues.add(new Issue("ERROR", null, null, "Файл не удалось прочитать как Excel: " + e.getMessage()));
        }
        return out;
    }

    /** Ещё один лист того же вида: его строки добавляются к уже прочитанным, повтор табельного номера пропускается. */
    private static void readMore(Sheet s, DataFormatter fmt, FormulaEvaluator ev, List<Row> target, List<Issue> issues, String what) {
        List<Row> rows = new ArrayList<>();
        readSheet(s, fmt, ev, rows, issues);
        Set<String> have = new HashSet<>();
        for (Row r : target) have.add(r.tab);
        int added = 0;
        for (Row r : rows) {
            if (have.add(r.tab)) { target.add(r); added++; }
            else issues.add(new Issue("WARN", r.sheet, r.rowNo, "Таб. № " + r.tab + " уже есть на другом листе, повтор пропущен"));
        }
        issues.add(new Issue("WARN", s.getSheetName(), null, "Лист «" + s.getSheetName() + "» тоже прочитан как " + what + ": строк " + added));
    }

    /** Заголовок документа над таблицей. Шапка таблицы сюда не входит: в ней на обоих листах есть «Дата выезда». */
    private static String titleText(Sheet s, DataFormatter fmt, FormulaEvaluator ev) {
        StringBuilder sb = new StringBuilder();
        for (int i = s.getFirstRowNum(); i <= Math.min(s.getLastRowNum(), s.getFirstRowNum() + 5); i++) {
            org.apache.poi.ss.usermodel.Row r = s.getRow(i);
            if (r == null) continue;
            if (matchHeader(r, fmt, ev).containsKey("tab")) break;
            for (Cell c : r) sb.append(text(c, fmt, ev)).append(' ');
        }
        return sb.toString();
    }

    /** Читает лист: ищет шапку, затем строки. Возвращает номер строки шапки (с единицы) или null. */
    private static Integer readSheet(Sheet s, DataFormatter fmt, FormulaEvaluator ev, List<Row> rows, List<Issue> issues) {
        String sheet = s.getSheetName();
        Map<String, Integer> cols = null;
        int headerIdx = -1;
        for (int i = s.getFirstRowNum(); i <= Math.min(s.getLastRowNum(), s.getFirstRowNum() + 40); i++) {
            Map<String, Integer> m = matchHeader(s.getRow(i), fmt, ev);
            if (m.containsKey("tab") && m.size() >= 2) { cols = m; headerIdx = i; break; }
        }
        if (cols == null) {
            issues.add(new Issue("ERROR", sheet, null, "На листе «" + sheet + "» не найдена шапка таблицы (нужен столбец «Таб. №»)"));
            return null;
        }
        if (headerIdx != 3) issues.add(new Issue("WARN", sheet, headerIdx + 1,
                "Шапка таблицы найдена в строке " + (headerIdx + 1) + ", а не в строке 4"));
        for (String need : List.of("fio", "sex", "shift", "camp")) {
            if (!cols.containsKey(need)) issues.add(new Issue("WARN", sheet, headerIdx + 1,
                    "В шапке нет столбца «" + ruColumn(need) + "»"));
        }

        Map<String, Integer> seen = new HashMap<>();
        for (int i = headerIdx + 1; i <= s.getLastRowNum(); i++) {
            org.apache.poi.ss.usermodel.Row xr = s.getRow(i);
            if (xr == null) continue;
            Row r = new Row();
            r.sheet = sheet;
            r.rowNo = i + 1;
            r.tab = tab(cell(xr, cols, "tab", fmt, ev));
            r.fio = cell(xr, cols, "fio", fmt, ev);
            if (cols.containsKey("name1") || cols.containsKey("name2")) {
                StringBuilder full = new StringBuilder(r.fio == null ? "" : r.fio);
                for (String part : new String[]{cell(xr, cols, "name1", fmt, ev), cell(xr, cols, "name2", fmt, ev)}) if (part != null) full.append(full.length() > 0 ? " " : "").append(part);
                r.fio = full.length() == 0 ? null : full.toString();
            }
            r.sexRaw = cell(xr, cols, "sex", fmt, ev);
            r.department = cell(xr, cols, "department", fmt, ev);
            r.position = cell(xr, cols, "position", fmt, ev);
            r.shiftRaw = cell(xr, cols, "shift", fmt, ev);
            r.campRaw = cell(xr, cols, "camp", fmt, ev);
            r.note = cell(xr, cols, "note", fmt, ev);
            r.dateIn = dateCell(xr, cols.get("dateIn"), fmt, ev);
            r.dateOut = dateCell(xr, cols.get("dateOut"), fmt, ev);
            r.sex = Norm.sex(r.sexRaw);
            r.shift = Norm.shift(r.shiftRaw);
            r.camp = r.campRaw;

            boolean empty = r.tab == null && r.fio == null && r.department == null && r.position == null
                    && r.shiftRaw == null && r.campRaw == null && r.sexRaw == null;
            if (empty) continue;
            if (r.tab == null) {
                issues.add(new Issue("ERROR", sheet, r.rowNo, "Строка без табельного номера" + (r.fio != null ? " (" + r.fio + ")" : "") + ", пропущена"));
                continue;
            }
            Integer first = seen.putIfAbsent(r.tab, r.rowNo);
            if (first != null) {
                issues.add(new Issue("ERROR", sheet, r.rowNo, "Дубль: таб. № " + r.tab + " уже есть в строке " + first + ", повтор пропущен"));
                continue;
            }
            if (r.sexRaw != null && r.sex == null) issues.add(new Issue("WARN", sheet, r.rowNo, "Не удалось понять пол: «" + r.sexRaw + "»"));
            if (r.shiftRaw != null && r.shift == null) issues.add(new Issue("WARN", sheet, r.rowNo, "Не удалось понять смену: «" + r.shiftRaw + "»"));
            // Дата записана так, что её не прочитать: об этом надо сказать, а не молча подставить срок вахты.
            String rawIn = cell(xr, cols, "dateIn", fmt, ev), rawOut = cell(xr, cols, "dateOut", fmt, ev);
            if (rawIn != null && r.dateIn == null) issues.add(new Issue("WARN", sheet, r.rowNo, "Не удалось прочитать дату заезда: «" + rawIn + "»"));
            if (rawOut != null && r.dateOut == null) issues.add(new Issue("WARN", sheet, r.rowNo, "Не удалось прочитать дату выезда: «" + rawOut + "»"));
            if (r.dateIn != null && r.dateOut != null && r.dateOut.isBefore(r.dateIn))
                issues.add(new Issue("WARN", sheet, r.rowNo, "Дата выезда раньше даты заезда"));
            rows.add(r);
        }
        return headerIdx + 1;
    }

    private static Map<String, Integer> matchHeader(org.apache.poi.ss.usermodel.Row row, DataFormatter fmt, FormulaEvaluator ev) {
        Map<String, Integer> m = new HashMap<>();
        if (row == null) return m;
        for (Cell c : row) {
            String k = Norm.key(text(c, fmt, ev));
            if (k.isEmpty() || k.length() > 40) continue;
            for (Map.Entry<String, List<String>> e : COLUMNS.entrySet()) {
                if (m.containsKey(e.getKey())) continue;
                boolean hit = false;
                for (String w : e.getValue()) {
                    if (e.getKey().equals("sex") ? (k.equals(w) || k.startsWith(w + " ")) : (k.equals(w) || k.startsWith(w) || k.contains(" " + w) || (w.contains(" ") && k.contains(w)))) { hit = true; break; }
                }
                if (hit) { m.put(e.getKey(), c.getColumnIndex()); break; }
            }
        }
        return m;
    }

    private static String ruColumn(String f) {
        return switch (f) { case "fio" -> "ФИО"; case "sex" -> "Пол"; case "shift" -> "Смена"; case "camp" -> "Лагерь"; default -> f; };
    }

    private static String cell(org.apache.poi.ss.usermodel.Row r, Map<String, Integer> cols, String name, DataFormatter fmt, FormulaEvaluator ev) {
        Integer i = cols.get(name);
        return i == null ? null : Norm.clean(text(r.getCell(i), fmt, ev));
    }

    private static String text(Cell c, DataFormatter fmt, FormulaEvaluator ev) {
        if (c == null) return "";
        try { return fmt.formatCellValue(c, ev); } catch (Exception e) { return fmt.formatCellValue(c); }
    }

    /** Табельный номер: число из Excel приходит как «1003» или «1003.0», оставляем только цифры номера. */
    private static String tab(String s) {
        if (s == null) return null;
        String t = s.replaceAll("\\s+", "");
        if (t.matches("\\d+[.,]0+")) t = t.substring(0, t.indexOf(t.contains(".") ? '.' : ','));
        return t.isEmpty() ? null : t;
    }

    private static LocalDate dateCell(org.apache.poi.ss.usermodel.Row r, Integer idx, DataFormatter fmt, FormulaEvaluator ev) {
        if (idx == null) return null;
        Cell c = r.getCell(idx);
        if (c == null) return null;
        try {
            CellType t = c.getCellType() == CellType.FORMULA ? c.getCachedFormulaResultType() : c.getCellType();
            if (t == CellType.NUMERIC) {
                if (DateUtil.isCellDateFormatted(c) || c.getNumericCellValue() > 20000) return c.getLocalDateTimeCellValue().toLocalDate();
            }
        } catch (Exception ignored) { }
        return Norm.date(text(c, fmt, ev));
    }

    /** Дата списка: чаще всего встречающаяся дата заезда, затем дата выезда уезжающих, заголовок, имя файла. */
    private static LocalDate detectDate(ParsedList out, Sheet arrivals, Sheet departures, DataFormatter fmt, FormulaEvaluator ev, String fileName) {
        LocalDate d = mostCommon(out.arrivals.stream().map(r -> r.dateIn).toList());
        if (d == null) d = mostCommon(out.departures.stream().map(r -> r.dateOut).toList());
        if (d == null) {
            for (Sheet s : new Sheet[]{arrivals, departures}) {
                if (s == null) continue;
                Matcher m = DATE_RU.matcher(titleText(s, fmt, ev));
                if (m.find()) { d = Norm.date(m.group(1)); if (d != null) break; }
            }
        }
        if (d == null && fileName != null) {
            Matcher m = DATE_ISO.matcher(fileName);
            if (m.find()) d = Norm.date(m.group(1));
            if (d == null) { m = DATE_RU.matcher(fileName); if (m.find()) d = Norm.date(m.group(1)); }
        }
        return d;
    }

    private static LocalDate mostCommon(List<LocalDate> dates) {
        Map<LocalDate, Integer> cnt = new HashMap<>();
        for (LocalDate d : dates) if (d != null) cnt.merge(d, 1, Integer::sum);
        return cnt.entrySet().stream().max(Map.Entry.<LocalDate, Integer>comparingByValue().thenComparing(Map.Entry.comparingByKey()))
                .map(Map.Entry::getKey).orElse(null);
    }
}
