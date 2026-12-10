package kg.altyn.camp.engine;

import kg.altyn.camp.engine.Model.*;

import java.time.LocalDate;
import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import static kg.altyn.camp.engine.Norm.*;

/**
 * Движок расселения. Получает состояние лагерей и список на вахту, возвращает план:
 * кому какое место и почему. Ничего не меняет в базе и не селит наугад:
 * если правила не дают однозначного ответа, человек уходит коменданту со списком вариантов.
 *
 * Правила (Приложение 2 кейса):
 *  1. человек живёт в лагере, где работает;
 *  2. дневная и ночная смены живут в разных комнатах;
 *  3. два сменщика делят одну кровать;
 *  4. женщины живут на женском этаже, мужчины и женщины в одной комнате не живут;
 *  5. комнату на ремонте не занимать;
 *  6. если мест не хватает — показать, кому не хватило.
 */
public final class Engine {

    public static final String V_CAMP = "Лагерь проживания отличается от лагеря работы";
    public static final String V_SHIFT = "В комнате живёт другая смена";
    public static final String V_BUILDING = "Корпус не по назначению";
    public static final String V_RESERVE = "Гостевой корпус (резерв)";

    /** Правила, которые комендант может отключить для одного расселения. Раздельное проживание и закреплённые места не отключаются. */
    public static final Map<String, String> SOFT_RULES = new LinkedHashMap<>();
    static {
        SOFT_RULES.put("SHIFT", "одна смена в комнате");
        SOFT_RULES.put("BUILDING", "корпус по подразделению");
        SOFT_RULES.put("DEPARTMENT", "своё подразделение в комнате");
    }
    private final Set<String> relaxed = new HashSet<>();

    private final Snapshot snap;
    private final Map<String, RoomS> rooms;
    private final Map<String, BedS> beds = new LinkedHashMap<>();
    private final Map<String, List<BedS>> bedsByRoom = new LinkedHashMap<>();
    private final Map<String, Occ> occ = new HashMap<>();
    private final Map<String, String> bedByPerson = new HashMap<>();
    private final Map<String, Emp> emps;
    private final Set<String> reserved = new HashSet<>();
    private final Set<String> guestBuildings;
    private final Map<String, String> categoryByPosition = new HashMap<>();
    private final Map<String, Map<String, Integer>> buildingStats = new HashMap<>();
    private final Set<String> camps = new LinkedHashSet<>();

    /** Данные о человеке, нужные для подбора места. */
    private static final class P {
        String id, fio, kind, sex, shift, camp, department, position, category;
        LocalDate in, out;
        boolean hasOwnBed;
    }

    /** Дата, от которой считаются будущие брони. */
    public LocalDate today;

    public Engine(Snapshot snapshot) {
        this.snap = snapshot;
        this.rooms = snapshot.rooms;
        this.emps = new HashMap<>(snapshot.employees);
        this.guestBuildings = new HashSet<>(snapshot.guestBuildings);
        if (snapshot.relaxed != null) for (String x : snapshot.relaxed) if (SOFT_RULES.containsKey(x)) relaxed.add(x);
        for (RoomS r : rooms.values()) camps.add(r.camp);
        for (BedS b : snapshot.beds) {
            BedS c = new BedS();
            c.code = b.code; c.room = b.room; c.ownerA = b.ownerA; c.ownerB = b.ownerB;
            beds.put(c.code, c);
            bedsByRoom.computeIfAbsent(c.room, k -> new ArrayList<>()).add(c);
        }
        for (Occ o : snapshot.occupants) { occ.put(o.bed, o); bedByPerson.put(o.personId, o.bed); }
        learn();
    }

    // ---------------------------------------------------------------------
    // Обучение на справочнике: какая должность к какой категории относится
    // и в каком корпусе живут сотрудники подразделения.
    // ---------------------------------------------------------------------

    private void learn() {
        for (Emp e : emps.values()) {
            if (e.position != null && e.category != null) categoryByPosition.putIfAbsent(key(e.position), e.category);
        }
        for (BedS b : beds.values()) {
            RoomS r = rooms.get(b.room);
            if (r == null || r.femaleFloor) continue;
            for (String tab : new String[]{b.ownerA, b.ownerB}) {
                Emp e = tab == null ? null : emps.get(tab);
                if (e == null || !M.equals(e.sex)) continue;
                for (String k : statKeys(e.camp, e.department, e.category, e.shift)) {
                    buildingStats.computeIfAbsent(k, x -> new HashMap<>()).merge(r.building, 1, Integer::sum);
                }
            }
        }
    }

    private static List<String> statKeys(String camp, String dept, String category, String shift) {
        String base = key(camp) + "|" + key(dept);
        return List.of(base + "|" + key(category) + "|" + shift, base + "|" + key(category), base);
    }

    /** Категория по должности: из справочника, иначе по ключевым словам. */
    String categoryFor(String position) {
        String known = categoryByPosition.get(key(position));
        if (known != null) return known;
        String k = key(position);
        for (String w : List.of("инженер", "начальник", "мастер", "маркшейдер", "механик", "геолог", "технолог",
                "руководитель", "директор", "главный", "фельдшер", "медсестра", "врач", "специалист")) {
            if (k.contains(w)) return "ИТР";
        }
        return "Рабочий";
    }

    /** Корпус для сотрудника: там же, где живёт большинство коллег с тем же подразделением, категорией и сменой. */
    String buildingFor(String camp, String dept, String category, String shift) {
        for (String k : statKeys(camp, dept, category, shift)) {
            Map<String, Integer> st = buildingStats.get(k);
            if (st == null || st.isEmpty()) continue;
            int total = st.values().stream().mapToInt(Integer::intValue).sum();
            Map.Entry<String, Integer> best = st.entrySet().stream()
                    .max(Map.Entry.<String, Integer>comparingByValue().thenComparing(Map.Entry.comparingByKey())).get();
            if (best.getValue() * 10 >= total * 6) return best.getKey();
        }
        return null;
    }

