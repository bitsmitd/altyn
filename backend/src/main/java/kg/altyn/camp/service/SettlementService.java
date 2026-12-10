package kg.altyn.camp.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import kg.altyn.camp.domain.Entities.*;
import kg.altyn.camp.engine.Engine;
import kg.altyn.camp.engine.Model;
import kg.altyn.camp.engine.Model.*;
import kg.altyn.camp.engine.Norm;
import kg.altyn.camp.excel.ShiftListParser;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayInputStream;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

/** Расселение на дату: загрузка списка, предпросмотр, решения коменданта, применение. */
@Service
public class SettlementService {
    final StateService state;
    final ObjectMapper json;

    final kg.altyn.camp.domain.Repos.SyncNoteRepo notes;

    public SettlementService(StateService state, ObjectMapper json, kg.altyn.camp.domain.Repos.SyncNoteRepo notes) {
        this.state = state; this.json = json; this.notes = notes;
    }

    /** То, что видит комендант: сведения о загрузке и план. */
    public static class RunView {
        public Long id;
        public LocalDate date;
        public String fileName, mode, status, aiNote;
        public Instant createdAt, appliedAt;
        public String arrivalsSheet, departuresSheet;
        public Integer arrivalsHeaderRow, departuresHeaderRow;
        /** Если список на эту дату уже применён — номер того расселения. */
        public Long appliedRunId;
        public Plan plan;
        public Map<String, Model.Override> decisions;
        /** Отключённые комендантом правила и то, что было бы без отключения: сколько человек осталось бы без места. */
        public List<String> relaxed = new ArrayList<>();
        public Map<String, String> softRules = Engine.SOFT_RULES;
        public Map<String, Integer> strictStats;
        /** Более ранние неприменённые списки, которые учтены в предварительном плане: кто по ним выедет и что освободится. */
        public List<LocalDate> basedOn = new ArrayList<>();
    }

    @Transactional
    public RunView upload(byte[] bytes, String fileName, LocalDate dateOverride, String mode, String actor) {
        ParsedList list = ShiftListParser.parse(new ByteArrayInputStream(bytes), fileName);
        if (dateOverride != null) list.date = dateOverride;
        if (list.date == null) list.date = state.today();
        boolean fatal = list.arrivals.isEmpty() && list.departures.isEmpty();
        if (fatal && list.issues.stream().noneMatch(i -> "ERROR".equals(i.level)))
            list.issues.add(new Issue("ERROR", null, null, "В файле не найдено ни одной строки с людьми"));

        SettlementRun run = new SettlementRun();
        run.runDate = list.date; run.fileName = fileName; run.fileHash = sha(bytes);
        run.mode = "AI".equals(mode) ? "AI" : "RULES";
        run.createdAt = Instant.now();
        run.parsedJson = write(list);
        run.overridesJson = "{}";
        state.runs.save(run);
        state.log(actor, "Загрузка списка", fileName + " на " + Norm.ruDate(list.date) + ": заезд " + list.arrivals.size()
                + ", выезд " + list.departures.size() + ", замечаний " + list.issues.size());
        return view(run);
    }

    /** Расселение на дату без списка: только гости по броням (в дни, когда пересменки нет). */
    @Transactional
    public RunView guestsOnly(LocalDate date, String actor) {
        ParsedList list = new ParsedList();
        list.date = date != null ? date : state.today();
        list.fileName = "Брони гостей на " + Norm.ruDate(list.date);
        SettlementRun run = new SettlementRun();
        run.runDate = list.date; run.fileName = list.fileName; run.fileHash = "guests-" + list.date;
        run.createdAt = Instant.now();
        run.parsedJson = write(list);
        run.overridesJson = "{}";
        state.runs.save(run);
        state.log(actor, "Расселение по броням", "Без списка, на " + Norm.ruDate(list.date));
        return view(run);
    }

    @Transactional(readOnly = true)
    public RunView get(Long id) { return view(find(id)); }

    @Transactional(readOnly = true)
    public List<RunView> list() {
        List<RunView> out = new ArrayList<>();
        for (SettlementRun r : state.runs.findAllByOrderByRunDateDescIdDesc()) {
            RunView v = meta(r);
            if ("APPLIED".equals(r.status) && r.planJson != null) {
                Plan p = read(r.planJson, Plan.class);
                Plan brief = new Plan();
                brief.date = p.date; brief.stats = p.stats;
                v.plan = brief;
            }
            out.add(v);
        }
        return out;
    }

    private SettlementRun find(Long id) {
        return state.runs.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Расселение не найдено"));
    }

    private RunView meta(SettlementRun r) {
        RunView v = new RunView();
        v.id = r.id; v.date = r.runDate; v.fileName = r.fileName; v.mode = r.mode; v.status = r.status;
        v.createdAt = r.createdAt; v.appliedAt = r.appliedAt; v.aiNote = r.aiNote;
        v.relaxed = relaxedOf(r);
        for (SettlementRun a : state.runs.findByRunDateAndStatus(r.runDate, "APPLIED")) if (!a.id.equals(r.id)) v.appliedRunId = a.id;
        return v;
    }

    private RunView view(SettlementRun r) {
        RunView v = meta(r);
        ParsedList list = read(r.parsedJson, ParsedList.class);
        v.arrivalsSheet = list.arrivalsSheet; v.departuresSheet = list.departuresSheet;
        v.arrivalsHeaderRow = list.arrivalsHeaderRow; v.departuresHeaderRow = list.departuresHeaderRow;
        v.decisions = overrides(r);
        if ("APPLIED".equals(r.status)) {
            v.plan = read(r.planJson, Plan.class);
        } else {
            v.plan = engineOf(r, v.basedOn).plan(list, v.decisions);
            if (!v.relaxed.isEmpty()) {
                Model.Snapshot strict = forecast.getObject().baseFor(r, new ArrayList<>());
                v.strictStats = new Engine(strict).plan(list, v.decisions).stats;
            }
        }
        return v;
    }

