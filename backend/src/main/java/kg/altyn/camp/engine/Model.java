package kg.altyn.camp.engine;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Данные, с которыми работает движок расселения. Движок не знает о базе данных. */
public final class Model {
    private Model() {}

    public static class RoomS {
        public String code, building, camp;
        public int floor, capacity;
        public boolean femaleFloor, repair;
    }

    public static class BedS {
        public String code, room, ownerA, ownerB;
        public boolean owned() { return ownerA != null || ownerB != null; }
        public boolean ownedBy(String tab) { return tab != null && (tab.equals(ownerA) || tab.equals(ownerB)); }
    }

    /** Кто сейчас занимает место. */
    public static class Occ {
        public String bed, personId, fio, kind, sex, shift;
        public LocalDate plannedOut;
    }

    public static class Emp {
        public String tab, fio, sex, department, position, category, camp, shift, partner;
    }

    public static class Booking {
        public String id, fio, sex, org;
        public LocalDate dateIn, dateOut;
    }

    /** Состояние лагерей на момент расчёта. */
    public static class Snapshot {
        public Map<String, RoomS> rooms = new LinkedHashMap<>();
        public List<BedS> beds = new ArrayList<>();
        public List<Occ> occupants = new ArrayList<>();
        public Map<String, Emp> employees = new LinkedHashMap<>();
        public List<Booking> bookings = new ArrayList<>();
        /** Гости, которые уже заселялись: повторно по брони не селим. */
        public List<String> guestsSeen = new ArrayList<>();
        public List<String> guestBuildings = new ArrayList<>();
        public int rotationDays = 15;
        /** Правила, которые комендант отключил для этого расселения: SHIFT, BUILDING, DEPARTMENT. Пусто — все правила действуют. */
        public List<String> relaxed = new ArrayList<>();
    }

    /** Строка списка на вахту после разбора Excel. */
    public static class Row {
        public String sheet;
        public int rowNo;
        public String tab, fio, sex, department, position, shift, camp, note;
        public String sexRaw, shiftRaw, campRaw;
        public LocalDate dateIn, dateOut;
    }

    /** Замечание к файлу или к данным. level: ERROR — строка пропущена, WARN — обработана, но требует внимания. */
    public static class Issue {
        public String level, sheet, text;
        public Integer rowNo;
        public Issue() {}
        public Issue(String level, String sheet, Integer rowNo, String text) {
            this.level = level; this.sheet = sheet; this.rowNo = rowNo; this.text = text;
        }
    }

    public static class ParsedList {
        public String fileName;
        public LocalDate date;
        public String arrivalsSheet, departuresSheet;
        public Integer arrivalsHeaderRow, departuresHeaderRow;
        public List<Row> arrivals = new ArrayList<>();
        public List<Row> departures = new ArrayList<>();
        public List<Issue> issues = new ArrayList<>();
    }

    /** Решение по человеку: выбранное место или отсрочка. source: MANUAL или AI. */
    public static class Override {
        public String bed, source = "MANUAL", comment;
        public Override() {}
        public Override(String bed, String source, String comment) { this.bed = bed; this.source = source; this.comment = comment; }
    }

    /** Вариант места, который система предлагает коменданту. */
    public static class Option {
        public String bed, room, building, camp, note;
        public List<String> violations = new ArrayList<>();
        public boolean recommended;
    }

    /**
     * Результат по одному приезжающему.
     * status: PLACED — место назначено; NEEDS_DECISION — правила не дают однозначного ответа;
     * NO_PLACE — по правилам мест нет; SKIPPED — строка не требует заселения.
     * source: FIXED — закреплённое место, RULES — подобрано по правилам, MANUAL — комендант, AI — модель.
     */
    public static class Item {
        public String key, kind, fio, sex, department, position, category, shift, camp;
        public Integer rowNo;
        public boolean isNew;
        public LocalDate dateIn, dateOut;
        public String status, source, bed, room, building;
        public String reason;
        /** Код причины для интерфейса: REPAIR, OCCUPIED, CAMP_CONFLICT, UNKNOWN_DEPARTMENT, NO_DATA, FULL */
        public String cause;
        public boolean takesOwnership;
        public List<String> warnings = new ArrayList<>();
        public List<String> hints = new ArrayList<>();
        public List<Option> options = new ArrayList<>();
        /** Какие отключённые комендантом правила понадобились, чтобы найти это место. */
        public List<String> relaxed = new ArrayList<>();
    }

    public static class Departure {
        public String key, kind, fio, bed;
        public boolean found;
        public String note;
    }

    public static class BuildingFree {
        public String building, camp;
        public int beds, occupied, free, repair;
    }

    public static class Plan {
        public LocalDate date;
        public List<Issue> issues = new ArrayList<>();
        public List<Departure> departures = new ArrayList<>();
        public List<Item> items = new ArrayList<>();
        public Map<String, Integer> stats = new LinkedHashMap<>();
        public List<BuildingFree> buildings = new ArrayList<>();
    }
}