    // ---------------------------------------------------------------------
    // Состояние комнаты
    // ---------------------------------------------------------------------

    private Set<String> roomShifts(String room) {
        Set<String> out = new HashSet<>();
        for (BedS b : bedsByRoom.getOrDefault(room, List.of())) {
            for (String tab : new String[]{b.ownerA, b.ownerB}) {
                Emp e = tab == null ? null : emps.get(tab);
                if (e != null && e.shift != null) out.add(e.shift);
            }
            Occ o = occ.get(b.code);
            if (o != null && o.shift != null) out.add(o.shift);
        }
        return out;
    }

    private Set<String> roomSexes(String room) {
        Set<String> out = new HashSet<>();
        for (BedS b : bedsByRoom.getOrDefault(room, List.of())) {
            for (String tab : new String[]{b.ownerA, b.ownerB}) {
                Emp e = tab == null ? null : emps.get(tab);
                if (e != null && e.sex != null) out.add(e.sex);
            }
            Occ o = occ.get(b.code);
            if (o != null && o.sex != null) out.add(o.sex);
        }
        return out;
    }

    private boolean sameDepartment(String room, String department) {
        if (department == null) return false;
        for (BedS b : bedsByRoom.getOrDefault(room, List.of())) {
            Occ o = occ.get(b.code);
            Emp e = o == null ? null : emps.get(o.personId);
            if (e != null && department.equals(e.department)) return true;
        }
        return false;
    }

    /**
     * Хватит ли гостевого корпуса на брони, если занять в нём ещё одно место.
     * Возвращает пояснение, когда гостям мест не хватит, иначе null.
     */
    private String reserveRisk() {
        int capacity = 0, staff = 0;
        List<Occ> guestsNow = new ArrayList<>();
        for (BedS b : beds.values()) {
            RoomS r = rooms.get(b.room);
            if (r == null || r.repair || !guestBuildings.contains(r.building)) continue;
            capacity++;
            Occ o = occ.get(b.code);
            if (o == null) continue;
            if ("GUEST".equals(o.kind)) guestsNow.add(o); else staff++;
        }
        Set<String> seen = new HashSet<>(snap.guestsSeen);
        for (Occ o : guestsNow) seen.add(o.personId);
        LocalDate from = today;
        int worst = 0; LocalDate worstDay = null;
        for (Booking start : snap.bookings) {
            LocalDate d = start.dateIn;
            if (d == null || seen.contains(start.id) || (from != null && d.isBefore(from))) continue;
            int need = 0;
            for (Booking b : snap.bookings)
                if (!seen.contains(b.id) && b.dateIn != null && b.dateOut != null && !b.dateIn.isAfter(d) && b.dateOut.isAfter(d)
                        && (from == null || !b.dateIn.isBefore(from))) need++;
            for (Occ o : guestsNow) if (o.plannedOut == null || o.plannedOut.isAfter(d)) need++;
            if (need > worst) { worst = need; worstDay = d; }
        }
        int left = capacity - staff - 1;
        if (worstDay == null || worst <= left) return null;
        return "по броням " + Norm.ruDate(worstDay) + " нужно мест: " + worst + ", останется " + Math.max(left, 0);
    }

    private int roomFilled(String room) {
        int n = 0;
        for (BedS b : bedsByRoom.getOrDefault(room, List.of())) if (b.owned() || occ.containsKey(b.code)) n++;
        return n;
    }

    private boolean bedFree(BedS b, String forPerson) {
        if (b.owned() && !b.ownedBy(forPerson)) return false;
        Occ o = occ.get(b.code);
        if (o != null && !o.personId.equals(forPerson)) return false;
        return !reserved.contains(b.code) || b.code.equals(reservedFor.get(forPerson));
    }

    private final Map<String, String> reservedFor = new HashMap<>();
    /** Кто выезжает в этом расселении: их места без сменщика можно отдать новичку той же смены. */
    private Set<String> leavingToday = Set.of();

    /**
     * Место, у которого только один хозяин, и он выезжает сегодня. Новичок той же смены становится его сменщиком:
     * они живут на одном месте по очереди, как все остальные пары.
     */
    private boolean pairable(BedS b, P p) {
        if (!"EMPLOYEE".equals(p.kind) || p.shift == null) return false;
        if ((b.ownerA == null) == (b.ownerB == null)) return false;
        String owner = b.ownerA != null ? b.ownerA : b.ownerB;
        if (owner.equals(p.id) || !leavingToday.contains(owner) || occ.containsKey(b.code)) return false;
        return !reserved.contains(b.code) || b.code.equals(reservedFor.get(p.id));
    }

    private boolean sexFits(RoomS r, String sex) {
        if (sex == null) return false;
        if (r.femaleFloor != F.equals(sex)) return false;
        Set<String> sx = roomSexes(r.code);
        return sx.isEmpty() || (sx.size() == 1 && sx.contains(sex));
    }

    private boolean shiftFits(RoomS r, String shift) {
        if (shift == null) return true;
        Set<String> sh = roomShifts(r.code);
        return sh.isEmpty() || (sh.size() == 1 && sh.contains(shift));
    }

