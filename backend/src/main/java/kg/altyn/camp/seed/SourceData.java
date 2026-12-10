package kg.altyn.camp.seed;

import kg.altyn.camp.domain.Entities.*;
import kg.altyn.camp.engine.Norm;

import java.io.IOException;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.*;

/**
 * Исходные данные кейса, прочитанные из CSV в записи системы.
 * Используется и при первом запуске (загрузка в базу), и в тестах движка.
 */
public final class SourceData {
    public final List<Room> rooms = new ArrayList<>();
    public final List<Bed> beds = new ArrayList<>();
    public final List<Employee> employees = new ArrayList<>();
    public final List<GuestBooking> bookings = new ArrayList<>();
    public final List<Stay> stays = new ArrayList<>();
    public final List<SportObject> sportObjects = new ArrayList<>();
    /** Расписание: строки с названием объекта и лагерем (id объекта появится после сохранения). */
    public final List<Object[]> sportSlots = new ArrayList<>();
    public final List<String> warnings = new ArrayList<>();

    public static SourceData load(Path dir) throws IOException {
        SourceData d = new SourceData();

        Path f = Csv.find(dir, "комнаты");
        if (f != null) for (Csv.Rec r : Csv.read(f)) {
            Room x = new Room();
            x.code = r.get("Комната");
            if (x.code == null) continue;
            x.building = r.get("Корпус");
            x.camp = r.get("Лагерь");
            if (x.building == null || x.building.isBlank() || x.camp == null || x.camp.isBlank()) {
                d.warnings.add("Комната " + x.code + ": не указан " + (x.camp == null || x.camp.isBlank() ? "лагерь" : "корпус") + ", строка пропущена");
                continue;
            }
            x.floor = num(r.get("Этаж"), 1);
            x.capacity = num(r.get("Мест"), 1);
            x.femaleFloor = yes(r.get("Женский этаж", "Женский"));
            String st = Norm.key(r.get("Статус"));
            x.status = st.contains("ремонт") || st.contains("закрыт") ? "REPAIR" : "WORKING";
            d.rooms.add(x);
        } else d.warnings.add("Не найден файл комнат (комнаты.csv)");

        Map<String, Room> roomByCode = new HashMap<>();
        for (Room r : d.rooms) roomByCode.put(r.code, r);

        f = Csv.find(dir, "койко");
        if (f != null) for (Csv.Rec r : Csv.read(f)) {
            Bed x = new Bed();
            x.code = r.get("Койко-место", "Место");
            if (x.code == null) continue;
            x.roomCode = r.get("Комната");
            Room room = roomByCode.get(x.roomCode);
            x.building = room != null ? room.building : r.get("Корпус");
            x.camp = room != null ? room.camp : r.get("Лагерь");
            x.ownerA = r.get("Закреплено за");
            x.ownerB = r.get("Сменщик");
            if (room == null) d.warnings.add("Койко-место " + x.code + ": комната " + x.roomCode + " не найдена в списке комнат");
            d.beds.add(x);
        } else d.warnings.add("Не найден файл койко-мест (койко_места.csv)");

        f = Csv.find(dir, "сотрудники");
        if (f != null) for (Csv.Rec r : Csv.read(f)) {
            Employee x = new Employee();
            x.tab = r.get("Таб");
            if (x.tab == null) continue;
            x.fio = r.get("ФИО");
            x.sex = Norm.sex(r.get("Пол"));
            x.department = r.get("Подразделение");
            x.position = r.get("Должность");
            x.category = r.get("Категория");
            x.camp = r.get("Лагерь");
            x.shift = Norm.shift(r.get("Смена"));
            x.crew = r.get("Вахтовая группа", "Группа");
            x.partnerTab = r.get("Сменщик");
            d.employees.add(x);
        } else d.warnings.add("Не найден файл сотрудников (сотрудники.csv)");

        f = Csv.find(dir, "гости");
        if (f != null) for (Csv.Rec r : Csv.read(f)) {
            GuestBooking x = new GuestBooking();
            x.id = r.get("ID");
            if (x.id == null) continue;
            x.fio = r.get("ФИО");
            x.sex = Norm.sex(r.get("Пол"));
            x.org = r.get("Организация");
            x.purpose = r.get("Цель");
            x.dateIn = Norm.date(r.get("Дата заезда", "Заезд"));
            x.dateOut = Norm.date(r.get("Дата выезда", "Выезд"));
            d.bookings.add(x);
        }

        Map<String, Bed> bedByCode = new HashMap<>();
        for (Bed b : d.beds) bedByCode.put(b.code, b);

        f = Csv.find(dir, "заселение");
        if (f != null) for (Csv.Rec r : Csv.read(f)) {
            Stay x = new Stay();
            x.bedCode = r.get("Койко-место", "Место");
            x.personId = r.get("Таб. № / ID", "Таб", "ID");
            if (x.bedCode == null || x.personId == null) continue;
            Bed bed = bedByCode.get(x.bedCode);
            x.roomCode = bed != null ? bed.roomCode : r.get("Комната");
            x.building = bed != null ? bed.building : r.get("Корпус");
            x.camp = bed != null ? bed.camp : r.get("Лагерь");
            x.kind = Norm.key(r.get("Кто")).startsWith("гост") ? "GUEST" : "EMPLOYEE";
            x.fio = r.get("ФИО");
            x.dateIn = Norm.date(r.get("Заехал", "Дата заезда"));
            x.plannedOut = Norm.date(r.get("Плановый выезд", "Выезд"));
            x.note = "Исходные данные";
            if (bed == null) d.warnings.add("Заселение: место " + x.bedCode + " не найдено в списке койко-мест");
            d.stays.add(x);
        }

        f = Csv.find(dir, "спорт объекты");
        if (f != null) for (Csv.Rec r : Csv.read(f)) {
            SportObject x = new SportObject();
            x.name = r.get("Объект");
            if (x.name == null) continue;
            x.camp = r.get("Лагерь");
            x.capacity = num(r.get("Мест на одно занятие", "Мест"), 0);
            x.instructor = r.get("Инструктор");
            d.sportObjects.add(x);
        }

        f = Csv.find(dir, "спорт расписание");
        if (f != null) for (Csv.Rec r : Csv.read(f)) {
            Integer dow = dayOfWeek(r.get("День"));
            LocalTime from = time(r.get("Начало")), to = time(r.get("Конец"));
            if (dow == null || from == null || to == null || r.get("Объект") == null) {
                d.warnings.add("Расписание спорта, строка " + r.line + ": не удалось прочитать день или время");
                continue;
            }
            d.sportSlots.add(new Object[]{r.get("Объект"), r.get("Лагерь"), dow, from, to, r.get("Тип")});
        }
        return d;
    }