    @org.springframework.beans.factory.annotation.Autowired org.springframework.beans.factory.ObjectProvider<ForecastService> forecast;

    static List<String> relaxedOf(SettlementRun r) {
        List<String> out = new ArrayList<>();
        if (r.relaxed != null) for (String x : r.relaxed.split(",")) if (Engine.SOFT_RULES.containsKey(x.trim())) out.add(x.trim());
        return out;
    }

    /**
     * Движок для предпросмотра этого расселения: с учётом правил, которые комендант отключил,
     * и более ранних списков, которые ещё не применены (иначе неизвестно, какие места к этому дню освободятся).
     */
    private Engine engineOf(SettlementRun r, List<LocalDate> basedOn) {
        Model.Snapshot snap = forecast.getObject().baseFor(r, basedOn == null ? new ArrayList<>() : basedOn);
        snap.relaxed = relaxedOf(r);
        return new Engine(snap);
    }

    /** Движок для применения: только настоящее состояние комнат, без допущений. */
    private Engine engineNow(SettlementRun r) {
        Model.Snapshot snap = state.snapshot();
        snap.relaxed = relaxedOf(r);
        return new Engine(snap);
    }

    /** Комендант отключает или возвращает правила для одного расселения. План пересчитывается, уже принятые решения сохраняются. */
    @Transactional
    public RunView setRules(Long id, Collection<String> relaxed, String actor) {
        SettlementRun r = find(id);
        if (!"PREVIEW".equals(r.status)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Расселение уже применено: правила менять поздно");
        List<String> next = new ArrayList<>();
        for (String k : Engine.SOFT_RULES.keySet()) if (relaxed != null && relaxed.contains(k)) next.add(k);
        List<String> was = relaxedOf(r);
        r.relaxed = next.isEmpty() ? null : String.join(",", next);
        state.runs.save(r);
        if (!was.equals(next)) {
            List<String> names = new ArrayList<>();
            for (String k : next) names.add("«" + Engine.SOFT_RULES.get(k) + "»");
            state.log(actor, "Правила расселения изменены", "Расселение на " + kg.altyn.camp.engine.Norm.ruDate(r.runDate) + ": "
                    + (next.isEmpty() ? "снова действуют все правила" : "отключено " + String.join(", ", names)));
        }
        return view(r);
    }

    Map<String, Model.Override> overrides(SettlementRun r) {
        if (r.overridesJson == null || r.overridesJson.isBlank()) return new LinkedHashMap<>();
        try { return json.readValue(r.overridesJson, new TypeReference<LinkedHashMap<String, Model.Override>>() {}); }
        catch (Exception e) { return new LinkedHashMap<>(); }
    }

    /** Решение коменданта по одному человеку: выбрать место (bed) или снять решение (bed == null). */
    @Transactional
    public RunView decide(Long id, String key, String bed, String source, String comment, String actor) {
        SettlementRun r = find(id);
        requirePreview(r);
        Map<String, Model.Override> ov = overrides(r);
        if (bed == null || bed.isBlank()) ov.remove(key);
        else {
            ParsedList list = read(r.parsedJson, ParsedList.class);
            // Проверяем выбор тем же движком: место должно быть физически доступно на дату расселения.
            ov.put(key, new Model.Override(bed, source == null ? "MANUAL" : source, comment));
            Plan plan = engineOf(r, null).plan(list, ov);
            Item it = plan.items.stream().filter(i -> i.key.equals(key)).findFirst()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Такого человека нет в списке"));
            if (!bed.equals(it.bed)) {
                String why = it.warnings.stream().filter(w -> w.startsWith("Выбранное место")).findFirst()
                        .orElse("Место " + bed + " выбрать нельзя");
                throw new ResponseStatusException(HttpStatus.CONFLICT, why);
            }
        }
        r.overridesJson = write(ov);
        state.runs.save(r);
        return view(r);
    }

    /** Принять рекомендованный вариант для всех нерешённых случаев, где он есть. */
    @Transactional
    public RunView acceptAll(Long id, String actor) {
        SettlementRun r = find(id);
        requirePreview(r);
        ParsedList list = read(r.parsedJson, ParsedList.class);
        Map<String, Model.Override> ov = overrides(r);
        // Снимок состояния один на весь цикл: движок его не меняет, а собирать его заново на каждом шаге долго.
        Model.Snapshot snap = forecast.getObject().baseFor(r, new ArrayList<>());
        snap.relaxed = relaxedOf(r);
        // По одному: после каждого решения свободные места меняются.
        for (int guard = 0; guard < 500; guard++) {
            Plan plan = new Engine(snap).plan(list, ov);
            Item next = plan.items.stream()
                    .filter(i -> ("NEEDS_DECISION".equals(i.status) || "NO_PLACE".equals(i.status)) && !i.options.isEmpty() && !ov.containsKey(i.key))
                    .findFirst().orElse(null);
            if (next == null) break;
            Option o = next.options.get(0);
            ov.put(next.key, new Model.Override(o.bed, "MANUAL", "Принято предложение системы: " + o.note.toLowerCase(Locale.ROOT)));
        }
        r.overridesJson = write(ov);
        state.runs.save(r);
        return view(r);
    }

    @Transactional
    public void delete(Long id, String actor) {
        SettlementRun r = find(id);
        requirePreview(r);
        state.runs.delete(r);
        state.log(actor, "Отмена предпросмотра", r.fileName + " на " + Norm.ruDate(r.runDate));
    }

    private void requirePreview(SettlementRun r) {
        if (!"PREVIEW".equals(r.status)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Это расселение уже применено, изменить его нельзя");
    }

    /** Применение: план пересчитывается по текущему состоянию и записывается в базу одной транзакцией. */
    @Transactional
    public RunView apply(Long id, String actor) {
        SettlementRun r = find(id);
        requirePreview(r);
        if (!state.runs.findByRunDateAndStatus(r.runDate, "APPLIED").isEmpty())
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Список на " + Norm.ruDate(r.runDate) + " уже применён. Повторное применение запрещено");
        ParsedList list = read(r.parsedJson, ParsedList.class);
        for (SettlementRun other : state.runs.findAll())
            if ("APPLIED".equals(other.status) && other.runDate.isAfter(r.runDate))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Уже применено расселение на " + Norm.ruDate(other.runDate)
                        + ". Список на более раннюю дату (" + Norm.ruDate(r.runDate) + ") применить нельзя: состояние комнат разойдётся с действительностью");

        Map<String, Model.Override> chosen = overrides(r);
        Plan plan = engineNow(r).plan(list, chosen);
        // Предпросмотр мог считать место свободным после более раннего, ещё не применённого списка.
        // Если выбранное комендантом место на деле занято, человека нельзя молча поселить куда-то ещё.
        for (Item it : plan.items) {
            Model.Override o = chosen.get(it.key);
            if (o != null && o.bed != null && !o.bed.equals(it.bed))
                throw new ResponseStatusException(HttpStatus.CONFLICT, it.fio + ": выбранное место " + o.bed + " сейчас занято или недоступно. "
                        + "Его заняли после предпросмотра, либо план считал его свободным после более раннего списка, который ещё не применён. "
                        + "Выберите другое место или сначала примените ранний список");
        }
        LocalDate date = r.runDate;
        if (plan.items.isEmpty() && plan.departures.isEmpty())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, list.arrivals.isEmpty() && list.departures.isEmpty() && list.fileName != null && list.fileName.startsWith("Брони")
                    ? "На " + Norm.ruDate(date) + " нет ни заезда, ни выезда гостей по броням" : "В файле нет строк для расселения");

        for (Departure d : plan.departures) {
            if (!d.found) continue;
            state.stays.findFirstByPersonIdAndActualOutIsNull(d.key).ifPresent(s -> { s.actualOut = date; state.stays.save(s); });
            state.cancelSportFrom(d.key, date);
        }
        Map<String, Row> rowByTab = new HashMap<>();
        for (Row row : list.arrivals) rowByTab.put(row.tab, row);

        for (Item it : plan.items) {
            ensureEmployee(it);
            if ("PLACED".equals(it.status)) settle(it, date, actor);
        }

        r.status = "APPLIED"; r.appliedAt = Instant.now(); r.planJson = write(plan);
        state.runs.save(r);
        if (date.isAfter(state.today())) state.setToday(date);
        state.log(actor, "Расселение применено", "На " + Norm.ruDate(date) + ": заселено " + plan.stats.get("placed")
                + ", выехало " + (plan.stats.get("departures") + plan.stats.get("guestDepartures"))
                + ", требует решения " + plan.stats.get("needsDecision") + ", не хватило места " + plan.stats.get("noPlace"));
        return view(r);
    }