    /**
     * Свободные места, подходящие человеку, в порядке предпочтения:
     * сначала места без сменщика, чей хозяин сегодня выезжает, затем комнаты, где уже живут люди его смены
     * (чем полнее, тем раньше), затем пустые комнаты.
     */
    private List<BedS> candidates(P p, Predicate<RoomS> scope, boolean strictShift) {
        record Ranked(BedS bed, int group, int other, int filled, int floor) {}
        List<Ranked> out = new ArrayList<>();
        for (RoomS r : rooms.values()) {
            if (r.repair || !scope.test(r) || !sexFits(r, p.sex)) continue;
            boolean shiftOk = shiftFits(r, p.shift);
            if (strictShift && !shiftOk) continue;
            int filled = roomFilled(r.code);
            // При равных условиях — комната, где живут люди того же подразделения.
            int other = relaxed.contains("DEPARTMENT") || sameDepartment(r.code, p.department) ? 0 : 1;
            int group;
            if (p.shift == null) group = roomShifts(r.code).isEmpty() ? 0 : 2;       // гости: сначала комнаты без вахтовиков
            else group = !shiftOk ? 3 : filled > 0 ? 0 : 1;
            for (BedS b : bedsByRoom.getOrDefault(r.code, List.of())) {
                if (!b.owned() && bedFree(b, p.id)) out.add(new Ranked(b, group, other, filled, r.floor));
                else if (shiftOk && pairable(b, p)) out.add(new Ranked(b, -1, other, filled, r.floor));
            }
        }
        out.sort(Comparator.comparingInt(Ranked::group).thenComparingInt(Ranked::other).thenComparing(Comparator.comparingInt(Ranked::filled).reversed())
                .thenComparingInt(Ranked::floor).thenComparing(x -> x.bed().code));
        return out.stream().map(Ranked::bed).collect(Collectors.toList());
    }

    private BedS ownBed(String tab) {
        for (BedS b : beds.values()) if (b.ownedBy(tab)) return b;
        return null;
    }

    // ---------------------------------------------------------------------
    // Расчёт плана
    // ---------------------------------------------------------------------

    public Plan plan(ParsedList list, Map<String, Model.Override> overrides) {
        if (overrides == null) overrides = Map.of();
        Plan plan = new Plan();
        plan.date = list.date;
        if (today == null) today = list.date;
        plan.issues.addAll(list.issues);

        // Места, выбранные вручную, резервируются заранее, чтобы автоматика их не заняла.
        for (Map.Entry<String, Model.Override> e : overrides.entrySet()) {
            if (e.getValue() != null && e.getValue().bed != null) {
                reserved.add(e.getValue().bed);
                reservedFor.put(e.getKey(), e.getValue().bed);
            }
        }

        Set<String> leaving = new HashSet<>();
        for (Row r : list.departures) if (r.tab != null) leaving.add(r.tab);
        leavingToday = leaving;

        // 1. Выезд: освобождаем места уезжающих сотрудников.
        for (Row r : list.departures) {
            Departure d = new Departure();
            d.key = r.tab; d.kind = "EMPLOYEE"; d.fio = r.fio;
            String bed = bedByPerson.remove(r.tab);
            if (bed != null) {
                occ.remove(bed);
                d.bed = bed; d.found = true;
            } else {
                d.found = false;
                d.note = "По данным системы сейчас не проживает";
                plan.issues.add(new Issue("WARN", r.sheet, r.rowNo, "Таб. № " + r.tab + " (" + nvl(r.fio) + ") в листе «Выезд», но по данным системы сейчас не проживает"));
            }
            plan.departures.add(d);
        }
        // Гости с истёкшей бронью.
        for (Occ o : new ArrayList<>(occ.values())) {
            if ("GUEST".equals(o.kind) && o.plannedOut != null && !o.plannedOut.isAfter(list.date)) {
                occ.remove(o.bed); bedByPerson.remove(o.personId);
                Departure d = new Departure();
                d.key = o.personId; d.kind = "GUEST"; d.fio = o.fio; d.bed = o.bed; d.found = true;
                d.note = "Бронь закончилась " + ruDate(o.plannedOut);
                plan.departures.add(d);
            }
        }

        // 2. Заезд сотрудников. Сначала те, у кого есть закреплённое место, затем остальные.
        List<Object[]> later = new ArrayList<>();
        Map<String, P> people = new HashMap<>();
        for (Row r : list.arrivals) {
            Emp e = emps.get(r.tab);
            Item it = baseItem(r, e, list.date);
            plan.items.add(it);
            P p = person(it);
            people.put(it.key, p);

            String already = bedByPerson.get(r.tab);
            if (already != null) {
                it.status = "SKIPPED"; it.bed = already; it.room = beds.get(already).room;
                it.reason = "Уже проживает на месте " + already;
                plan.issues.add(new Issue("WARN", r.sheet, r.rowNo, "Таб. № " + r.tab + " (" + nvl(r.fio) + ") уже проживает на месте " + already + ", строка пропущена"));
                continue;
            }
            if (tryOverride(it, p, overrides.get(it.key))) continue;

            BedS own = ownBed(r.tab);
            p.hasOwnBed = own != null;
            if (own == null) { later.add(new Object[]{it, p}); continue; }

            RoomS room = rooms.get(own.room);
            Occ holder = occ.get(own.code);
            if (room == null || room.repair) {
                it.status = "NEEDS_DECISION"; it.cause = "REPAIR";
                it.reason = "Закреплённое место " + own.code + " находится в комнате на ремонте";
            } else if (holder != null) {
                it.status = "NEEDS_DECISION"; it.cause = "OCCUPIED";
                it.reason = "Закреплённое место " + own.code + " занято: " + nvl(holder.fio) + " (" + holder.personId + ") не указан в листе «Выезд»";
            } else {
                String partner = tabEq(own.ownerA, r.tab) ? own.ownerB : own.ownerA;
                place(it, p, own, "FIXED", "Закреплённое место." + (partner == null ? "" :
                        " Сменщик " + partner + (leaving.contains(partner) ? " выезжает " + ruDateShort(list.date) : " сейчас дома")), false);
            }
        }
        for (Object[] x : later) placeByRules((Item) x[0], (P) x[1]);

        // 3. Гости: брони с заездом на дату расчёта (и пропущенные ранее), по дате брони.
        Set<String> seen = new HashSet<>(snap.guestsSeen);
        List<Booking> due = snap.bookings.stream()
                .filter(b -> b.dateIn != null && b.dateOut != null && !b.dateIn.isAfter(list.date) && b.dateOut.isAfter(list.date))
                .filter(b -> !seen.contains(b.id) && !bedByPerson.containsKey(b.id))
                .sorted(Comparator.comparing((Booking b) -> b.dateIn).thenComparing(b -> b.id))
                .collect(Collectors.toList());
        for (Booking b : due) {
            Item it = new Item();
            it.key = b.id; it.kind = "GUEST"; it.fio = b.fio; it.sex = b.sex; it.department = b.org;
            it.dateIn = list.date; it.dateOut = b.dateOut;
            plan.items.add(it);
            P p = person(it);
            people.put(it.key, p);
            if (tryOverride(it, p, overrides.get(it.key))) continue;
            placeGuest(it, p);
        }

        // 4. Для нерешённых случаев собираем варианты — по состоянию после всех назначений.
        for (Item it : plan.items) {
            if ("NEEDS_DECISION".equals(it.status) || "NO_PLACE".equals(it.status)) buildOptions(it, people.get(it.key));
        }

        plan.stats = stats(plan, list);
        plan.buildings = buildingsFree();
        return plan;
    }

