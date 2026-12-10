package kg.altyn.camp;

import kg.altyn.camp.engine.Engine;
import kg.altyn.camp.engine.Model.*;
import kg.altyn.camp.excel.ShiftListParser;
import kg.altyn.camp.seed.SourceData;
import kg.altyn.camp.service.SnapshotBuilder;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Проверки правил и цепочки прогноза на исходных данных кейса.
 * Прогноз — это тот же движок, прогнанный по всем будущим спискам подряд, поэтому здесь проверяется,
 * что после каждого списка состояние остаётся допустимым: одно место — один человек, в комнате один пол,
 * женщины только на женском этаже, никто не живёт в комнате на ремонте.
 */
class RulesAndForecastTest {
    static final Path DATA = Path.of("..", "data");

    static Snapshot start() throws Exception { return SnapshotBuilder.fromSource(SourceData.load(DATA), List.of("П4")); }

    static List<ParsedList> lists() throws Exception {
        Path dir;
        try (var st = Files.list(DATA)) { dir = st.filter(Files::isDirectory).findFirst().orElseThrow(); }
        List<Path> files;
        try (var st = Files.list(dir)) { files = st.filter(p -> p.getFileName().toString().endsWith(".xlsx")).sorted().toList(); }
        List<ParsedList> out = new ArrayList<>();
        for (Path f : files) try (InputStream in = Files.newInputStream(f)) { out.add(ShiftListParser.parse(in, f.getFileName().toString())); }
        out.sort(Comparator.comparing(l -> l.date));
        return out;
    }

    /** Жёсткие правила на готовом состоянии. Возвращает список нарушений — он должен быть пуст. */
    static List<String> broken(Snapshot s) {
        List<String> bad = new ArrayList<>();
        Map<String, String> roomOfBed = new HashMap<>();
        for (BedS b : s.beds) roomOfBed.put(b.code, b.room);
        Set<String> seenBeds = new HashSet<>(), seenPeople = new HashSet<>();
        Map<String, Set<String>> sexInRoom = new HashMap<>();
        for (Occ o : s.occupants) {
            if (!seenBeds.add(o.bed)) bad.add("на месте " + o.bed + " двое");
            if (!seenPeople.add(o.personId)) bad.add(o.personId + " живёт на двух местах");
            RoomS r = s.rooms.get(roomOfBed.get(o.bed));
            if (r == null) { bad.add("нет комнаты для места " + o.bed); continue; }
            if (r.repair) bad.add(o.personId + " живёт в комнате на ремонте " + r.code);
            if (o.sex != null) sexInRoom.computeIfAbsent(r.code, k -> new HashSet<>()).add(o.sex);
            if ("EMPLOYEE".equals(o.kind) && "F".equals(o.sex) && !r.femaleFloor && !s.guestBuildings.contains(r.building))
                bad.add("женщина " + o.personId + " не на женском этаже: " + o.bed);
            if ("EMPLOYEE".equals(o.kind) && "M".equals(o.sex) && r.femaleFloor) bad.add("мужчина " + o.personId + " на женском этаже: " + o.bed);
        }
        sexInRoom.forEach((room, sexes) -> { if (sexes.size() > 1) bad.add("в комнате " + room + " мужчины и женщины вместе"); });
        return bad;
    }

    @Test
    void startStateIsValid() throws Exception {
        assertEquals(List.of(), broken(start()));
    }

    @Test
    void chainOfAllListsKeepsHardRules() throws Exception {
        Snapshot snap = start();
        List<ParsedList> lists = lists();
        assertEquals(16, lists.size());
        int arrivals = 0, unplaced = 0;
        String firstShortage = null;
        for (ParsedList list : lists) {
            Engine engine = new Engine(snap);
            Plan plan = engine.plan(list, Map.of());
            arrivals += plan.stats.get("arrivals");
            int un = 0;
            for (Item it : plan.items) {
                if ("PLACED".equals(it.status) || "SKIPPED".equals(it.status)) continue;
                un++;
                // Тому, кому не хватило места, система обязана объяснить причину словами.
                assertNotNull(it.reason, it.key + " без объяснения");
                assertFalse(it.reason.isBlank(), it.key + " с пустым объяснением");
            }
            for (BuildingFree b : plan.buildings) {
                assertTrue(b.free >= 0, b.building + " свободно меньше нуля на " + list.date);
                assertTrue(b.occupied <= b.beds, b.building + " занято больше, чем мест, на " + list.date);
            }
            if (un > 0 && firstShortage == null) firstShortage = list.date.toString();
            unplaced += un;
            snap = engine.exportState();
            assertEquals(List.of(), broken(snap), "после списка на " + list.date);
        }
        // Итоги прогноза по исходным данным кейса: если они изменились, изменились правила — это надо заметить.
        assertEquals(2068, arrivals);
        assertEquals(6, unplaced);
        assertEquals("2027-01-07", firstShortage);
    }