    /** Люди из применённых расселений, которые так и остались без места. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> unresolved() {
        Set<String> living = new HashSet<>();
        for (Stay s : state.stays.findByActualOutIsNull()) living.add(s.personId);
        List<Map<String, Object>> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (SettlementRun r : state.runs.findAllByOrderByRunDateDescIdDesc()) {
            if (!"APPLIED".equals(r.status) || r.planJson == null) continue;
            Plan p = read(r.planJson, Plan.class);
            for (Item it : p.items) {
                if (!("NEEDS_DECISION".equals(it.status) || "NO_PLACE".equals(it.status))) continue;
                if (living.contains(it.key) || !seen.add(it.key)) continue;
                if (it.dateOut != null && !it.dateOut.isAfter(state.today())) continue;
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("runId", r.id); m.put("date", r.runDate); m.put("item", it);
                out.add(m);
            }
        }
        return out;
    }

    /** Человек из списка, которого не было в справочнике, добавляется в справочник. */
    private void ensureEmployee(Item it) {
        if (!"EMPLOYEE".equals(it.kind) || !it.isNew || state.employees.existsById(it.key)) return;
        Employee e = new Employee();
        e.tab = it.key; e.fio = it.fio; e.sex = it.sex; e.department = it.department; e.position = it.position;
        e.category = it.category; e.camp = it.camp; e.shift = it.shift; e.addedFromList = true;
        state.employees.save(e);
    }