    private Item baseItem(Row r, Emp e, LocalDate date) {
        Item it = new Item();
        it.key = r.tab; it.kind = "EMPLOYEE"; it.rowNo = r.rowNo;
        it.dateIn = r.dateIn != null ? r.dateIn : date;
        it.dateOut = r.dateOut != null ? r.dateOut : it.dateIn.plusDays(snap.rotationDays);
        if (e != null) {
            // Сотрудник есть в справочнике: справочник главнее, расхождения показываем коменданту.
            it.fio = e.fio; it.sex = e.sex; it.department = e.department; it.position = e.position;
            it.category = e.category; it.shift = e.shift; it.camp = e.camp;
            if (r.shift != null && !r.shift.equals(e.shift))
                it.warnings.add("В списке смена «" + ruShift(r.shift) + "», в справочнике «" + ruShift(e.shift) + "»");
            if (r.sex != null && !r.sex.equals(e.sex)) it.warnings.add("Пол в списке не совпадает со справочником");
            String camp = Norm.camp(r.campRaw, camps);
            if (r.campRaw != null && camp != null && !camp.equals(e.camp))
                it.warnings.add("В списке лагерь «" + camp + "», в справочнике «" + e.camp + "»");
            if (r.campRaw != null && camp == null)
                it.warnings.add("Лагерь «" + r.campRaw + "» из списка не распознан, взят из справочника: " + e.camp);
            if (r.fio != null && e.fio != null && !key(r.fio).equals(key(e.fio)))
                it.warnings.add("ФИО в списке («" + r.fio + "») не совпадает со справочником");
        } else {
            it.isNew = true;
            it.fio = r.fio; it.sex = r.sex; it.department = r.department; it.position = r.position;
            it.shift = r.shift; it.camp = Norm.camp(r.campRaw, camps);
            it.category = r.position == null ? null : categoryFor(r.position);
        }
        return it;
    }

    private P person(Item it) {
        P p = new P();
        p.id = it.key; p.fio = it.fio; p.kind = it.kind; p.sex = it.sex; p.shift = it.shift; p.camp = it.camp;
        p.department = it.department; p.position = it.position; p.category = it.category;
        p.in = it.dateIn; p.out = it.dateOut;
        return p;
    }

    /** Применяет ручное решение, если оно есть и физически выполнимо. */
    private boolean tryOverride(Item it, P p, Model.Override ov) {
        if (ov == null || ov.bed == null) return false;
        BedS b = beds.get(ov.bed);
        String err = hardCheck(p, b);
        if (err != null) {
            it.warnings.add("Выбранное место " + ov.bed + " недоступно: " + err);
            reserved.remove(ov.bed);
            return false;
        }
        List<String> v = violations(p, b);
        boolean own = b.ownedBy(p.id);
        boolean ownership = "EMPLOYEE".equals(p.kind) && !own && ownBed(p.id) == null && !guestBuildings.contains(rooms.get(b.room).building);
        String src = ov.source == null ? "MANUAL" : ov.source;
        String why = ov.comment != null ? ov.comment : ("AI".equals(src) ? "Предложено ИИ" : "Место выбрано комендантом");
        place(it, p, b, src, why, ownership);
        it.warnings.addAll(v);
        return true;
    }

    /** Физические запреты, которые нельзя обойти даже вручную. Возвращает причину или null. */
    public String hardCheck(String personId, String sex, String bedCode) {
        P p = new P(); p.id = personId; p.sex = sex;
        return hardCheck(p, beds.get(bedCode));
    }

    private String hardCheck(P p, BedS b) {
        if (b == null) return "такого места нет";
        RoomS r = rooms.get(b.room);
        if (r == null) return "комната не найдена";
        if (r.repair) return "комната на ремонте";
        Occ o = occ.get(b.code);
        if (o != null && !o.personId.equals(p.id)) return "место занято (" + nvl(o.fio) + ")";
        if (b.owned() && !b.ownedBy(p.id)) return "место закреплено за другими сотрудниками";
        if (p.sex != null) {
            if (r.femaleFloor && !F.equals(p.sex)) return "женский этаж";
            if (!r.femaleFloor && F.equals(p.sex)) return "женщины живут только на женском этаже";
            Set<String> sx = roomSexes(r.code);
            if (!sx.isEmpty() && !(sx.size() == 1 && sx.contains(p.sex))) return "в комнате живут люди другого пола";
        }
        return null;
    }