    /** Комендант отключил мягкие правила: мест хватает большему числу людей, а жёсткие правила всё равно не нарушаются. */
    @Test
    void relaxedRulesPlaceMoreButKeepHardRules() throws Exception {
        Snapshot snap = start();
        int unplaced = 0, outside = 0;
        for (ParsedList list : lists()) {
            snap.relaxed = new ArrayList<>(List.of("SHIFT", "BUILDING", "DEPARTMENT"));
            Engine engine = new Engine(snap);
            Plan plan = engine.plan(list, Map.of());
            for (Item it : plan.items) {
                if (!"PLACED".equals(it.status) && !"SKIPPED".equals(it.status)) unplaced++;
                if (!it.relaxed.isEmpty()) {
                    outside++;
                    // Место вне обычных правил всегда помечено и объяснено: комендант видит его во вкладке «Проверить».
                    assertFalse(it.warnings.isEmpty(), it.key + " вне правил без отметки");
                    assertTrue(it.reason.contains("Комендант отключил"), it.key + ": " + it.reason);
                }
            }
            snap = engine.exportState();
            assertEquals(List.of(), broken(snap), "после списка на " + list.date);
        }
        assertTrue(unplaced < 6, "с отключёнными правилами без места должно остаться меньше шести, а осталось " + unplaced);
        assertTrue(outside > 0, "ни одного места вне обычных правил: отключение ничего не дало");
    }

    /** Неизвестные и жёсткие «правила» в списке отключённых ничего не меняют. */
    @Test
    void unknownRelaxedCodesAreIgnored() throws Exception {
        ParsedList list = lists().get(0);
        Plan a = new Engine(start()).plan(list, Map.of());
        Snapshot s = start();
        s.relaxed = new ArrayList<>(List.of("SEX", "REPAIR", "чушь"));
        Plan b = new Engine(s).plan(list, Map.of());
        for (int i = 0; i < a.items.size(); i++) assertEquals(a.items.get(i).bed, b.items.get(i).bed, "место для " + a.items.get(i).key);
    }

    @Test
    void sameListTwiceGivesSamePlan() throws Exception {
        ParsedList list = lists().get(0);
        Plan a = new Engine(start()).plan(list, Map.of());
        Plan b = new Engine(start()).plan(list, Map.of());
        assertEquals(a.items.size(), b.items.size());
        for (int i = 0; i < a.items.size(); i++) {
            assertEquals(a.items.get(i).key, b.items.get(i).key);
            assertEquals(a.items.get(i).bed, b.items.get(i).bed, "место для " + a.items.get(i).key);
        }
    }

    @Test
    void editInTableIsCheckedAgainstCurrentPlace() throws Exception {
        Snapshot snap = start();
        Map<String, String> roomOfBed = new HashMap<>();
        for (BedS b : snap.beds) roomOfBed.put(b.code, b.room);
        // Мужчина, у которого в комнате есть сосед: сменили пол — место перестаёт подходить.
        Map<String, Integer> inRoom = new HashMap<>();
        for (Occ o : snap.occupants) inRoom.merge(roomOfBed.get(o.bed), 1, Integer::sum);
        Occ man = snap.occupants.stream()
                .filter(o -> "EMPLOYEE".equals(o.kind) && "M".equals(o.sex) && inRoom.get(roomOfBed.get(o.bed)) > 1
                        && !snap.guestBuildings.contains(snap.rooms.get(roomOfBed.get(o.bed)).building))
                .findFirst().orElseThrow();
        Emp e = snap.employees.get(man.personId);
        Engine engine = new Engine(snap);
        assertEquals(List.of(), engine.stayProblems(e.tab, e.sex, e.shift, e.camp, man.bed), "без правок место подходит");
        assertFalse(engine.stayProblems(e.tab, "F", e.shift, e.camp, man.bed).isEmpty(), "смена пола должна дать вопрос");
        String otherShift = "DAY".equals(e.shift) ? "NIGHT" : "DAY";
        assertFalse(engine.stayProblems(e.tab, e.sex, otherShift, e.camp, man.bed).isEmpty(), "смена смены при соседе должна дать вопрос");
        String otherCamp = snap.rooms.values().stream().map(r -> r.camp).filter(c -> !c.equals(e.camp)).findFirst().orElseThrow();
        assertFalse(engine.stayProblems(e.tab, e.sex, e.shift, otherCamp, man.bed).isEmpty(), "смена лагеря должна дать вопрос");
    }

    @Test
    void hardCheckRefusesWrongPlaces() throws Exception {
        Snapshot snap = start();
        Engine engine = new Engine(snap);
        Occ someone = snap.occupants.get(0);
        // Занятое место выбрать нельзя ни для кого.
        assertNotNull(engine.hardCheck("НОВЫЙ", someone.sex, someone.bed));
        // Комната на ремонте недоступна.
        RoomS repair = snap.rooms.values().stream().filter(r -> r.repair).findFirst().orElse(null);
        if (repair != null) {
            BedS bed = snap.beds.stream().filter(b -> b.room.equals(repair.code)).findFirst().orElseThrow();
            assertNotNull(engine.hardCheck("НОВЫЙ", "M", bed.code));
        }
    }
}