    /** Заселение по готовому решению: запись о проживании, закрепление места, сообщение жильцу, журнал. */
    private void settle(Item it, LocalDate date, String actor) {
        Bed bed = state.beds.findById(it.bed).orElseThrow();
        Stay s = new Stay();
        s.bedCode = bed.code; s.roomCode = bed.roomCode; s.building = bed.building; s.camp = bed.camp;
        s.kind = it.kind; s.personId = it.key; s.fio = it.fio; s.dateIn = date; s.plannedOut = it.dateOut;
        s.note = it.reason;
        state.stays.save(s);
        // Новичок закрепляется за местом: на пустом — первым, на месте без сменщика — вторым.
        if (it.takesOwnership && !it.key.equals(bed.ownerA) && !it.key.equals(bed.ownerB)
                && (bed.ownerA == null || bed.ownerB == null)) {
            if (bed.ownerA == null) bed.ownerA = it.key; else bed.ownerB = it.key;
            state.beds.save(bed);
        }
        if (!"FIXED".equals(it.source)) {
            state.notify(it.key, "Вам назначено место " + it.bed + " с " + Norm.ruDate(date) + ".");
        }
        if ("MANUAL".equals(it.source) || "AI".equals(it.source)) {
            state.log("AI".equals(it.source) ? "ИИ, подтверждено: " + actor : actor, "Ручное решение при расселении",
                    it.fio + " (" + it.key + ") поселён на место " + it.bed + ". " + it.reason
                            + (it.warnings.isEmpty() ? "" : " Отступления от правил: " + String.join("; ", it.warnings)));
        }
    }

    // ================================================================ правки из внешней таблицы

    /** Итог автоматического внесения правок: done — внесено в базу, asked — оставлено на решение коменданта. */
    public static class SyncResult {
        public List<String> done = new ArrayList<>();
        public List<String> asked = new ArrayList<>();
    }

    private static Map<String, Row> byTab(List<Row> rows) {
        Map<String, Row> m = new LinkedHashMap<>();
        for (Row r : rows) if (r.tab != null && !r.tab.isBlank()) m.put(r.tab, r);
        return m;
    }

    private static String who(String fio, String tab) { return fio == null || fio.isBlank() ? "Таб. № " + tab : fio + " (" + tab + ")"; }
    private static String ruShift(String s) { return "DAY".equals(s) ? "дневная" : "NIGHT".equals(s) ? "ночная" : String.valueOf(s); }
    private static String day(LocalDate d) { return d == null ? "—" : Norm.ruDate(d); }
    private static String ruSex(String s) { return "F".equals(s) ? "женский" : "M".equals(s) ? "мужской" : String.valueOf(s); }
    /** «Что изменили» без хвоста старых записей, где совет был вписан прямо в текст. */
    private static String head(String text) {
        if (text == null) return "";
        int cut = text.length();
        for (String m : new String[]{". Проживает", ", но ", ". Если"}) { int i = text.indexOf(m); if (i > 0 && i < cut) cut = i; }
        return text.substring(0, cut);
    }
    /** Правкой считается только новое непустое значение: стёртая ячейка данные в базе не затирает. */
    private static boolean differs(String was, String is) { return is != null && !is.isBlank() && !is.equals(was); }

    private Stay living(String personId) { return state.stays.findFirstByPersonIdAndActualOutIsNull(personId).orElse(null); }

    private void note(String personId, String fio, String kind, String text, String source) {
        SyncNote n = notes.findFirstByPersonIdAndKindAndDoneAtIsNull(personId, kind).orElseGet(SyncNote::new);
        n.personId = personId; n.fio = fio; n.kind = kind; n.text = text; n.source = source; n.createdAt = Instant.now();
        notes.save(n);
    }

    private void closeOpen(String personId, String kind, String by) {
        notes.findFirstByPersonIdAndKindAndDoneAtIsNull(personId, kind).ifPresent(n -> { n.doneAt = Instant.now(); n.doneBy = by; notes.save(n); });
    }

    /** Список взят из внешнего источника: с этого момента он сверяется с источником по содержимому. */
    @Transactional
    public void markSource(Long id, String source, String hash) {
        SettlementRun r = find(id);
        r.source = source; r.fileHash = hash;
        state.runs.save(r);
    }

    /**
     * На дату уже применено расселение (по файлу из папки), а теперь тот же список ведут в Google Таблице:
     * таблица становится источником этого расселения, и разница между ней и базой вносится по обычным правилам.
     */
    @Transactional
    public SyncResult adopt(Long appliedId, String sheetName, ParsedList fresh, String hash) {
        SettlementRun r = find(appliedId);
        String was = r.fileName;
        for (SettlementRun o : state.runs.findAll())
            if (!o.id.equals(r.id) && sheetName.equals(o.fileName) && !"APPLIED".equals(o.status)) state.runs.delete(o);
        r.fileName = sheetName; r.source = "GOOGLE";
        state.runs.save(r);
        state.log("Таблица: " + sheetName, "Список теперь ведётся в Google Таблице", "Расселение на " + Norm.ruDate(r.runDate)
                + " применено по списку «" + was + "». Дальше правки берутся из таблицы «" + sheetName + "»");
        SyncResult res = syncApplied(appliedId, fresh, hash, sheetName);
        res.done.add(0, "Список на " + Norm.ruDate(r.runDate) + " теперь ведётся в этой таблице вместо «" + was + "»");
        return res;
    }

    /** Таблица изменилась, а расселение по ней ещё не применено: черновик пересчитывается по новой версии. */
    @Transactional
    public SyncResult syncDraft(Long id, ParsedList fresh, String hash, String source) {
        SettlementRun r = find(id);
        SyncResult res = new SyncResult();
        if (!"PREVIEW".equals(r.status)) return res;
        ParsedList old = read(r.parsedJson, ParsedList.class);
        ParsedList nl = read(write(fresh), ParsedList.class);
        nl.date = r.runDate;
        Map<String, Row> oa = byTab(old.arrivals), na = byTab(nl.arrivals);
        Map<String, Model.Override> ov = overrides(r);
        int dropped = 0;
        for (String k : new ArrayList<>(ov.keySet())) if (oa.containsKey(k) && !na.containsKey(k)) { ov.remove(k); dropped++; }
        r.parsedJson = write(nl); r.fileHash = hash; r.overridesJson = write(ov);
        state.runs.save(r);
        res.done.add("Черновик расселения на " + Norm.ruDate(r.runDate) + " пересчитан по новой версии таблицы: заезд " + nl.arrivals.size()
                + ", выезд " + nl.departures.size() + (dropped > 0 ? ". Снято ручных решений по убранным людям: " + dropped : ""));
        state.log("Таблица: " + source, "Черновик обновлён по таблице", res.done.get(0));
        return res;
    }