    /** Какие правила нарушает размещение человека на этом месте (для ручных решений и вариантов). */
    private List<String> violations(P p, BedS b) {
        List<String> v = new ArrayList<>();
        RoomS r = rooms.get(b.room);
        if (b.ownedBy(p.id)) return v;
        if ("EMPLOYEE".equals(p.kind)) {
            if (p.camp != null && !p.camp.equals(r.camp)) v.add(V_CAMP);
            if (!shiftFits(r, p.shift)) v.add(V_SHIFT);
            if (guestBuildings.contains(r.building)) {
                String risk = reserveRisk();
                v.add(risk == null ? V_RESERVE : V_RESERVE + ": гостям не хватит мест — " + risk);
            }
            else if (!F.equals(p.sex)) {
                String target = buildingFor(p.camp, p.department, p.category, p.shift);
                if (target != null && !target.equals(r.building)) v.add(V_BUILDING + " (по правилам " + target + ")");
            }
        }
        return v;
    }

    private void place(Item it, P p, BedS b, String source, String reason, boolean ownership) {
        RoomS r = rooms.get(b.room);
        it.status = "PLACED"; it.source = source; it.bed = b.code; it.room = b.room; it.building = r.building;
        it.reason = reason; it.cause = null; it.takesOwnership = ownership;
        Occ o = new Occ();
        o.bed = b.code; o.personId = p.id; o.fio = p.fio; o.kind = p.kind; o.sex = p.sex; o.shift = p.shift; o.plannedOut = p.out;
        occ.put(b.code, o);
        bedByPerson.put(p.id, b.code);
        if (ownership) {
            if (b.ownerA == null) b.ownerA = p.id; else if (b.ownerB == null) b.ownerB = p.id;
            Emp e = new Emp();
            e.tab = p.id; e.fio = p.fio; e.sex = p.sex; e.shift = p.shift; e.camp = p.camp;
            e.department = p.department; e.position = p.position; e.category = p.category;
            emps.putIfAbsent(p.id, e);
        }
    }

    /** Подбор места по правилам для сотрудника без закреплённого места (новичок). */
    private void placeByRules(Item it, P p) {
        List<String> missing = new ArrayList<>();
        if (p.sex == null) missing.add("пол");
        if (p.shift == null) missing.add("смена");
        if (p.camp == null) missing.add("лагерь");
        if (!missing.isEmpty()) {
            it.status = "NEEDS_DECISION"; it.cause = "NO_DATA";
            it.reason = "Недостаточно данных для подбора места. В списке не указано: " + String.join(", ", missing);
            return;
        }
        String intro = it.isNew ? "Новый сотрудник. " : "Закреплённого места нет. ";

        if (F.equals(p.sex)) {
            boolean campHasFemaleFloor = rooms.values().stream().anyMatch(r -> r.femaleFloor && r.camp.equals(p.camp));
            if (!campHasFemaleFloor) {
                it.status = "NEEDS_DECISION"; it.cause = "CAMP_CONFLICT";
                it.reason = "Правила противоречат друг другу: место работы — " + p.camp + ", а женского этажа в этом лагере нет";
                return;
            }
            List<BedS> c = candidates(p, r -> r.femaleFloor && r.camp.equals(p.camp), true);
            List<String> off = new ArrayList<>();
            if (c.isEmpty() && relaxed.contains("SHIFT")) { c = candidates(p, r -> r.femaleFloor && r.camp.equals(p.camp), false); if (!c.isEmpty()) off.add("SHIFT"); }
            if (c.isEmpty()) {
                it.status = "NO_PLACE"; it.cause = "FULL";
                it.reason = "На женском этаже нет свободных мест " + ruShiftGen(p.shift) + " смены";
                return;
            }
            BedS b = c.get(0);
            if (off.isEmpty()) place(it, p, b, "RULES", intro + "Женский этаж " + rooms.get(b.room).building + ". " + bedNote(b, p.shift), true);
            else placeRelaxed(it, p, b, intro + "Женский этаж " + rooms.get(b.room).building + ": мест " + ruShiftGen(p.shift) + " смены нет", off);
            return;
        }

        String building = buildingFor(p.camp, p.department, p.category, p.shift);
        // --- правила, которые комендант отключил для этого расселения: сначала другой корпус (смены не смешиваются), потом комната другой смены
        if (!relaxed.isEmpty() && (building == null ? relaxed.contains("BUILDING") : candidates(p, r -> r.building.equals(building), true).isEmpty())) {
            Predicate<RoomS> camp = r -> r.camp.equals(p.camp) && !guestBuildings.contains(r.building) && !r.femaleFloor;
            List<BedS> c = List.of();
            List<String> off = new ArrayList<>();
            if (relaxed.contains("BUILDING")) { c = candidates(p, camp, true); if (!c.isEmpty()) off.add("BUILDING"); }
            if (c.isEmpty() && relaxed.contains("SHIFT") && building != null) { c = candidates(p, r -> r.building.equals(building), false); if (!c.isEmpty()) off.add("SHIFT"); }
            if (c.isEmpty() && relaxed.contains("SHIFT") && relaxed.contains("BUILDING")) { c = candidates(p, camp, false); if (!c.isEmpty()) { off.add("BUILDING"); off.add("SHIFT"); } }
            if (!c.isEmpty()) {
                placeRelaxed(it, p, c.get(0), intro + nvl(p.department) + ": " + (building == null ? "корпус по справочнику не определён"
                        : "в корпусе " + building + " нет свободных мест " + ruShiftGen(p.shift) + " смены"), off);
                return;
            }
        }
        if (building == null) {
            it.status = "NEEDS_DECISION"; it.cause = "UNKNOWN_DEPARTMENT";
            it.reason = "Подразделение «" + nvl(p.department) + "» не встречается в справочнике для лагеря «" + p.camp + "»: корпус определить нельзя";
            return;
        }
        String roomNoteBefore = null;
        List<BedS> c = candidates(p, r -> r.building.equals(building), true);
        if (c.isEmpty()) {
            it.status = "NO_PLACE"; it.cause = "FULL";
            it.reason = "В корпусе " + building + " нет свободных мест " + ruShiftGen(p.shift) + " смены";
            return;
        }
        BedS b = c.get(0);
        roomNoteBefore = bedNote(b, p.shift);
        place(it, p, b, "RULES", intro + nvl(p.department) + ", " + nvl(p.category).toLowerCase(Locale.ROOT)
                + ": корпус " + building + ". " + roomNoteBefore, true);
    }

