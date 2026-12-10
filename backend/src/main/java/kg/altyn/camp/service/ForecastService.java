package kg.altyn.camp.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import kg.altyn.camp.domain.Entities.*;
import kg.altyn.camp.engine.Engine;
import kg.altyn.camp.engine.Model.*;
import kg.altyn.camp.engine.Norm;
import kg.altyn.camp.excel.ShiftListParser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Прогноз по будущим спискам и песочница «что если».
 * Те же правила расселения прогоняются по всем будущим спискам подряд, но в базу ничего не записывается.
 * Спорные случаи в прогнозе считаются нерешёнными: решать их будет комендант в день заезда.
 */
@Service
public class ForecastService {
    final StateService state; final ObjectMapper json;
    private final Map<String, ParsedList> cache = new ConcurrentHashMap<>();

    private final SyncService sync;

    public ForecastService(StateService state, ObjectMapper json, SyncService sync) { this.state = state; this.json = json; this.sync = sync; }

    /** Будущие списки: файлы из папки данных и списки, загруженные в «Расселение», но ещё не применённые. */
    List<ParsedList> futureLists() {
        Map<LocalDate, ParsedList> byDate = new TreeMap<>();
        Path dir = state.dataPath();
        if (Files.isDirectory(dir)) {
            try (Stream<Path> walk = Files.walk(dir, 3)) {
                for (Path p : (Iterable<Path>) walk.filter(x -> x.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".xlsx")
                        && !x.getFileName().toString().startsWith("~"))::iterator) {
                    try {
                        String key = p + ":" + Files.getLastModifiedTime(p).toMillis() + ":" + Files.size(p);
                        ParsedList l = cache.get(key);
                        if (l == null) {
                            try (InputStream in = Files.newInputStream(p)) { l = ShiftListParser.parse(in, p.getFileName().toString()); }
                            cache.put(key, l);
                        }
                        if (l.date != null && !(l.arrivals.isEmpty() && l.departures.isEmpty())) byDate.put(l.date, l);
                    } catch (Exception ignored) { /* нечитаемый файл в прогноз не попадает */ }
                }
            } catch (Exception ignored) { }
        }
        // То, что видит папка списков: файлы .xls, отдельная папка и подключённые Google Таблицы (таблица главнее файла).
        try {
            for (ParsedList l : sync.lists()) if (!(l.arrivals.isEmpty() && l.departures.isEmpty())) byDate.put(l.date, l);
        } catch (Exception ignored) { }
        Set<LocalDate> applied = new HashSet<>();
        LocalDate last = null;
        List<SettlementRun> runs = new ArrayList<>(state.runs.findAll());
        runs.sort(Comparator.comparing((SettlementRun r) -> r.id));
        for (SettlementRun r : runs) {
            if ("APPLIED".equals(r.status)) { applied.add(r.runDate); if (last == null || r.runDate.isAfter(last)) last = r.runDate; continue; }
            if (!"PREVIEW".equals(r.status) || r.parsedJson == null || r.runDate == null) continue;
            try {
                ParsedList l = json.readValue(r.parsedJson, ParsedList.class);
                l.date = r.runDate;
                if (!(l.arrivals.isEmpty() && l.departures.isEmpty())) byDate.put(r.runDate, l);   // загруженный список главнее файла из папки
            } catch (Exception ignored) { }
        }
        List<ParsedList> out = new ArrayList<>();
        for (Map.Entry<LocalDate, ParsedList> e : byDate.entrySet()) {
            if (applied.contains(e.getKey()) || (last != null && e.getKey().isBefore(last))) continue;
            out.add(e.getValue());
        }
        return out;
    }

    /**
     * Состояние комнат на утро заезда по этому расселению: сегодняшнее плюс все более ранние списки, которые ещё не применены.
     * Без этого предварительный план не знает, кто к тому дню выедет и какие места освободятся.
     * Для более ранних списков берутся решения и отключённые правила из их предпросмотра, если комендант его уже открывал.
     * В базу ничего не записывается; в used попадают даты учтённых списков.
     */
    public Snapshot baseFor(SettlementRun run, List<LocalDate> used) {
        Snapshot snap = state.snapshot();
        if (run.runDate == null) return snap;
        Map<LocalDate, SettlementRun> previews = new HashMap<>();
        List<SettlementRun> runs = new ArrayList<>(state.runs.findAll());
        runs.sort(Comparator.comparing((SettlementRun r) -> r.id));
        for (SettlementRun r : runs) if ("PREVIEW".equals(r.status) && r.runDate != null && !r.id.equals(run.id)) previews.put(r.runDate, r);
        for (ParsedList l : futureLists()) {
            if (l.date == null || !l.date.isBefore(run.runDate)) continue;
            SettlementRun pr = previews.get(l.date);
            Map<String, kg.altyn.camp.engine.Model.Override> ov = Map.of();
            if (pr != null && pr.overridesJson != null && !pr.overridesJson.isBlank()) {
                try { ov = json.readValue(pr.overridesJson, new com.fasterxml.jackson.core.type.TypeReference<LinkedHashMap<String, kg.altyn.camp.engine.Model.Override>>() {}); }
                catch (Exception ignored) { }
            }
            snap.relaxed = pr == null ? new ArrayList<>() : SettlementService.relaxedOf(pr);
            Engine engine = new Engine(snap);
            engine.plan(l, ov);
            snap = engine.exportState();
            used.add(l.date);
        }
        snap.relaxed = new ArrayList<>();
        return snap;
    }

    private static final Pattern ROOM = Pattern.compile("^([ПЛ]\\d)\\s*-\\s*(\\d{3})$");
    private static final Pattern BUILDING = Pattern.compile("^([ПЛ]\\d)$");
    private static final Pattern FLOOR = Pattern.compile("^([ПЛ]\\d)\\D*?(\\d)\\s*(?:-?\\s*[ЙИ]?\\s*)?ЭТ.*$|^([ПЛ]\\d)\\s*ЭТАЖ\\s*(\\d)$");

    /** Разбирает «П2-214, П2 3 этаж, Л1» в набор комнат. Непонятные куски возвращаются отдельно. */
    Set<String> roomsToClose(String spec, Snapshot snap, List<String> labels, List<String> unknown) {
        Set<String> out = new LinkedHashSet<>();
        if (spec == null) return out;
        for (String raw : spec.split("[,;\\n]")) {
            String t = raw.trim().toUpperCase(Locale.ROOT).replace('P', 'П').replace('L', 'Л').replaceAll("\\s+", " ");
            if (t.isEmpty()) continue;
            t = t.replaceAll("^(КОМНАТ[АУЫ]|КОРПУС)\\s+", "");
            Matcher m;
            int before = out.size();
            if ((m = ROOM.matcher(t)).matches()) {
                String code = m.group(1) + "-" + m.group(2);
                if (snap.rooms.containsKey(code)) { out.add(code); labels.add("комната " + code); }
            } else if ((m = BUILDING.matcher(t)).matches()) {
                for (RoomS r : snap.rooms.values()) if (r.building.equals(m.group(1))) out.add(r.code);
                if (out.size() > before) labels.add("корпус " + m.group(1));
            } else if ((m = FLOOR.matcher(t)).matches()) {
                String b = m.group(1) != null ? m.group(1) : m.group(3);
                int f = Integer.parseInt(m.group(2) != null ? m.group(2) : m.group(4));
                for (RoomS r : snap.rooms.values()) if (r.building.equals(b) && r.floor == f) out.add(r.code);
                if (out.size() > before) labels.add("корпус " + b + ", " + f + " этаж");
            }
            if (out.size() == before) unknown.add(raw.trim());
        }
        return out;
    }

    /**
     * Закрывает комнаты в черновом состоянии и подбирает жильцам новые места по правилам.
     * Возвращает, кого затронуло; состояние snap после вызова — как было бы после закрытия.
     */
    Map<String, Object> closeRooms(Snapshot snap, Set<String> codes, LocalDate today) {
        int already = 0;
        for (String c : codes) { RoomS r = snap.rooms.get(c); if (r.repair) already++; r.repair = true; }
        Engine engine = new Engine(snap);
        engine.today = today;
        Map<String, Occ> occByBed = new HashMap<>();
        for (Occ o : snap.occupants) occByBed.put(o.bed, o);
        Map<String, BedS> bedByCode = new HashMap<>();
        for (BedS b : snap.beds) bedByCode.put(b.code, b);
        Map<String, Booking> bookings = new HashMap<>();
        for (Booking b : snap.bookings) bookings.put(b.id, b);

        List<Map<String, Object>> left = new ArrayList<>();
        Map<String, Integer> toBuilding = new TreeMap<>();
        int affected = 0, moved = 0, beds = 0;
        List<BedS> closing = new ArrayList<>();
        for (BedS b : snap.beds) if (codes.contains(b.room)) closing.add(b);
        closing.sort(Comparator.comparing(b -> b.code));
        for (BedS b : closing) {
            beds++;
            Occ o = occByBed.get(b.code);
            Set<String> ids = new LinkedHashSet<>();
            if (b.ownerA != null) ids.add(b.ownerA);
            if (b.ownerB != null) ids.add(b.ownerB);
            if (o != null) ids.add(o.personId);
            if (ids.isEmpty()) continue;
            affected += ids.size();
            String lead = o != null ? o.personId : ids.iterator().next();
            Emp e = snap.employees.get(lead);
            Booking g = bookings.get(lead);
            Item sug = e != null
                    ? engine.suggest("EMPLOYEE", e.tab, e.fio, e.sex, e.shift, e.camp, e.department, e.position, e.category, today, o != null ? o.plannedOut : null)
                    : engine.suggest("GUEST", lead, o != null ? o.fio : null, g != null ? g.sex : o != null ? o.sex : null, null, null,
                            g != null ? g.org : null, null, null, today, o != null ? o.plannedOut : g != null ? g.dateOut : null);
            Option pick = sug.options.stream().filter(x -> x.violations.isEmpty()).findFirst().orElse(null);
            if (pick == null) {
                for (String id : ids) {
                    Emp pe = snap.employees.get(id);
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", id); m.put("fio", pe != null ? pe.fio : o != null && id.equals(o.personId) ? o.fio : id);
                    m.put("bed", b.code); m.put("here", o != null && id.equals(o.personId));
                    m.put("why", sug.reason != null ? sug.reason : "По правилам свободных мест нет");
                    left.add(m);
                }
                continue;
            }
            moved += ids.size();
            toBuilding.merge(pick.building, ids.size(), Integer::sum);
            engine.take(pick.bed, lead, e != null ? e.fio : o != null ? o.fio : null, e != null ? "EMPLOYEE" : "GUEST",
                    e != null ? e.sex : o != null ? o.sex : null, e != null ? e.shift : null, o != null ? o.plannedOut : null);
            // Переносим в черновое состояние: жилец и закрепление пары переезжают на новое место.
            BedS nb = bedByCode.get(pick.bed);
            if (o != null) { o.bed = nb.code; occByBed.remove(b.code); occByBed.put(nb.code, o); }
            if (b.owned() && !snap.guestBuildings.contains(snap.rooms.get(nb.room).building)) {
                nb.ownerA = b.ownerA; nb.ownerB = b.ownerB; b.ownerA = null; b.ownerB = null;
            }
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("rooms", codes.size()); res.put("roomsAlready", already); res.put("beds", beds);
        res.put("affected", affected); res.put("moved", moved); res.put("left", left.size());
        res.put("leftPeople", left.size() > 60 ? left.subList(0, 60) : left);
        res.put("toBuilding", toBuilding);
        return res;
    }

    /** Добавляет в список условных новичков: подразделение и должность берутся самые частые для лагеря и смены. */
    String addNewcomers(ParsedList list, Snapshot snap, int n, String camp, String shift) {
        Map<String, Integer> freq = new HashMap<>();
        Map<String, Emp> sample = new HashMap<>();
        for (Emp e : snap.employees.values()) {
            if (!"M".equals(e.sex) || e.department == null || !Objects.equals(camp, e.camp) || !Objects.equals(shift, e.shift)) continue;
            String k = e.department + "|" + e.position;
            freq.merge(k, 1, Integer::sum); sample.putIfAbsent(k, e);
        }
        Emp tpl = freq.entrySet().stream().max(Map.Entry.<String, Integer>comparingByValue().thenComparing(Map.Entry.comparingByKey()))
                .map(x -> sample.get(x.getKey())).orElse(null);
        if (tpl == null) return null;
        for (int i = 1; i <= n; i++) {
            Row r = new Row();
            r.sheet = "Что если"; r.rowNo = 0; r.tab = "НОВ-" + i; r.fio = "Условный новичок " + i; r.sex = "M"; r.sexRaw = "М";
            r.department = tpl.department; r.position = tpl.position; r.shift = shift; r.camp = camp; r.campRaw = camp;
            r.dateIn = list.date; r.dateOut = list.date.plusDays(snap.rotationDays);
            list.arrivals.add(r);
        }
        return tpl.department + ", " + tpl.position;
    }

    private List<Map<String, Object>> chain(Snapshot snap, List<ParsedList> lists) { return chain(snap, lists, null); }

    /**
     * Прогон списков подряд. Если передан список accepted — это вариант «принять запасное предложение системы»:
     * каждому, кому по правилам места не нашлось, назначается первый предложенный вариант, и он записывается в accepted.
     */
    private List<Map<String, Object>> chain(Snapshot snap, List<ParsedList> lists, List<Map<String, Object>> accepted) {
        List<Map<String, Object>> steps = new ArrayList<>();
        for (ParsedList list : lists) {
            Engine engine = new Engine(snap);
            Plan plan = engine.plan(list, Map.of());
            if (accepted != null) {
                Map<String, kg.altyn.camp.engine.Model.Override> ov = new LinkedHashMap<>();
                Map<String, Option> picked = new LinkedHashMap<>();
                for (Item it : plan.items) {
                    if ("PLACED".equals(it.status) || "SKIPPED".equals(it.status) || it.options.isEmpty()) continue;
                    ov.put(it.key, new kg.altyn.camp.engine.Model.Override(it.options.get(0).bed, "FORECAST", "Запасной вариант системы"));
                    picked.put(it.key, it.options.get(0));
                }
                if (!ov.isEmpty()) {
                    engine = new Engine(snap);
                    plan = engine.plan(list, ov);
                    for (Item it : plan.items) {
                        Option o = picked.get(it.key);
                        if (o == null || !"PLACED".equals(it.status)) continue;
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("date", list.date); m.put("id", it.key); m.put("fio", it.fio); m.put("bed", it.bed); m.put("building", it.building);
                        m.put("violations", o.violations);
                        accepted.add(m);
                    }
                }
            }
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("date", list.date); s.put("file", list.fileName);
            for (String k : List.of("arrivals", "departures", "guests", "guestDepartures", "placed", "newTotal", "needsDecision", "noPlace", "toCheck", "issues"))
                s.put(k, plan.stats.getOrDefault(k, 0));
            List<Map<String, Object>> un = new ArrayList<>();
            for (Item it : plan.items) {
                if ("PLACED".equals(it.status) || "SKIPPED".equals(it.status)) continue;
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", it.key); m.put("fio", it.fio); m.put("status", it.status); m.put("why", it.reason);
                m.put("camp", it.camp); m.put("shift", it.shift); m.put("department", it.department); m.put("kind", it.kind);
                m.put("option", it.options.isEmpty() ? null : it.options.get(0).bed + (it.options.get(0).violations.isEmpty() ? "" : " — " + String.join("; ", it.options.get(0).violations)));
                un.add(m);
            }
            s.put("unplacedTotal", un.size());
            s.put("unplaced", un.size() > 40 ? un.subList(0, 40) : un);
            s.put("buildings", plan.buildings);
            steps.add(s);
            snap = engine.exportState();
        }
        return steps;
    }

    private static int total(List<Map<String, Object>> steps) { return steps.stream().mapToInt(s -> (Integer) s.get("unplacedTotal")).sum(); }

    private static LocalDate first(List<Map<String, Object>> steps) {
        for (Map<String, Object> s : steps) if ((Integer) s.get("unplacedTotal") > 0) return (LocalDate) s.get("date");
        return null;
    }

    @SuppressWarnings("unchecked")
    private static int guestsLeft(List<Map<String, Object>> steps) {
        int n = 0;
        for (Map<String, Object> s : steps) for (Map<String, Object> u : (List<Map<String, Object>>) s.get("unplaced")) if ("GUEST".equals(u.get("kind"))) n++;
        return n;
    }

    private static Map<String, Object> decision(String key, String title, String how, String why, int base, List<Map<String, Object>> steps, List<String> cost) {
        Map<String, Object> d = new LinkedHashMap<>();
        int un = total(steps);
        d.put("key", key); d.put("title", title); d.put("how", how); d.put("why", why);
        d.put("unplaced", un); d.put("saved", base - un); d.put("firstShortage", first(steps)); d.put("solves", un == 0); d.put("cost", cost);
        return d;
    }

    /**
     * На чём основан прогноз и какие решения есть. Каждое решение система не просто называет, а прогоняет
     * по всем будущим спискам теми же правилами и показывает итог: сколько человек останется без места и чем за это заплачено.
     */
    @Transactional(readOnly = true)
    @SuppressWarnings("unchecked")
    public Map<String, Object> decisions() {
        List<ParsedList> lists = futureLists();
        LocalDate today = state.today();
        Map<String, Object> res = new LinkedHashMap<>();
        Snapshot now = state.snapshot();
        List<Map<String, Object>> base = chain(state.snapshot(), lists);
        int baseUn = total(base);
        LocalDate firstDay = first(base);
        res.put("unplaced", baseUn); res.put("firstShortage", firstDay);

        // ---------- на чём основан расчёт
        List<String> basis = new ArrayList<>();
        long repairRooms = now.rooms.values().stream().filter(r -> r.repair).count();
        if (lists.isEmpty()) basis.add("Будущих списков нет: считать пока не по чему");
        else basis.add("Списки: " + lists.size() + ", с " + Norm.ruDate(lists.get(0).date) + " по " + Norm.ruDate(lists.get(lists.size() - 1).date)
                + ". Берутся файлы из папки списков, подключённые Google Таблицы и загруженные черновики; применённые списки в расчёт уже не идут");
        basis.add("Отправная точка — сегодняшнее состояние (" + Norm.ruDate(today) + "): проживает " + now.occupants.size() + " чел., места закреплены за парами сменщиков, комнат на ремонте: " + repairRooms);
        basis.add("Каждый список прогоняется теми же правилами, что и настоящее расселение. Состояние после одного списка становится началом для следующего. В базу ничего не записывается");
        basis.add("Допущения: все из листа «Выезд» уезжают в день списка; гости заселяются по броням в день ближайшего списка; комната на ремонте закрыта весь период; "
                + "спорные случаи считаются нерешёнными — человек числится без места, пока комендант не выберет вариант");
        res.put("basis", basis);

        // ---------- почему возникает нехватка
        List<String> why = new ArrayList<>();
        Set<String> camps = new LinkedHashSet<>();
        for (Map<String, Object> s : base) for (Map<String, Object> u : (List<Map<String, Object>>) s.get("unplaced")) if (u.get("camp") != null) camps.add(String.valueOf(u.get("camp")));
        if (baseUn > 0 && !base.isEmpty()) {
            Map<String, Object> at = base.stream().filter(s -> firstDay.equals(s.get("date"))).findFirst().orElse(base.get(0));
            List<BuildingFree> start = (List<BuildingFree>) base.get(0).get("buildings");
            for (BuildingFree b : (List<BuildingFree>) at.get("buildings")) {
                if (b.free > 0 || !camps.contains(b.camp) || now.guestBuildings.contains(b.building)) continue;
                int was = start.stream().filter(x -> x.building.equals(b.building)).mapToInt(x -> x.free).findFirst().orElse(0);
                LocalDate zero = null;
                for (Map<String, Object> s : base) {
                    boolean empty = ((List<BuildingFree>) s.get("buildings")).stream().anyMatch(x -> x.building.equals(b.building) && x.free == 0);
                    if (empty) { zero = (LocalDate) s.get("date"); break; }
                }
                why.add("Корпус " + b.building + ": свободных мест " + was + " после списка на " + Norm.ruDate((LocalDate) base.get(0).get("date"))
                        + " и 0 начиная с " + Norm.ruDate(zero));
            }
            int newcomers = base.stream().mapToInt(s -> (Integer) s.get("newTotal")).sum();
            why.add("Каждый список привозит новичков (в среднем " + Math.round((double) newcomers / base.size()) + " на список, всего " + newcomers
                    + "), а освобождает место только тот, кто уходит совсем: сменщики делят одно место по очереди, поэтому свободные места только убывают");
        }
        res.put("why", why);

        // ---------- варианты решения, каждый посчитан прогоном
        List<Map<String, Object>> out = new ArrayList<>();
        if (baseUn > 0) {
            // А. Вернуть из ремонта комнаты в лагере, где не хватает мест
            Snapshot sa = state.snapshot();
            List<String> opened = new ArrayList<>();
            for (RoomS r : sa.rooms.values()) if (r.repair && camps.contains(r.camp) && !sa.guestBuildings.contains(r.building)) { r.repair = false; opened.add(r.code); }
            if (!opened.isEmpty()) {
                long beds = sa.beds.stream().filter(b -> opened.contains(b.room)).count();
                List<Map<String, Object>> st = chain(sa, lists);
                int un = total(st);
                out.add(decision("repair", "Закончить ремонт до " + Norm.ruDate(firstDay) + ": " + String.join(", ", opened) + " (мест: " + beds + ")",
                        "«Карта комнат» → комната → «Вернуть в работу». Или помощнику: «открой комнату " + opened.get(0) + " после ремонта»",
                        "Комната на ремонте в расселении не участвует. Эти комнаты стоят в том же лагере, где не хватает мест, — вернуть их дешевле, чем отступать от правил",
                        baseUn, st, List.of(un == 0 ? "Правила не нарушаются" : "Правила не нарушаются, но мест хватит не всем: останется " + un)));
            }
            // Б. Принять запасной вариант системы для каждого, кому не хватило места
            List<Map<String, Object>> acc = new ArrayList<>();
            List<Map<String, Object>> sb = chain(state.snapshot(), lists, acc);
            if (!acc.isEmpty()) {
                Map<String, Integer> byB = new TreeMap<>();
                Set<String> viol = new LinkedHashSet<>();
                int reserve = 0;
                for (Map<String, Object> a : acc) {
                    byB.merge(String.valueOf(a.get("building")), 1, Integer::sum);
                    if (now.guestBuildings.contains(String.valueOf(a.get("building")))) reserve++;
                    for (String v : (List<String>) a.get("violations")) viol.add(v.replaceAll(":.*$", "").replaceAll("\\s*\\(.*$", ""));
                }
                List<String> cost = new ArrayList<>();
                cost.add("Куда попадут: " + byB.entrySet().stream().map(e -> e.getKey() + " — " + e.getValue() + " чел.").collect(java.util.stream.Collectors.joining(", ")));
                if (!viol.isEmpty()) cost.add("Отступления от правил: " + String.join("; ", viol).toLowerCase(Locale.ROOT));
                int gl = guestsLeft(sb) - guestsLeft(base);
                if (reserve > 0) cost.add("Гостевой резерв уменьшится на " + reserve + ". " + (gl > 0 ? "Гостям по броням не хватит мест: " + gl : "По броням гостям мест всё равно хватает"));
                cost.add("Место в гостевом корпусе за сотрудником не закрепляется: в следующую вахту вопрос вернётся");
                Map<String, Object> dres = decision("reserve", "Заселять по запасному варианту системы",
                        "В день заезда в расселении у человека будет стоять «нужно решение» — выберите первый предложенный вариант",
                        "Когда по правилам места нет, система сама ищет ближайшее допустимое: резерв в гостевом корпусе, если бронями он не занят, затем другой корпус того же лагеря. "
                                + "Жёсткие правила (пол, женский этаж, ремонт, чужое закреплённое место) при этом не нарушаются",
                        baseUn, sb, cost);
                dres.put("deviations", acc.size());
                out.add(dres);
            }
            // А+Б. Сначала ремонт, а кому всё равно не хватило — запасной вариант
            if (!opened.isEmpty() && !acc.isEmpty() && !Boolean.TRUE.equals(out.get(0).get("solves"))) {
                Snapshot sc = state.snapshot();
                for (RoomS r : sc.rooms.values()) if (opened.contains(r.code)) r.repair = false;
                List<Map<String, Object>> acc2 = new ArrayList<>();
                List<Map<String, Object>> st = chain(sc, lists, acc2);
                long res2 = acc2.stream().filter(a -> now.guestBuildings.contains(String.valueOf(a.get("building")))).count();
                int gl = guestsLeft(st) - guestsLeft(base);
                List<String> cost = new ArrayList<>();
                cost.add("С отступлением от правил заселятся " + acc2.size() + " чел. вместо " + acc.size());
                if (res2 > 0) cost.add("Гостевой резерв уменьшится на " + res2 + ". " + (gl > 0 ? "Гостям по броням не хватит мест: " + gl : "По броням гостям мест хватает"));
                Map<String, Object> d = decision("both", "Закончить ремонт, а остальным дать запасной вариант",
                        "Сначала верните комнаты " + String.join(", ", opened) + " в работу, затем в день заезда принимайте предложенный вариант",
                        "Ремонт возвращает места без отступлений от правил, запасной вариант закрывает остаток. Так отступлений меньше всего", baseUn, st, cost);
                d.put("deviations", acc2.size());
                out.add(d);
            }
            // В. Ничего не менять
            List<String> dates = new ArrayList<>();
            for (Map<String, Object> s : base) if ((Integer) s.get("unplacedTotal") > 0) dates.add(Norm.ruDate((LocalDate) s.get("date")).substring(0, 5));
            out.add(decision("wait", "Ничего не менять и решать в день заезда",
                    "В дни " + String.join(", ", dates) + " в «Делах» появится «Нужно заселить»",
                    "Так стоит делать, только если состав списков ещё изменится. Иначе человек приезжает, а места нет: решение принимается в спешке",
                    baseUn, base, List.of("Без места: " + baseUn + " чел. за период")));
            // Что советует система: вариант, который расселяет всех с наименьшим числом отступлений; если такого нет — тот, что спасает больше людей.
            Map<String, Object> best = null;
            for (Map<String, Object> d : out) {
                if ("wait".equals(d.get("key"))) continue;
                int dv = d.get("deviations") == null ? 0 : (Integer) d.get("deviations");
                int bv = best == null || best.get("deviations") == null ? 0 : (Integer) best.get("deviations");
                if (best == null || (Integer) d.get("unplaced") < (Integer) best.get("unplaced")
                        || (d.get("unplaced").equals(best.get("unplaced")) && dv < bv)) best = d;
            }
            if (best != null) { best.put("recommended", true); out.remove(best); out.add(0, best); }
        }
        res.put("decisions", out);
        return res;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> forecast(String close, int add, String camp, String shift) {
        List<ParsedList> lists = futureLists();
        LocalDate today = state.today();
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("today", today);
        res.put("lists", lists.size());
        res.put("from", lists.isEmpty() ? null : lists.get(0).date);
        res.put("to", lists.isEmpty() ? null : lists.get(lists.size() - 1).date);
        List<String> camps = new ArrayList<>(new TreeSet<>(state.snapshot().rooms.values().stream().map(r -> r.camp).toList()));
        res.put("camps", camps);
        res.put("guestBuildings", state.guestBuildings());

        List<Map<String, Object>> base = chain(state.snapshot(), lists);
        boolean scenario = (close != null && !close.isBlank()) || add > 0;
        res.put("scenario", scenario);
        List<Map<String, Object>> steps = base;
        if (scenario) {
            Snapshot snap = state.snapshot();
            Map<String, Object> sc = new LinkedHashMap<>();
            List<String> labels = new ArrayList<>(), unknown = new ArrayList<>();
            Set<String> codes = roomsToClose(close, snap, labels, unknown);
            sc.put("closed", labels); sc.put("unknown", unknown);
            if (!codes.isEmpty()) sc.put("repair", closeRooms(snap, codes, today));
            List<ParsedList> ls = lists;
            if (add > 0 && !lists.isEmpty()) {
                add = Math.min(add, 300);
                String c = camp != null && camps.contains(camp) ? camp : camps.get(0);
                String sh = "NIGHT".equals(shift) ? "NIGHT" : "DAY";
                ParsedList first = json.convertValue(lists.get(0), ParsedList.class);   // копия: исходный список не меняется
                String who = addNewcomers(first, snap, add, c, sh);
                ls = new ArrayList<>(lists); ls.set(0, first);
                Map<String, Object> a = new LinkedHashMap<>();
                a.put("count", who == null ? 0 : add); a.put("camp", c); a.put("shift", sh); a.put("as", who); a.put("date", first.date);
                sc.put("added", a);
            }
            steps = chain(snap, ls);
            for (int i = 0; i < steps.size(); i++) {
                steps.get(i).put("baseUnplaced", base.get(i).get("unplacedTotal"));
            }
            res.put("plan", sc);
        }
        res.put("steps", steps);
        int total = 0; LocalDate first = null;
        for (Map<String, Object> s : steps) {
            int n = (Integer) s.get("unplacedTotal");
            total += n;
            if (n > 0 && first == null) first = (LocalDate) s.get("date");
        }
        int baseTotal = base.stream().mapToInt(s -> (Integer) s.get("unplacedTotal")).sum();
        res.put("unplaced", total); res.put("baseUnplaced", baseTotal); res.put("firstShortage", first);
        res.put("arrivals", steps.stream().mapToInt(s -> (Integer) s.get("arrivals")).sum());
        return res;
    }
}
