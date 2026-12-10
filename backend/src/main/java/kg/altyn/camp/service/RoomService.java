package kg.altyn.camp.service;

import kg.altyn.camp.domain.Entities.*;
import kg.altyn.camp.engine.Engine;
import kg.altyn.camp.engine.Model.Item;
import kg.altyn.camp.engine.Model.Option;
import kg.altyn.camp.engine.Model.Snapshot;
import kg.altyn.camp.engine.Norm;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

/** Комнаты и жильцы: карта, ручное переселение, ремонт, история проживания. */
@Service
public class RoomService {
    final StateService state;

    public RoomService(StateService state) { this.state = state; }

    // ---------------------------------------------------------------- чтение

    /** Все нужные для карты данные, загруженные одним разом. */
    private final class Ctx {
        final Map<String, Room> rooms = new LinkedHashMap<>();
        final Map<String, List<Bed>> bedsByRoom = new LinkedHashMap<>();
        final Map<String, Stay> stayByBed = new HashMap<>();
        final Map<String, Stay> stayByPerson = new HashMap<>();
        final Map<String, Employee> emps = new HashMap<>();
        final Map<String, GuestBooking> guests = new HashMap<>();
        final Set<String> guestBuildings = new HashSet<>(state.guestBuildings());

        Ctx() {
            for (Room r : state.rooms.findAll()) rooms.put(r.code, r);
            List<Bed> all = new ArrayList<>(state.beds.findAll());
            all.sort(Comparator.comparing(b -> b.code));
            for (Bed b : all) bedsByRoom.computeIfAbsent(b.roomCode, k -> new ArrayList<>()).add(b);
            for (Stay s : state.stays.findByActualOutIsNull()) { stayByBed.put(s.bedCode, s); stayByPerson.put(s.personId, s); }
            for (Employee e : state.employees.findAll()) emps.put(e.tab, e);
            for (GuestBooking g : state.bookings.findAll()) guests.put(g.id, g);
        }

        String sexOf(String kind, String id) {
            if ("GUEST".equals(kind)) { GuestBooking g = guests.get(id); return g == null ? null : g.sex; }
            Employee e = emps.get(id);
            return e == null ? null : e.sex;
        }

        Map<String, Object> bedView(Bed b, Room r) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", b.code);
            Stay s = stayByBed.get(b.code);
            List<Map<String, Object>> owners = new ArrayList<>();
            for (String tab : new String[]{b.ownerA, b.ownerB}) {
                if (tab == null) continue;
                Employee e = emps.get(tab);
                Map<String, Object> o = new LinkedHashMap<>();
                o.put("tab", tab);
                o.put("fio", e == null ? null : e.fio);
                o.put("here", s != null && tab.equals(s.personId));
                owners.add(o);
            }
            m.put("owners", owners);
            if (s != null) {
                Map<String, Object> o = new LinkedHashMap<>();
                o.put("id", s.personId); o.put("fio", s.fio); o.put("kind", s.kind);
                o.put("dateIn", s.dateIn); o.put("plannedOut", s.plannedOut);
                m.put("occupant", o);
            }
            String st = "REPAIR".equals(r.status) ? "REPAIR" : s != null ? "OCCUPIED" : !owners.isEmpty() ? "AWAY" : "FREE";
            m.put("state", st);
            return m;
        }