    /** Место найдено только потому, что комендант отключил правило: это видно в объяснении и в отметке «Проверить». */
    private void placeRelaxed(Item it, P p, BedS b, String before, List<String> off) {
        List<String> names = new ArrayList<>();
        for (String x : off) names.add("«" + SOFT_RULES.get(x) + "»");
        List<String> v = violations(p, b);
        place(it, p, b, "RULES", before + ". Комендант отключил " + (names.size() == 1 ? "правило " : "правила ") + String.join(" и ", names)
                + ", поэтому взято место " + b.code + " в корпусе " + rooms.get(b.room).building, true);
        it.relaxed.addAll(off);
        it.warnings.add("Место вне обычных правил по решению коменданта" + (v.isEmpty() ? "" : ": " + String.join("; ", v).toLowerCase(Locale.ROOT)));
    }

    private String bedNote(BedS b, String shift) {
        if (!b.owned()) return roomNote(b.room, shift);
        String owner = b.ownerA != null ? b.ownerA : b.ownerB;
        Emp e = emps.get(owner);
        return "Место без сменщика: " + (e != null && e.fio != null ? e.fio + " (" + owner + ")" : owner)
                + " выезжает сегодня, новый сотрудник становится его сменщиком";
    }

    private String roomNote(String room, String shift) {
        return roomFilled(room) == 0
                ? "В заселённых комнатах " + ruShiftGen(shift) + " смены мест нет, взята пустая комната, ей назначена " + ruShiftNom(shift) + " смена"
                : "Комната " + ruShiftGen(shift) + " смены со свободным местом";
    }

    private void placeGuest(Item it, P p) {
        if (p.sex == null) {
            it.status = "NEEDS_DECISION"; it.cause = "NO_DATA";
            it.reason = "В брони не указан пол гостя";
            return;
        }
        Set<String> guestCamps = rooms.values().stream().filter(r -> guestBuildings.contains(r.building)).map(r -> r.camp).collect(Collectors.toSet());
        if (F.equals(p.sex)) {
            List<BedS> c = candidates(p, r -> r.femaleFloor && (guestCamps.isEmpty() || guestCamps.contains(r.camp)), true);
            if (c.isEmpty()) {
                it.status = "NO_PLACE"; it.cause = "FULL";
                it.reason = "На женском этаже нет свободных мест для гостьи";
                return;
            }
            BedS b = c.get(0);
            place(it, p, b, "RULES", "Гостья по брони " + p.id + ": женский этаж " + rooms.get(b.room).building, false);
            return;
        }
        List<BedS> c = candidates(p, r -> guestBuildings.contains(r.building), true);
        if (c.isEmpty()) {
            it.status = "NO_PLACE"; it.cause = "FULL";
            it.reason = "В гостевом корпусе нет свободных мест";
            return;
        }
        BedS b = c.get(0);
        place(it, p, b, "RULES", "Гость по брони " + p.id + ": гостевой корпус " + rooms.get(b.room).building, false);
    }

    // ---------------------------------------------------------------------
    // Варианты для коменданта
    // ---------------------------------------------------------------------

    private void buildOptions(Item it, P p) {
        if (p == null || p.sex == null) return;
        Set<String> usedRooms = new HashSet<>();
        boolean employee = "EMPLOYEE".equals(p.kind);
        String target = employee && M.equals(p.sex) && p.camp != null ? buildingFor(p.camp, p.department, p.category, p.shift) : null;

        // а) места строго по правилам (актуально, когда закреплённое место занято или на ремонте)
        if (employee && p.camp != null) {
            Predicate<RoomS> scope = F.equals(p.sex)
                    ? r -> r.femaleFloor && r.camp.equals(p.camp)
                    : r -> target != null && r.building.equals(target);
            addOptions(it, p, candidates(p, scope, true), usedRooms, 2, "По правилам");
        }
        // б) женщина, в лагере работы которой нет женского этажа
        if (employee && F.equals(p.sex)) {
            addOptions(it, p, candidates(p, r -> r.femaleFloor, true), usedRooms, 2, "Женский этаж");
        }
        // в) резерв в гостевом корпусе
        if (employee && M.equals(p.sex) && it.options.size() < 2) {
            String no = reserveProblem(p);
            if (no == null) {
                addOptions(it, p, candidates(p, r -> guestBuildings.contains(r.building) && (p.camp == null || r.camp.equals(p.camp)), false),
                        usedRooms, 1, "Резерв в гостевом корпусе");
            } else {
                it.hints.add(no);
            }
        }
        // г) свой корпус, комната другой смены
        if (employee && target != null && it.options.size() < 4) {
            addOptions(it, p, candidates(p, r -> r.building.equals(target), false), usedRooms, 1, "Свой корпус, комната другой смены");
        }
        // д) другие корпуса того же лагеря, комната своей смены или пустая
        if (employee && p.camp != null && it.options.size() < 4) {
            Set<String> seenBuildings = new HashSet<>();
            for (BedS b : candidates(p, r -> r.camp.equals(p.camp) && !guestBuildings.contains(r.building) && !r.building.equals(target), true)) {
                if (it.options.size() >= 4) break;
                if (seenBuildings.add(rooms.get(b.room).building)) addOptions(it, p, List.of(b), usedRooms, 1, "Другой корпус лагеря");
            }
        }
        // е) гости: любые подходящие по полу комнаты гостевого лагеря
        if (!employee) {
            addOptions(it, p, candidates(p, r -> !guestBuildings.contains(r.building) && !r.femaleFloor == M.equals(p.sex), false),
                    usedRooms, 3, "Свободное место вне гостевого корпуса");
        }
        if (!it.options.isEmpty()) it.options.get(0).recommended = true;
        if (it.options.isEmpty()) it.hints.add("Подходящих свободных мест система не нашла");
    }