    /** Правка одной строки, которая была в списке и осталась: данные человека обновляются в базе. */
    private void edit(Row o, Row n, boolean arrival, Plan plan, Set<String> camps, String source, SyncResult res, List<Check> checks) {
        List<String> ch = new ArrayList<>(), check = new ArrayList<>();
        Employee e = state.employees.findById(n.tab).orElse(null);
        Stay s = living(n.tab);
        String wasSex = e == null ? null : e.sex, wasShift = e == null ? null : e.shift, wasCamp = e == null ? null : e.camp;
        if (differs(o.fio, n.fio)) { ch.add("ФИО " + o.fio + " → " + n.fio); if (e != null) e.fio = n.fio; if (s != null) s.fio = n.fio; }
        if (differs(o.department, n.department)) { ch.add("подразделение " + o.department + " → " + n.department); if (e != null) e.department = n.department; }
        if (differs(o.position, n.position)) { ch.add("должность " + o.position + " → " + n.position); if (e != null) e.position = n.position; }
        if (differs(o.shift, n.shift)) {
            String t = "смена " + ruShift(o.shift) + " → " + ruShift(n.shift);
            ch.add(t); check.add(t); if (e != null) e.shift = n.shift;
        }
        if (differs(o.sex, n.sex)) { String t = "пол " + ruSex(o.sex) + " → " + ruSex(n.sex); ch.add(t); check.add(t); if (e != null) e.sex = n.sex; }
        // Значение, которое система не поняла, не пропадает молча: комендант видит, что оно не внесено.
        String skipped = null;
        if (differs(o.campRaw, n.campRaw)) {
            String camp = Norm.camp(n.campRaw, camps);
            if (camp != null && e != null && !camp.equals(e.camp)) {
                String t = "лагерь " + e.camp + " → " + camp;
                ch.add(t); check.add(t); e.camp = camp;
            } else if (camp == null && n.campRaw != null && !n.campRaw.isBlank())
                skipped = "лагерь «" + n.campRaw.strip() + "» не распознан — не внесено" + (e != null && e.camp != null ? ", в базе остался " + e.camp : "");
        }
        if (arrival && n.dateOut != null && !n.dateOut.equals(o.dateOut)) {
            ch.add("выезд по плану " + day(o.dateOut) + " → " + day(n.dateOut));
            if (s != null) s.plannedOut = n.dateOut;
        }
        if (ch.isEmpty()) {
            if (skipped != null) res.done.add(who(n.fio != null ? n.fio : o.fio, n.tab) + ": " + skipped);
            return;
        }
        if (e != null) state.employees.save(e);
        if (s != null) state.stays.save(s);
        for (Item it : plan.items) {
            if (!"EMPLOYEE".equals(it.kind) || !n.tab.equals(it.key)) continue;
            if (differs(it.fio, n.fio)) it.fio = n.fio;
            if (differs(it.department, n.department)) it.department = n.department;
            if (differs(it.position, n.position)) it.position = n.position;
            if (arrival && n.dateOut != null) it.dateOut = n.dateOut;
        }
        String name = who(n.fio != null ? n.fio : o.fio, n.tab);
        res.done.add(name + ": " + String.join(", ", ch) + (skipped != null ? "; " + skipped : ""));
        // Человек узнаёт, что отдел кадров изменил его данные: сообщение приходит на его экран.
        if (e != null) state.notify(n.tab, "Отдел кадров изменил ваши данные в списке на вахту: " + String.join(", ", ch) + ". Если это ошибка, сообщите коменданту.");
        if (!check.isEmpty() && s != null && e != null) checks.add(new Check(n.tab, wasSex, wasShift, wasCamp, check));
    }

    /** Данные человека до правки: по ним видно, появилась ли проблема с местом именно из-за этой правки. */
    private record Check(String tab, String sex, String shift, String camp, List<String> what) {}

    private Engine engine() { Engine en = new Engine(state.snapshot()); en.today = state.today(); return en; }

    /**
     * После правок пола, смены или лагеря место проверяется по соседям. Вопрос коменданту появляется, только если
     * правило действительно нарушено; если место по-прежнему подходит — вопроса нет.
     */
    private void checkPlaces(List<Check> checks, String source, SyncResult res) {
        if (checks.isEmpty()) return;
        Engine en = engine();
        for (Check c : checks) {
            Stay s = living(c.tab);
            Employee e = state.employees.findById(c.tab).orElse(null);
            if (s == null || e == null) continue;
            List<String> now = en.stayProblems(c.tab, e.sex, e.shift, e.camp, s.bedCode);
            List<String> fresh = new ArrayList<>(now);
            fresh.removeAll(en.stayProblems(c.tab, c.sex, c.shift, c.camp, s.bedCode));
            String pair = en.pairMismatch(c.tab, e.sex, s.bedCode);
            boolean pairNew = pair != null && en.pairMismatch(c.tab, c.sex, s.bedCode) == null;
            String name = who(s.fio, c.tab), what = String.join(", ", c.what);
            if (!fresh.isEmpty() || pairNew) {
                note(c.tab, s.fio, "CHECK_PLACE", "В таблице изменено: " + what, source);
                res.asked.add(name + ": место " + s.bedCode + " больше не подходит — "
                        + (fresh.isEmpty() ? "за ним закреплён сменщик другого пола" : String.join("; ", fresh)) + ". Рекомендация в «Делах»");
            } else if (now.isEmpty() && pair == null) {
                closeOpen(c.tab, "CHECK_PLACE", "Таблица: " + source);
                res.done.add(name + ": место " + s.bedCode + " по-прежнему подходит");
            }
        }
    }

