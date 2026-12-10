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
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Проверка движка на исходных данных кейса: список на 12.12.2026. */
class EngineRealDataTest {
    static final Path DATA = Path.of("..", "data");

    static ParsedList parse(String name) throws Exception {
        Path dir;
        try (var st = Files.list(DATA)) { dir = st.filter(Files::isDirectory).findFirst().orElseThrow(); }
        try (InputStream in = Files.newInputStream(dir.resolve(name))) { return ShiftListParser.parse(in, name); }
    }

    @Test
    void realListForDecember12() throws Exception {
        SourceData d = SourceData.load(DATA);
        assertEquals(250, d.rooms.size());
        assertEquals(600, d.beds.size());
        assertEquals(1018, d.employees.size());
        assertEquals(511, d.stays.size());
        assertTrue(d.warnings.isEmpty(), d.warnings.toString());

        ParsedList list = parse("Вахта_2026-12-12.xlsx");
        assertEquals(LocalDate.of(2026, 12, 12), list.date);
        assertEquals(137, list.arrivals.size());
        assertEquals(135, list.departures.size());
        assertEquals(4, list.arrivalsHeaderRow);
        assertTrue(list.issues.isEmpty(), list.issues.stream().map(i -> i.text).toList().toString());

        Plan plan = new Engine(SnapshotBuilder.fromSource(d, List.of("П4"))).plan(list, Map.of());
        System.out.println("STATS " + plan.stats);
        plan.items.stream().filter(i -> !"FIXED".equals(i.source)).forEach(i ->
                System.out.println(i.key + " " + i.fio + " -> " + i.status + " " + i.bed + " | " + i.reason + " " + i.warnings + " " + i.hints
                        + " " + i.options.stream().map(o -> o.bed + o.violations).toList()));
        plan.issues.forEach(i -> System.out.println("ISSUE " + i.level + " " + i.text));
        plan.buildings.forEach(b -> System.out.println(b.building + " beds=" + b.beds + " occ=" + b.occupied + " free=" + b.free + " repair=" + b.repair));

        assertEquals(135, plan.stats.get("fixed"));
        assertEquals(2, plan.stats.get("newPlaced"));
        assertEquals(0, plan.stats.get("needsDecision"));
        assertEquals(0, plan.stats.get("noPlace"));
        assertEquals(2, plan.stats.get("guestDepartures"));
        Item zif = plan.items.stream().filter(i -> i.key.equals("2019")).findFirst().orElseThrow();
        assertEquals("П2", zif.building);
        Item mine = plan.items.stream().filter(i -> i.key.equals("2020")).findFirst().orElseThrow();
        assertEquals("Л2", mine.building);
    }
}