    private void addOptions(Item it, P p, List<BedS> cands, Set<String> usedRooms, int limit, String note) {
        int added = 0;
        for (BedS b : cands) {
            if (added >= limit || it.options.size() >= 4) break;
            if (!usedRooms.add(b.room)) continue;
            RoomS r = rooms.get(b.room);
            Option o = new Option();
            o.bed = b.code; o.room = b.room; o.building = r.building; o.camp = r.camp; o.note = note;
            o.violations = violations(p, b);
            it.options.add(o);
            added++;
        }
    }

    /**
     * Можно ли поселить сотрудника в гостевой корпус на всю вахту.
     * Возвращает null, если резерв доступен, иначе объяснение.
     */
    private String reserveProblem(P p) {
        List<RoomS> guestRooms = rooms.values().stream()
                .filter(r -> guestBuildings.contains(r.building) && !r.repair && (p.camp == null || r.camp.equals(p.camp)))
                .collect(Collectors.toList());
        if (guestRooms.isEmpty()) return "В лагере «" + nvl(p.camp) + "» нет гостевого корпуса, резерв недоступен";
        Set<String> guestRoomCodes = guestRooms.stream().map(r -> r.code).collect(Collectors.toSet());
        String name = guestRooms.get(0).building;
        int capacity = 0;
        for (BedS b : beds.values()) if (guestRoomCodes.contains(b.room) && !b.owned()) capacity++;
        LocalDate from = p.in, to = p.out == null ? p.in.plusDays(snap.rotationDays) : p.out;
        for (LocalDate d = from; d.isBefore(to); d = d.plusDays(1)) {
            int used = 0;
            for (Occ o : occ.values()) {
                if (guestRoomCodes.contains(beds.get(o.bed).room) && (o.plannedOut == null || o.plannedOut.isAfter(d))) used++;
            }
            for (Booking b : snap.bookings) {
                if (M.equals(b.sex) && !bedByPerson.containsKey(b.id) && !snap.guestsSeen.contains(b.id)
                        && b.dateIn != null && b.dateOut != null && !b.dateIn.isAfter(d) && b.dateOut.isAfter(d)) used++;
            }
            if (used >= capacity) {
                return "Резерв в " + name + " не подходит: " + ruDateShort(d) + " все " + capacity + " мест заняты гостями и бронями";
            }
        }
        return null;
    }

    // ---------------------------------------------------------------------
    // Итоги
    // ---------------------------------------------------------------------

    private Map<String, Integer> stats(Plan plan, ParsedList list) {
        Map<String, Integer> s = new LinkedHashMap<>();
        int emp = 0, guests = 0, fixed = 0, newTotal = 0, newPlaced = 0, guestsPlaced = 0, need = 0, noPlace = 0, skipped = 0, placed = 0, check = 0;
        for (Item it : plan.items) {
            boolean g = "GUEST".equals(it.kind);
            if (g) guests++; else emp++;
            if (it.isNew) newTotal++;
            if (!it.warnings.isEmpty()) check++;
            switch (it.status) {
                case "PLACED" -> {
                    placed++;
                    if (g) guestsPlaced++;
                    else if ("FIXED".equals(it.source)) fixed++;
                    if (it.isNew) newPlaced++;
                }
                case "NEEDS_DECISION" -> need++;
                case "NO_PLACE" -> noPlace++;
                default -> skipped++;
            }
        }
        s.put("arrivals", emp);
        s.put("departures", (int) plan.departures.stream().filter(d -> "EMPLOYEE".equals(d.kind)).count());
        s.put("guestDepartures", (int) plan.departures.stream().filter(d -> "GUEST".equals(d.kind)).count());
        s.put("guests", guests);
        s.put("placed", placed);
        s.put("fixed", fixed);
        s.put("newTotal", newTotal);
        s.put("newPlaced", newPlaced);
        s.put("guestsPlaced", guestsPlaced);
        s.put("needsDecision", need);
        s.put("noPlace", noPlace);
        s.put("skipped", skipped);
        s.put("toCheck", check);
        s.put("issues", plan.issues.size());
        return s;
    }

    /** Занятость по корпусам в состоянии движка (после расчёта плана — как будет после применения). */
    public List<BuildingFree> buildingsFree() {
        Map<String, BuildingFree> m = new LinkedHashMap<>();
        for (RoomS r : rooms.values()) {
            BuildingFree bf = m.computeIfAbsent(r.building, k -> { BuildingFree x = new BuildingFree(); x.building = k; x.camp = r.camp; return x; });
            for (BedS b : bedsByRoom.getOrDefault(r.code, List.of())) {
                bf.beds++;
                if (occ.containsKey(b.code)) bf.occupied++;
                if (r.repair) { if (!occ.containsKey(b.code)) bf.repair++; }
                else if (!b.owned() && !occ.containsKey(b.code)) bf.free++;
            }
        }
        return new ArrayList<>(m.values());
    }