    /**
     * Таблица изменилась после того, как расселение по ней применено: в базу вносится только разница.
     * Сами вносятся данные людей и новые заезды. Выселение из-за правки в таблице не делается никогда:
     * опечатка в табельном номере не должна оставить человека без места — такие случаи уходят коменданту вопросом.
     */
    @Transactional
    public SyncResult syncApplied(Long id, ParsedList fresh, String hash, String source) {
        SettlementRun r = find(id);
        SyncResult res = new SyncResult();
        if (!"APPLIED".equals(r.status) || r.planJson == null) return res;
        ParsedList old = read(r.parsedJson, ParsedList.class);
        ParsedList nl = read(write(fresh), ParsedList.class);
        nl.date = r.runDate;
        Plan plan = read(r.planJson, Plan.class);
        LocalDate today = state.today();
        String actor = "Таблица: " + source;
        Set<String> camps = new LinkedHashSet<>();
        for (Room room : state.rooms.findAll()) if (room.camp != null) camps.add(room.camp);
        Map<String, Row> oa = byTab(old.arrivals), na = byTab(nl.arrivals), od = byTab(old.departures), nd = byTab(nl.departures);

        // 1. Правки в строках, которые были и остались.
        List<Check> checks = new ArrayList<>();
        for (Row n : na.values()) { Row o = oa.get(n.tab); if (o != null) edit(o, n, true, plan, camps, source, res, checks); }
        for (Row n : nd.values()) { Row o = od.get(n.tab); if (o != null && !(oa.containsKey(n.tab) && na.containsKey(n.tab))) edit(o, n, false, plan, camps, source, res, checks); }

        // 2. Добавлен в заезд: место подбирается теми же правилами по сегодняшнему состоянию комнат.
        for (Row n : na.values()) {
            if (oa.containsKey(n.tab)) continue;
            Stay live = living(n.tab);
            if (live != null) {
                closeOpen(n.tab, "REMOVED_ARRIVAL", actor);
                res.done.add(who(n.fio, n.tab) + ": добавлен в заезд, уже проживает на месте " + live.bedCode);
                continue;
            }
            ParsedList one = new ParsedList();
            one.fileName = nl.fileName; one.date = today; one.arrivals.add(n);
            Plan p = new Engine(state.snapshot()).plan(one, Map.of());
            Item it = p.items.stream().filter(i -> "EMPLOYEE".equals(i.kind) && n.tab.equals(i.key)).findFirst().orElse(null);
            if (it == null) continue;
            ensureEmployee(it);
            // Движок считает свободными места гостей, у которых бронь закончилась; пока гость не выселен, место занято.
            if ("PLACED".equals(it.status) && state.stays.findByBedCodeOrderByDateInDesc(it.bed).stream().anyMatch(x -> x.actualOut == null)) {
                it.status = "NEEDS_DECISION"; it.cause = "OCCUPIED"; it.bed = null; it.room = null; it.building = null;
                it.reason = "Добавлен в таблицу после расселения: свободное место по правилам не нашлось";
            }
            plan.items.removeIf(x -> "EMPLOYEE".equals(x.kind) && n.tab.equals(x.key));
            plan.items.add(it);
            if ("PLACED".equals(it.status)) {
                settle(it, today, actor);
                res.done.add(who(it.fio, it.key) + ": добавлен в заезд, заселён на место " + it.bed);
            } else {
                res.asked.add(who(it.fio, it.key) + ": добавлен в заезд, место по правилам не нашлось — выберите его в «Делах»");
            }
        }

        // 3. Убран из заезда.
        for (Row o : oa.values()) {
            if (na.containsKey(o.tab)) continue;
            boolean waited = plan.items.removeIf(x -> "EMPLOYEE".equals(x.kind) && o.tab.equals(x.key)
                    && ("NEEDS_DECISION".equals(x.status) || "NO_PLACE".equals(x.status)));
            Stay live = living(o.tab);
            if (live != null && live.dateIn != null && !live.dateIn.isBefore(r.runDate)) {
                note(o.tab, live.fio, "REMOVED_ARRIVAL", "Убран из списка заезда на " + Norm.ruDate(r.runDate), source);
                res.asked.add(who(o.fio, o.tab) + ": убран из заезда, но проживает на месте " + live.bedCode + " — выселить решает комендант");
            } else res.done.add(who(o.fio, o.tab) + ": убран из списка заезда" + (waited ? ", снят с очереди на заселение" : ""));
        }

        // 4. Добавлен в выезд.
        for (Row n : nd.values()) {
            if (od.containsKey(n.tab)) continue;
            closeOpen(n.tab, "REMOVED_DEPARTURE", actor);
            Stay live = living(n.tab);
            if (live == null) { res.done.add(who(n.fio, n.tab) + ": добавлен в выезд, по данным системы не проживает"); continue; }
            note(n.tab, live.fio, "ADDED_DEPARTURE", "Добавлен в список выезда на " + Norm.ruDate(r.runDate), source);
            res.asked.add(who(n.fio != null ? n.fio : live.fio, n.tab) + ": добавлен в выезд, проживает на месте " + live.bedCode + " — выселить решает комендант");
        }

        // 5. Убран из выезда.
        for (Row o : od.values()) {
            if (nd.containsKey(o.tab)) continue;
            closeOpen(o.tab, "ADDED_DEPARTURE", actor);
            List<Stay> hist = state.stays.findByPersonIdOrderByDateInDesc(o.tab);
            Stay last = hist.isEmpty() ? null : hist.get(0);
            if (living(o.tab) == null && last != null && r.runDate.equals(last.actualOut)) {
                note(o.tab, last.fio, "REMOVED_DEPARTURE", "Убран из списка выезда на " + Norm.ruDate(r.runDate), source);
                res.asked.add(who(o.fio, o.tab) + ": убран из выезда, но уже выселен с места " + last.bedCode + " — заселить снова решает комендант");
            } else res.done.add(who(o.fio, o.tab) + ": убран из списка выезда");
        }

        checkPlaces(checks, source, res);
        r.parsedJson = write(nl); r.fileHash = hash; r.planJson = write(plan);
        state.runs.save(r);
        List<String> all = new ArrayList<>(res.done);
        all.addAll(res.asked);
        if (!all.isEmpty()) state.log(actor, "Правки из таблицы внесены в базу", "Список на " + Norm.ruDate(r.runDate) + ": "
                + String.join("; ", all.subList(0, Math.min(8, all.size()))) + (all.size() > 8 ? "; и ещё " + (all.size() - 8) : ""));
        return res;
    }