        Map<String, Object> roomView(Room r) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", r.code); m.put("building", r.building); m.put("camp", r.camp); m.put("floor", r.floor);
            m.put("capacity", r.capacity); m.put("femaleFloor", r.femaleFloor); m.put("status", r.status);
            Set<String> shifts = new TreeSet<>();
            List<Map<String, Object>> bv = new ArrayList<>();
            int occupied = 0, free = 0;
            for (Bed b : bedsByRoom.getOrDefault(r.code, List.of())) {
                Map<String, Object> v = bedView(b, r);
                bv.add(v);
                if ("OCCUPIED".equals(v.get("state"))) occupied++;
                if ("FREE".equals(v.get("state"))) free++;
                for (String tab : new String[]{b.ownerA, b.ownerB}) {
                    Employee e = tab == null ? null : emps.get(tab);
                    if (e != null && e.shift != null) shifts.add(e.shift);
                }
                Stay s = stayByBed.get(b.code);
                if (s != null && "EMPLOYEE".equals(s.kind)) {
                    Employee e = emps.get(s.personId);
                    if (e != null && e.shift != null) shifts.add(e.shift);
                }
            }
            m.put("shift", shifts.isEmpty() ? null : shifts.size() == 1 ? shifts.iterator().next() : "MIXED");
            m.put("occupied", occupied); m.put("free", free);
            m.put("beds", bv);
            return m;
        }
    }

    /** Сводка по корпусам: мест, занято, свободно, на ремонте. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> buildings() {
        Ctx c = new Ctx();
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        Map<String, Set<String>> purpose = new HashMap<>();
        for (Room r : c.rooms.values()) {
            Map<String, Object> m = out.computeIfAbsent(r.building, k -> {
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("code", k); x.put("camp", r.camp); x.put("guest", c.guestBuildings.contains(k));
                x.put("beds", 0); x.put("occupied", 0); x.put("free", 0); x.put("repair", 0); x.put("away", 0);
                x.put("rooms", 0); x.put("repairRooms", new ArrayList<String>()); x.put("femaleFloor", false);
                return x;
            });
            m.merge("rooms", 1, (a, b) -> (Integer) a + 1);
            if (r.femaleFloor) m.put("femaleFloor", true);
            if ("REPAIR".equals(r.status)) ((List<String>) m.get("repairRooms")).add(r.code);
            for (Bed b : c.bedsByRoom.getOrDefault(r.code, List.of())) {
                m.merge("beds", 1, (a, x) -> (Integer) a + 1);
                boolean occ = c.stayByBed.containsKey(b.code);
                if (occ) m.merge("occupied", 1, (a, x) -> (Integer) a + 1);
                if ("REPAIR".equals(r.status)) { if (!occ) m.merge("repair", 1, (a, x) -> (Integer) a + 1); }
                else if (!occ && b.ownerA == null && b.ownerB == null) m.merge("free", 1, (a, x) -> (Integer) a + 1);
                else if (!occ) m.merge("away", 1, (a, x) -> (Integer) a + 1);
                for (String tab : new String[]{b.ownerA, b.ownerB}) {
                    Employee e = tab == null ? null : c.emps.get(tab);
                    if (e != null && e.department != null) purpose.computeIfAbsent(r.building, k -> new TreeSet<>()).add(e.department);
                }
            }
        }
        for (Map<String, Object> m : out.values()) {
            String code = (String) m.get("code");
            m.put("departments", (Boolean) m.get("guest") ? List.of("Гости и подрядчики") : purpose.getOrDefault(code, Set.of()));
        }
        return new ArrayList<>(out.values());
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> rooms(String building) {
        Ctx c = new Ctx();
        return c.rooms.values().stream().filter(r -> r.building.equals(building))
                .sorted(Comparator.comparing((Room r) -> r.floor).thenComparing(r -> r.code))
                .map(c::roomView).collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public Map<String, Object> room(String code) {
        Ctx c = new Ctx();
        Room r = c.rooms.get(code);
        if (r == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Комната не найдена");
        return c.roomView(r);
    }

    /** Свободные места корпуса (или всех корпусов) для ручного выбора. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> freeBeds(String building) { return freeBeds(building, null); }

    /** Свободные места; если указан человек — по каждому месту сразу видно, какие правила оно нарушит. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> freeBeds(String building, String person) {
        Ctx c = new Ctx();
        Employee pe = person == null ? null : c.emps.get(person);
        Engine pengine = person == null ? null : new Engine(state.snapshot());
        if (pengine != null) pengine.today = state.today();
        String psex = person == null ? null : c.sexOf(pe != null ? "EMPLOYEE" : "GUEST", person);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Room r : c.rooms.values()) {
            if (building != null && !building.isBlank() && !r.building.equals(building)) continue;
            if ("REPAIR".equals(r.status)) continue;
            Map<String, Object> rv = c.roomView(r);
            for (Bed b : c.bedsByRoom.getOrDefault(r.code, List.of())) {
                if (c.stayByBed.containsKey(b.code) || b.ownerA != null || b.ownerB != null) continue;
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("bed", b.code); m.put("room", r.code); m.put("building", r.building); m.put("camp", r.camp);
                m.put("floor", r.floor); m.put("femaleFloor", r.femaleFloor); m.put("roomShift", rv.get("shift"));
                m.put("roomOccupied", rv.get("occupied"));
                if (pengine != null) {
                    m.put("blocked", pengine.hardCheck(person, psex, b.code));
                    m.put("violations", pe == null ? List.of()
                            : pengine.violationsFor("EMPLOYEE", pe.tab, pe.sex, pe.shift, pe.camp, pe.department, pe.category, b.code));
                }
                out.add(m);
            }
        }
        return out;
    }

    /** Варианты мест для человека: что предлагает система и какие правила при этом нарушаются. */
    @Transactional(readOnly = true)
    public Item suggest(String personId) {
        Ctx c = new Ctx();
        Engine engine = new Engine(state.snapshot());
        engine.today = state.today();
        return suggest(engine, c, personId, state.today(), null);
    }

    private Item suggest(Engine engine, Ctx c, String personId, LocalDate in, LocalDate out) {
        Employee e = c.emps.get(personId);
        Stay s = c.stayByPerson.get(personId);
        if (out == null && s != null) out = s.plannedOut;
        if (e != null) return engine.suggest("EMPLOYEE", e.tab, e.fio, e.sex, e.shift, e.camp, e.department, e.position, e.category, in, out);
        GuestBooking g = c.guests.get(personId);
        if (g != null) return engine.suggest("GUEST", g.id, g.fio, g.sex, null, null, g.org, null, null, in, out != null ? out : g.dateOut);
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Человек не найден: " + personId);
    }

    // ---------------------------------------------------------------- люди

    @Transactional(readOnly = true)
    public List<Map<String, Object>> people(String q, boolean onlyLiving) {
        Ctx c = new Ctx();
        String k = Norm.key(q);
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, Bed> ownBed = new HashMap<>();
        for (List<Bed> bs : c.bedsByRoom.values()) for (Bed b : bs) {
            if (b.ownerA != null) ownBed.put(b.ownerA, b);
            if (b.ownerB != null) ownBed.put(b.ownerB, b);
        }
        for (Employee e : c.emps.values()) {
            Stay s = c.stayByPerson.get(e.tab);
            if (onlyLiving && s == null) continue;
            if (!k.isEmpty() && !(e.tab.contains(k) || Norm.key(e.fio).contains(k) || Norm.key(e.department).contains(k)
                    || (s != null && Norm.key(s.bedCode).contains(k)))) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", e.tab); m.put("kind", "EMPLOYEE"); m.put("fio", e.fio); m.put("sex", e.sex);
            m.put("department", e.department); m.put("position", e.position); m.put("shift", e.shift); m.put("camp", e.camp);
            Bed ob = ownBed.get(e.tab);
            m.put("ownBed", ob == null ? null : ob.code);
            m.put("bed", s == null ? null : s.bedCode);
            m.put("plannedOut", s == null ? null : s.plannedOut);
            out.add(m);
        }
        for (GuestBooking g : c.guests.values()) {
            Stay s = c.stayByPerson.get(g.id);
            if (onlyLiving && s == null) continue;
            if (!k.isEmpty() && !(Norm.key(g.id).contains(k) || Norm.key(g.fio).contains(k) || Norm.key(g.org).contains(k))) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", g.id); m.put("kind", "GUEST"); m.put("fio", g.fio); m.put("sex", g.sex);
            m.put("department", g.org); m.put("position", g.purpose);
            m.put("bed", s == null ? null : s.bedCode);
            m.put("dateIn", g.dateIn); m.put("plannedOut", g.dateOut);
            out.add(m);
        }
        out.sort(Comparator.comparing(m -> String.valueOf(m.get("fio"))));
        return out.size() > 300 ? out.subList(0, 300) : out;
    }

    /** Карточка человека: данные, место, сменщик, соседи, история проживания, сообщения. */
    @Transactional(readOnly = true)
    public Map<String, Object> person(String id) {
        Map<String, Object> m = new LinkedHashMap<>();
        Employee e = state.employees.findById(id).orElse(null);
        GuestBooking g = e == null ? state.bookings.findById(id).orElse(null) : null;
        if (e == null && g == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Человек не найден: " + id);
        m.put("id", id);
        m.put("kind", e != null ? "EMPLOYEE" : "GUEST");
        m.put("employee", e);
        m.put("guest", g);
        Stay s = state.stays.findFirstByPersonIdAndActualOutIsNull(id).orElse(null);
        m.put("stay", s);
        m.put("today", state.today());
        if (e != null) {
            Bed own = null;
            for (Bed b : state.beds.findAll()) if (id.equals(b.ownerA) || id.equals(b.ownerB)) { own = b; break; }
            m.put("ownBed", own);
            String partnerTab = own != null ? (id.equals(own.ownerA) ? own.ownerB : own.ownerA) : e.partnerTab;
            if (partnerTab != null) {
                Employee p = state.employees.findById(partnerTab).orElse(null);
                Map<String, Object> pm = new LinkedHashMap<>();
                pm.put("tab", partnerTab); pm.put("fio", p == null ? null : p.fio);
                Stay ps = state.stays.findFirstByPersonIdAndActualOutIsNull(partnerTab).orElse(null);
                pm.put("here", ps != null);
                pm.put("plannedOut", ps == null ? null : ps.plannedOut);
                m.put("partner", pm);
            }
        }
        if (s != null) {
            Room room = state.rooms.findById(s.roomCode).orElse(null);
            m.put("room", room);
            List<Map<String, Object>> mates = new ArrayList<>();
            for (Stay o : state.stays.findByRoomCodeAndActualOutIsNull(s.roomCode)) {
                if (o.personId.equals(id)) continue;
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("id", o.personId); x.put("fio", o.fio); x.put("bed", o.bedCode); x.put("plannedOut", o.plannedOut);
                state.employees.findById(o.personId).ifPresent(em -> x.put("shift", em.shift));
                mates.add(x);
            }
            m.put("roommates", mates);
        }
        m.put("history", state.stays.findByPersonIdOrderByDateInDesc(id));
        m.put("notifications", state.notifications.findTop20ByPersonIdOrderByIdDesc(id));
        return m;
    }

    @Transactional(readOnly = true)
    public List<Stay> bedHistory(String bed) { return state.stays.findByBedCodeOrderByDateInDesc(bed); }

    // ---------------------------------------------------------------- изменения

    /** Ручное переселение жильца на другое место. */
    @Transactional
    public Map<String, Object> move(String personId, String bedCode, String actor) {
        Ctx c = new Ctx();
        Stay cur = c.stayByPerson.get(personId);
        if (cur == null) throw new ResponseStatusException(HttpStatus.CONFLICT, "Человек сейчас не проживает, переселять некого");
        if (cur.bedCode.equals(bedCode)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Человек уже живёт на этом месте");
        Map<String, Object> res = settle(c, personId, cur.kind, cur.fio, bedCode, cur.plannedOut, cur, actor, "Ручное переселение");
        return res;
    }

    /** Заселение человека, который сейчас не проживает (например, оставшегося без места после расселения). */
    @Transactional
    public Map<String, Object> place(String personId, String bedCode, LocalDate plannedOut, String actor) {
        Ctx c = new Ctx();
        if (c.stayByPerson.containsKey(personId)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Человек уже проживает, используйте переселение");
        Employee e = c.emps.get(personId);
        GuestBooking g = c.guests.get(personId);
        if (e == null && g == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Человек не найден: " + personId);
        LocalDate out = plannedOut != null ? plannedOut : g != null ? g.dateOut : state.today().plusDays(state.rotationDays());
        return settle(c, personId, e != null ? "EMPLOYEE" : "GUEST", e != null ? e.fio : g.fio, bedCode, out, null, actor, "Ручное заселение");
    }

    private Map<String, Object> settle(Ctx c, String personId, String kind, String fio, String bedCode, LocalDate plannedOut,
                                      Stay current, String actor, String action) {
        Engine engine = new Engine(state.snapshot());
        engine.today = state.today();
        String sex = c.sexOf(kind, personId);
        String err = engine.hardCheck(personId, sex, bedCode);
        if (err != null) throw new ResponseStatusException(HttpStatus.CONFLICT, "Место " + bedCode + " выбрать нельзя: " + err);
        Employee e = c.emps.get(personId);
        List<String> violations = e == null ? List.of()
                : engine.violationsFor("EMPLOYEE", e.tab, e.sex, e.shift, e.camp, e.department, e.category, bedCode);
        Bed bed = state.beds.findById(bedCode).orElseThrow();
        LocalDate today = state.today();

        String from = null;
        if (current != null) {
            from = current.bedCode;
            current.actualOut = today;
            state.stays.save(current);
        }
        Stay s = new Stay();
        s.bedCode = bed.code; s.roomCode = bed.roomCode; s.building = bed.building; s.camp = bed.camp;
        s.kind = kind; s.personId = personId; s.fio = fio; s.dateIn = today; s.plannedOut = plannedOut;
        s.note = action + (violations.isEmpty() ? "" : ". Отступления от правил: " + String.join("; ", violations));
        state.stays.save(s);

        // Закрепление места: кровать делят сменщики, поэтому вместе с человеком переезжает и закрепление пары.
        boolean guestBuilding = c.guestBuildings.contains(bed.building);
        String partner = null;
        if (e != null && !guestBuilding && bed.ownerA == null && bed.ownerB == null) {
            Bed old = null;
            for (List<Bed> bs : c.bedsByRoom.values()) for (Bed b : bs) if (personId.equals(b.ownerA) || personId.equals(b.ownerB)) old = b;
            if (old != null && !old.code.equals(bed.code)) {
                Bed oldDb = state.beds.findById(old.code).orElseThrow();
                partner = personId.equals(oldDb.ownerA) ? oldDb.ownerB : oldDb.ownerA;
                Employee pe = partner == null ? null : c.emps.get(partner);
                Stay onOld = c.stayByBed.get(oldDb.code);
                if (partner != null && onOld != null && partner.equals(onOld.personId)) {
                    // Сменщик прямо сейчас живёт на общем месте: закрепление из-под него не забираем.
                    // Человек на новом месте живёт временно, закреплённое место пары остаётся прежним.
                    partner = null;
                } else if (pe == null || (Objects.equals(pe.sex, e.sex) && Objects.equals(pe.shift, e.shift))) {
                    // Сменщик переезжает вместе с человеком, только если новое место подходит и ему: тот же пол и та же смена.
                    bed.ownerA = oldDb.ownerA; bed.ownerB = oldDb.ownerB;
                    oldDb.ownerA = null; oldDb.ownerB = null;
                } else {
                    bed.ownerA = personId;
                    if (personId.equals(oldDb.ownerA)) oldDb.ownerA = null; else oldDb.ownerB = null;
                    partner = null;
                }
                state.beds.save(oldDb);
            } else if (old == null) {
                bed.ownerA = personId;
            }
            state.beds.save(bed);
        }

        String text = from != null ? "Вы переселены с места " + from + " на место " + bed.code + " с " + Norm.ruDate(today) + "."
                : "Вам назначено место " + bed.code + " с " + Norm.ruDate(today) + ".";
        state.notify(personId, text);
        if (partner != null) state.notify(partner, "Ваше закреплённое место изменено: теперь " + bed.code + ".");
        state.log(actor, action, fio + " (" + personId + "): " + (from != null ? from + " → " : "") + bed.code
                + (violations.isEmpty() ? "" : ". Отступления от правил: " + String.join("; ", violations)));

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("ok", true); res.put("bed", bed.code); res.put("from", from); res.put("violations", violations);
        return res;
    }

    @Transactional
    public Map<String, Object> checkout(String personId, String actor) {
        Stay s = state.stays.findFirstByPersonIdAndActualOutIsNull(personId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Человек сейчас не проживает"));
        s.actualOut = state.today();
        state.stays.save(s);
        int cancelled = state.cancelSportFrom(personId, state.today());
        state.log(actor, "Выселение", s.fio + " (" + personId + ") освободил место " + s.bedCode
                + (cancelled > 0 ? ". Снято записей на спорт: " + cancelled : ""));
        return Map.of("ok", true, "bed", s.bedCode);
    }

    /**
     * Закрытие комнаты на ремонт (или возврат в работу).
     * При закрытии система сама подбирает новые места жильцам и их сменщикам по правилам.
     * apply == false — только показать, что произойдёт.
     */
    @Transactional
    public Map<String, Object> repair(String roomCode, boolean repair, boolean apply, String actor) {
        Room room = state.rooms.findById(roomCode).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Комната не найдена"));
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("room", roomCode); res.put("repair", repair); res.put("applied", apply);
        if (!repair) {
            if (apply) {
                room.status = "WORKING";
                state.rooms.save(room);
                state.log(actor, "Комната возвращена в работу", roomCode);
            }
            res.put("moves", List.of());
            return res;
        }

        Ctx c = new Ctx();
        Snapshot snap = state.snapshot();
        snap.rooms.get(roomCode).repair = true;
        Engine engine = new Engine(snap);
        engine.today = state.today();
        LocalDate today = state.today();
        List<Map<String, Object>> moves = new ArrayList<>();
        int moved = 0, left = 0;

        for (Bed b : c.bedsByRoom.getOrDefault(roomCode, List.of())) {
            Stay s = c.stayByBed.get(b.code);
            List<String> owners = new ArrayList<>();
            if (b.ownerA != null) owners.add(b.ownerA);
            if (b.ownerB != null) owners.add(b.ownerB);
            if (s == null && owners.isEmpty()) continue;

            // По кому подбираем место: по тому, кто сейчас живёт, иначе по первому из закреплённых.
            String lead = s != null ? s.personId : owners.get(0);
            Item sug = suggest(engine, c, lead, today, s != null ? s.plannedOut : null);
            Option pick = sug.options.stream().filter(o -> o.violations.isEmpty()).findFirst().orElse(null);

            Map<String, Object> mv = new LinkedHashMap<>();
            mv.put("fromBed", b.code);
            List<Map<String, Object>> people = new ArrayList<>();
            Set<String> ids = new LinkedHashSet<>(owners);
            if (s != null) ids.add(s.personId);
            for (String id : ids) {
                Map<String, Object> pm = new LinkedHashMap<>();
                Employee e = c.emps.get(id);
                GuestBooking g = c.guests.get(id);
                pm.put("id", id); pm.put("fio", e != null ? e.fio : g != null ? g.fio : null);
                pm.put("here", s != null && id.equals(s.personId));
                people.add(pm);
            }
            mv.put("people", people);
            mv.put("toBed", pick == null ? null : pick.bed);
            mv.put("note", pick == null ? "По правилам свободных мест нет" : pick.note);
            mv.put("options", sug.options);
            mv.put("hints", sug.hints);
            moves.add(mv);

            if (pick == null) { left += ids.size(); continue; }
            moved += ids.size();
            Employee le = c.emps.get(lead);
            engine.take(pick.bed, lead, le != null ? le.fio : null, le != null ? "EMPLOYEE" : "GUEST",
                    c.sexOf(le != null ? "EMPLOYEE" : "GUEST", lead), le != null ? le.shift : null, s != null ? s.plannedOut : null);

            if (apply) {
                Bed nb = state.beds.findById(pick.bed).orElseThrow();
                if (!owners.isEmpty() && !c.guestBuildings.contains(nb.building)) {
                    Bed ob = state.beds.findById(b.code).orElseThrow();
                    nb.ownerA = ob.ownerA; nb.ownerB = ob.ownerB;
                    ob.ownerA = null; ob.ownerB = null;
                    state.beds.save(ob); state.beds.save(nb);
                }
                if (s != null) {
                    s.actualOut = today;
                    state.stays.save(s);
                    Stay ns = new Stay();
                    ns.bedCode = nb.code; ns.roomCode = nb.roomCode; ns.building = nb.building; ns.camp = nb.camp;
                    ns.kind = s.kind; ns.personId = s.personId; ns.fio = s.fio; ns.dateIn = today; ns.plannedOut = s.plannedOut;
                    ns.note = "Переселение: комната " + roomCode + " закрыта на ремонт";
                    state.stays.save(ns);
                }
                for (String id : ids) {
                    boolean here = s != null && id.equals(s.personId);
                    state.notify(id, "Комната " + roomCode + " закрыта на ремонт. " + (here ? "Вы переселены на место " : "Ваше закреплённое место теперь ") + nb.code + ".");
                }
            }
        }

        if (apply) {
            room.status = "REPAIR";
            state.rooms.save(room);
            state.log(actor, "Комната закрыта на ремонт", roomCode + ": переселено " + moved + ", осталось без места " + left);
        }
        res.put("moves", moves); res.put("moved", moved); res.put("left", left);
        return res;
    }
}