    // ---------------------------------------------------------------------
    // Запросы вне расселения по списку: ручное переселение, ремонт, прогноз
    // ---------------------------------------------------------------------

    /** Варианты мест для человека по текущему состоянию. Первый вариант — рекомендованный. */
    public Item suggest(String kind, String id, String fio, String sex, String shift, String camp,
                        String department, String position, String category, LocalDate in, LocalDate out) {
        Item it = new Item();
        it.key = id; it.kind = kind; it.fio = fio; it.sex = sex; it.shift = shift; it.camp = camp;
        it.department = department; it.position = position;
        it.category = category != null ? category : (position == null ? null : categoryFor(position));
        it.dateIn = in; it.dateOut = out != null ? out : (in == null ? null : in.plusDays(snap.rotationDays));
        P p = person(it);
        buildOptions(it, p);
        return it;
    }

    /** Какие правила нарушит размещение человека на этом месте. */
    public List<String> violationsFor(String kind, String id, String sex, String shift, String camp,
                                      String department, String category, String bedCode) {
        BedS b = beds.get(bedCode);
        if (b == null) return List.of();
        P p = new P();
        p.id = id; p.kind = kind; p.sex = sex; p.shift = shift; p.camp = camp; p.department = department; p.category = category;
        return violations(p, b);
    }

    /**
     * Подходит ли человеку место, на котором он уже живёт, — после того как его данные поменяли.
     * Сравниваются его данные и соседи по комнате: жильцы и хозяева остальных мест. Пустой список — всё в порядке.
     */
    public List<String> stayProblems(String id, String sex, String shift, String camp, String bedCode) {
        List<String> v = new ArrayList<>();
        BedS b = beds.get(bedCode);
        RoomS r = b == null ? null : rooms.get(b.room);
        if (r == null) return v;
        Map<String, String> otherSex = new LinkedHashMap<>(), otherShift = new LinkedHashMap<>();
        for (BedS x : bedsByRoom.getOrDefault(b.room, List.of())) {
            if (!x.code.equals(b.code)) for (String tab : new String[]{x.ownerA, x.ownerB}) {
                Emp e = tab == null || tab.equals(id) ? null : emps.get(tab);
                if (e == null) continue;
                if (sex != null && e.sex != null && !e.sex.equals(sex)) otherSex.put(tab, e.fio);
                if (shift != null && e.shift != null && !e.shift.equals(shift)) otherShift.put(tab, e.fio);
            }
            Occ o = occ.get(x.code);
            if (o == null || o.personId.equals(id)) continue;
            if (sex != null && o.sex != null && !o.sex.equals(sex)) otherSex.put(o.personId, o.fio);
            if (shift != null && o.shift != null && !o.shift.equals(shift)) otherShift.put(o.personId, o.fio);
        }
        if (sex != null && F.equals(sex) && !r.femaleFloor) v.add("женщины живут только на женском этаже, а комната " + b.room + " на обычном");
        else if (sex != null && !F.equals(sex) && r.femaleFloor) v.add("комната " + b.room + " на женском этаже, а по таблице это мужчина");
        else if (!otherSex.isEmpty()) v.add("в комнате " + b.room + " живут люди другого пола: " + names(otherSex));
        if (!otherShift.isEmpty()) v.add("в комнате " + b.room + " живёт другая смена: " + names(otherShift));
        if (camp != null && r.camp != null && !camp.equals(r.camp)) v.add("место в лагере «" + r.camp + "», а работает человек в лагере «" + camp + "»");
        return v;
    }

    private static String names(Map<String, String> people) {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, String> e : people.entrySet()) {
            if (out.size() == 3) { out.add("и ещё " + (people.size() - 3)); break; }
            out.add((e.getValue() == null ? "таб. №" : e.getValue()) + " (" + e.getKey() + ")");
        }
        return String.join(", ", out);
    }

    /** Сменщик, закреплённый за тем же местом, которому оно не подходит по полу. Табельный номер или null. */
    public String pairMismatch(String id, String sex, String bedCode) {
        BedS b = beds.get(bedCode);
        if (b == null || sex == null || !b.ownedBy(id)) return null;
        String other = id.equals(b.ownerA) ? b.ownerB : b.ownerA;
        Emp e = other == null ? null : emps.get(other);
        return e != null && e.sex != null && !e.sex.equals(sex) ? other : null;
    }

    /** Помечает место занятым: следующие запросы вариантов его уже не предложат. */
    public void take(String bedCode, String personId, String fio, String kind, String sex, String shift, LocalDate plannedOut) {
        Occ o = new Occ();
        o.bed = bedCode; o.personId = personId; o.fio = fio; o.kind = kind; o.sex = sex; o.shift = shift; o.plannedOut = plannedOut;
        occ.put(bedCode, o);
        bedByPerson.put(personId, bedCode);
    }

    /** Состояние после расчёта плана — как будет после применения. Нужно для прогноза по будущим спискам. */
    public Snapshot exportState() {
        Snapshot s = new Snapshot();
        s.rooms = rooms;
        s.beds = new ArrayList<>(beds.values());
        s.occupants = new ArrayList<>(occ.values());
        s.employees = new LinkedHashMap<>(emps);
        s.bookings = snap.bookings;
        s.guestBuildings = snap.guestBuildings;
        s.rotationDays = snap.rotationDays;
        Set<String> seen = new LinkedHashSet<>(snap.guestsSeen);
        for (Occ o : occ.values()) if ("GUEST".equals(o.kind)) seen.add(o.personId);
        s.guestsSeen = new ArrayList<>(seen);
        return s;
    }

    private static boolean tabEq(String a, String b) { return a != null && a.equals(b); }

    private static String nvl(String s) { return s == null ? "не указано" : s; }
}