    /** Вопросы коменданту из-за правок в таблицах. Вопрос пропадает сам, когда перестаёт быть актуальным. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> openNotes() {
        List<Map<String, Object>> out = new ArrayList<>();
        Engine en = null;
        for (SyncNote n : notes.findByDoneAtIsNullOrderByIdDesc()) {
            Stay live = living(n.personId);
            if ("REMOVED_DEPARTURE".equals(n.kind) ? live != null : live == null) continue;
            if (en == null) en = engine();
            Map<String, Object> adv = advise(n, live, en);
            if (adv == null) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", n.id); m.put("personId", n.personId); m.put("fio", n.fio); m.put("kind", n.kind); m.put("text", n.text);
            m.put("source", n.source); m.put("createdAt", n.createdAt); m.put("bed", live == null ? null : live.bedCode);
            m.putAll(adv);
            out.add(m);
        }
        return out;
    }

    private boolean busy(String bed, String forPerson) {
        return state.stays.findByBedCodeOrderByDateInDesc(bed).stream().anyMatch(x -> x.actualOut == null && !forPerson.equals(x.personId));
    }

    private static Map<String, Object> action(String type, String label, String bed, LocalDate plannedOut) {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("type", type); a.put("label", label);
        if (bed != null) a.put("bed", bed);
        if (plannedOut != null) a.put("plannedOut", plannedOut);
        return a;
    }

    /**
     * Разбор вопроса по текущему состоянию базы: что изменили, в чём проблема и что система советует сделать.
     * Совет считает тот же движок правил, что и расселение, — без модели, поэтому работает и без интернета.
     * null — вопрос больше не актуален.
     */
    private Map<String, Object> advise(SyncNote n, Stay live, Engine en) {
        Map<String, Object> m = new LinkedHashMap<>();
        Employee e = state.employees.findById(n.personId).orElse(null);
        m.put("changed", head(n.text));
        String open = "Открыть карточку";
        switch (n.kind) {
            case "CHECK_PLACE" -> {
                if (e == null) return null;
                List<String> pr = en.stayProblems(e.tab, e.sex, e.shift, e.camp, live.bedCode);
                String pair = en.pairMismatch(e.tab, e.sex, live.bedCode);
                if (pr.isEmpty() && pair == null) return null;
                if (pr.isEmpty()) {
                    Employee pe = state.employees.findById(pair).orElse(null);
                    m.put("problem", "Само место " + live.bedCode + " подходит. Но за ним же закреплён сменщик " + who(pe == null ? null : pe.fio, pair)
                            + " — " + (pe != null && "F".equals(pe.sex) ? "женщина" : "мужчина") + ": жить на этом месте он не сможет");
                    m.put("advice", "Снимите закрепление сменщика с этого места. Когда он приедет, система подберёт ему место по правилам");
                    m.put("action", action("UNPIN", "Снять закрепление сменщика", null, null));
                    return m;
                }
                m.put("problem", "Живёт на месте " + live.bedCode + ", и оно больше не подходит: " + String.join("; ", pr));
                Item sug = en.suggest("EMPLOYEE", e.tab, e.fio, e.sex, e.shift, e.camp, e.department, e.position, e.category, state.today(), live.plannedOut);
                Option best = null;
                for (Option o : sug.options) {
                    if (o.bed == null || o.bed.equals(live.bedCode) || busy(o.bed, e.tab)) continue;
                    if (best == null || (!best.violations.isEmpty() && o.violations.isEmpty())) best = o;
                }
                if (best == null) {
                    m.put("advice", "Свободного подходящего места сейчас нет" + (sug.hints.isEmpty() ? "" : " (" + String.join("; ", sug.hints) + ")")
                            + ". Откройте карточку и выберите место вручную, либо оставьте как есть до ближайшего выезда");
                    m.put("action", action("OPEN", open, null, null));
                } else {
                    m.put("advice", best.violations.isEmpty()
                            ? "Переселить на место " + best.bed + " (корпус " + best.building + "): там все правила соблюдены"
                            : "Места строго по правилам сейчас нет. Ближайший вариант — " + best.bed + " (корпус " + best.building + "), отступления: "
                                    + String.join("; ", best.violations));
                    m.put("action", action("MOVE", "Переселить на " + best.bed, best.bed, null));
                }
            }
            case "REMOVED_ARRIVAL" -> {
                m.put("problem", "По таблице он не приезжает, а в базе проживает на месте " + live.bedCode + " с " + day(live.dateIn));
                m.put("advice", "Если человек не приехал — выселите его, место освободится. Если приехал и живёт — оставьте как есть и попросите кадры вернуть строку в таблицу");
                m.put("action", action("OPEN", open, null, null));
            }
            case "ADDED_DEPARTURE" -> {
                m.put("problem", "В базе он проживает на месте " + live.bedCode + ", выезд по плану " + day(live.plannedOut));
                m.put("advice", "Выселите его, когда уедет. До этого место числится занятым и никому другому не достанется");
                m.put("action", action("OPEN", open, null, null));
            }
            case "REMOVED_DEPARTURE" -> {
                List<Stay> hist = state.stays.findByPersonIdOrderByDateInDesc(n.personId);
                Stay last = hist.isEmpty() ? null : hist.get(0);
                if (last == null) return null;
                m.put("bed", last.bedCode);
                m.put("problem", "По таблице он остаётся, а в базе уже выселен с места " + last.bedCode + " " + day(last.actualOut));
                boolean free = !busy(last.bedCode, n.personId) && en.hardCheck(n.personId, e == null ? null : e.sex, last.bedCode) == null;
                if (free) {
                    m.put("advice", "Заселить обратно на место " + last.bedCode + ": оно свободно");
                    m.put("action", action("PLACE", "Заселить обратно на " + last.bedCode, last.bedCode, null));
                } else {
                    m.put("advice", "Прежнее место " + last.bedCode + " уже занято. Откройте карточку: система предложит другие места");
                    m.put("action", action("OPEN", open, null, null));
                }
            }
            default -> { return null; }
        }
        return m;
    }