    private static int num(String s, int def) {
        if (s == null) return def;
        try { return (int) Double.parseDouble(s.replace(',', '.')); } catch (Exception e) { return def; }
    }

    private static boolean yes(String s) {
        String k = Norm.key(s);
        return k.equals("да") || k.equals("yes") || k.equals("true") || k.equals("1") || k.equals("женский");
    }

    private static LocalTime time(String s) {
        if (s == null) return null;
        try {
            String[] p = s.trim().split("[:.]");
            return LocalTime.of(Integer.parseInt(p[0]), p.length > 1 ? Integer.parseInt(p[1]) : 0);
        } catch (Exception e) { return null; }
    }

    private static Integer dayOfWeek(String s) {
        String k = Norm.key(s);
        if (k.isEmpty()) return null;
        String[] names = {"пн", "вт", "ср", "чт", "пт", "сб", "вс"};
        String[] full = {"понедельник", "вторник", "среда", "четверг", "пятница", "суббота", "воскресенье"};
        for (int i = 0; i < 7; i++) if (k.equals(names[i]) || k.startsWith(full[i].substring(0, 3))) return i + 1;
        try { int n = Integer.parseInt(k); if (n >= 1 && n <= 7) return n; } catch (Exception ignored) { }
        try { return DayOfWeek.valueOf(k.toUpperCase(Locale.ROOT)).getValue(); } catch (Exception ignored) { }
        return null;
    }

    public static LocalDate maxStayIn(List<Stay> stays) {
        return stays.stream().map(s -> s.dateIn).filter(Objects::nonNull).max(Comparator.naturalOrder()).orElse(null);
    }
}
