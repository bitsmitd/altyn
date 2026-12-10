package kg.altyn.camp.engine;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/** Приведение значений из файлов к единому виду: смена, пол, даты, названия. */
public final class Norm {
    private Norm() {}

    public static final String DAY = "DAY", NIGHT = "NIGHT", M = "M", F = "F";

    private static final List<DateTimeFormatter> DATE_FORMATS = List.of(
            DateTimeFormatter.ofPattern("d.M.uuuu"), DateTimeFormatter.ofPattern("uuuu-M-d"),
            DateTimeFormatter.ofPattern("d/M/uuuu"), DateTimeFormatter.ofPattern("d.M.uu"),
            DateTimeFormatter.ofPattern("d-M-uuuu"), DateTimeFormatter.ofPattern("d/M/uu"), DateTimeFormatter.ofPattern("d-M-uu"),
            new java.time.format.DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("d MMMM uuuu").toFormatter(new Locale("ru")),
            // Американская запись «месяц/день» — только когда как «день/месяц» дата не читается.
            DateTimeFormatter.ofPattern("M/d/uuuu"));

    public static String clean(String s) {
        if (s == null) return null;
        String t = s.replace(' ', ' ').trim().replaceAll("\\s+", " ");
        return t.isEmpty() ? null : t;
    }

    /** Ключ для сравнения названий: без регистра, «ё» как «е», без лишних знаков. */
    public static String key(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.ROOT).replace('ё', 'е').replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    public static String shift(String s) {
        String k = key(s);
        if (k.isEmpty()) return null;
        // Только явные обозначения: «не указана» или «дежурная» сменой не считаются, о них будет замечание.
        if (k.equals("д") || k.startsWith("дн") || k.startsWith("ден") || k.startsWith("day") || k.equals("d") || k.contains("утр")
                || k.startsWith("күнд") || k.startsWith("кунд") || k.equals("1") || k.startsWith("1 ") || k.startsWith("перв")) return DAY;
        if (k.equals("н") || k.startsWith("ноч") || k.startsWith("night") || k.equals("n")
                || k.startsWith("түн") || k.startsWith("тун") || k.equals("2") || k.startsWith("2 ") || k.startsWith("втор")) return NIGHT;
        return null;
    }

    public static String sex(String s) {
        String k = key(s);
        if (k.isEmpty()) return null;
        if (k.startsWith("м") || k.equals("m") || k.startsWith("male")) return M;
        if (k.startsWith("ж") || k.equals("f") || k.startsWith("female") || k.equals("w")) return F;
        return null;
    }

    public static LocalDate date(String s) {
        String t = clean(s);
        if (t == null) return null;
        if (t.length() > 10 && Character.isDigit(t.charAt(0)) && (t.charAt(10) == ' ' || t.charAt(10) == 'T') && t.substring(0, 10).matches("[\\d.\\-/]{10}")) t = t.substring(0, 10);
        t = t.replaceAll("\\s*(года|г\\.?)$", "").trim();
        for (DateTimeFormatter f : DATE_FORMATS) {
            try { return LocalDate.parse(t, f); } catch (Exception ignored) { }
        }
        return null;
    }

    /** Находит лагерь из справочника по тому, что написано в списке («Пионерский», «2700», «лагерь 2700»). */
    public static String camp(String raw, Collection<String> known) {
        String k = key(raw);
        if (k.isEmpty()) return null;
        for (String c : known) if (key(c).equals(k)) return c;
        String digits = k.replaceAll("\\D+", "");
        if (!digits.isEmpty()) for (String c : known) if (key(c).replaceAll("\\D+", "").equals(digits)) return c;
        String found = null;
        for (String c : known) {
            String ck = key(c);
            if (ck.contains(k) || k.contains(ck) || firstWord(ck).equals(firstWord(k))) {
                if (found != null) return null;
                found = c;
            }
        }
        return found;
    }

    private static String firstWord(String s) {
        for (String w : s.split(" ")) if (!w.equals("лагерь") && !w.isEmpty()) return w;
        return s;
    }

    public static String ruShift(String shift) { return DAY.equals(shift) ? "Дневная" : NIGHT.equals(shift) ? "Ночная" : "не указана"; }

    /** Родительный падеж: «мест дневной смены». */
    public static String ruShiftGen(String shift) { return DAY.equals(shift) ? "дневной" : NIGHT.equals(shift) ? "ночной" : "неизвестной"; }

    /** Винительный падеж: «назначена дневная смена». */
    public static String ruShiftNom(String shift) { return DAY.equals(shift) ? "дневная" : NIGHT.equals(shift) ? "ночная" : "неизвестная"; }

    public static String ruDate(LocalDate d) { return d == null ? "" : d.format(DateTimeFormatter.ofPattern("dd.MM.uuuu")); }

    public static String ruDateShort(LocalDate d) { return d == null ? "" : d.format(DateTimeFormatter.ofPattern("dd.MM")); }
}