    /** Вопросы «место не подходит», которые решились сами (человека переселили, данные в таблице вернули), закрываются без участия человека. */
    @Transactional
    public int sweepNotes() {
        List<SyncNote> open = notes.findByDoneAtIsNullOrderByIdDesc().stream().filter(x -> "CHECK_PLACE".equals(x.kind)).toList();
        if (open.isEmpty()) return 0;
        Engine en = engine();
        int k = 0;
        for (SyncNote n : open) {
            Stay live = living(n.personId);
            Employee e = state.employees.findById(n.personId).orElse(null);
            String why = live == null ? "человек больше не проживает"
                    : e != null && en.stayProblems(e.tab, e.sex, e.shift, e.camp, live.bedCode).isEmpty() && en.pairMismatch(e.tab, e.sex, live.bedCode) == null
                    ? "место " + live.bedCode + " подходит" : null;
            if (why == null) continue;
            n.doneAt = Instant.now(); n.doneBy = "Система";
            notes.save(n);
            state.log("Система", "Вопрос по правке из таблицы закрыт сам", who(n.fio, n.personId) + ": " + head(n.text).toLowerCase() + " — " + why);
            k++;
        }
        return k;
    }

    /** Сменщик другого пола закреплён за тем же местом: закрепление снимается, место ему подберётся при заезде. */
    @Transactional
    public void unpinPartner(Long id, String actor) {
        SyncNote n = notes.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Запись не найдена"));
        Stay live = living(n.personId);
        Employee e = state.employees.findById(n.personId).orElse(null);
        if (live == null || e == null) throw new ResponseStatusException(HttpStatus.CONFLICT, "Человек сейчас не проживает");
        Bed bed = state.beds.findById(live.bedCode).orElseThrow();
        String pair = n.personId.equals(bed.ownerA) ? bed.ownerB : n.personId.equals(bed.ownerB) ? bed.ownerA : null;
        Employee pe = pair == null ? null : state.employees.findById(pair).orElse(null);
        if (pe == null || pe.sex == null || pe.sex.equals(e.sex)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Закрепление уже в порядке");
        if (pair.equals(bed.ownerA)) bed.ownerA = null; else bed.ownerB = null;
        state.beds.save(bed);
        state.log(actor, "Закрепление места снято", who(pe.fio, pair) + " больше не закреплён за местом " + bed.code + ": на нём живёт "
                + who(e.fio, e.tab) + " (пол " + ruSex(e.sex) + "). Место ему подберётся при заезде");
    }

    @Transactional
    public void closeNote(Long id, String actor) {
        SyncNote n = notes.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Запись не найдена"));
        if (n.doneAt != null) return;
        n.doneAt = Instant.now(); n.doneBy = actor;
        notes.save(n);
        state.log(actor, "Правка из таблицы разобрана", who(n.fio, n.personId) + ": " + n.text);
    }

    public void clearNotes() { notes.deleteAllInBatch(); }

    private String write(Object o) {
        try { return json.writeValueAsString(o); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private <T> T read(String s, Class<T> type) {
        try { return json.readValue(s, type); } catch (Exception e) { throw new IllegalStateException("Повреждены сохранённые данные расселения", e); }
    }

    private static String sha(byte[] b) {
        try {
            StringBuilder sb = new StringBuilder();
            for (byte x : MessageDigest.getInstance("SHA-256").digest(b)) sb.append(String.format("%02x", x));
            return sb.toString();
        } catch (Exception e) { return null; }
    }
}
