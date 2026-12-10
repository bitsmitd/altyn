package kg.altyn.camp.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import kg.altyn.camp.domain.Entities.*;
import kg.altyn.camp.domain.Repos.*;
import kg.altyn.camp.engine.Model.Item;
import kg.altyn.camp.engine.Model.Option;
import kg.altyn.camp.engine.Norm;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Движение заявок и просьб между людьми:
 * история изменений заявки, работа службы над заявкой, просьбы жильцов о переселении, лента событий для руководителя,
 * расшифровка голосовых сообщений локальной моделью (если она запущена).
 */
@Service
public class FlowService {
    private static final Logger log = LoggerFactory.getLogger(FlowService.class);
    /** Не больше двух просьб о переселении за 30 дней; причина «здоровье» в лимит не входит. */
    static final int REQUEST_LIMIT = 2;
    static final int REQUEST_DAYS = 30;
    static final Map<String, String> REASONS = new LinkedHashMap<>();
    /** Виды просьб коменданту. Переселение — один из них; лимит и варианты мест относятся только к нему. */
    static final Map<String, String> KINDS = new LinkedHashMap<>();
    private static String kindOf(MoveRequest r) { return r.kind == null ? "MOVE" : r.kind; }
    private static boolean isMove(MoveRequest r) { return "MOVE".equals(kindOf(r)); }
    /** Как просьба называется в журнале и сообщениях. */
    private static String title(MoveRequest r) { return isMove(r) ? "Просьба о переселении" : "Просьба коменданту (" + KINDS.get(kindOf(r)).toLowerCase(Locale.ROOT) + ")"; }
    static {
        REASONS.put("SHIFT", "Сосед работает в другую смену, не высыпаюсь");
        REASONS.put("HEALTH", "Здоровье");
        REASONS.put("CREW", "Хочу жить со своей бригадой");
        REASONS.put("CONFLICT", "Конфликт с соседями");
        REASONS.put("ROOM", "Проблема с комнатой");
        REASONS.put("OTHER", "Другое");
        KINDS.put("MOVE", "Переселение");
        KINDS.put("LINEN", "Бельё и постель");
        KINDS.put("CLEAN", "Уборка в комнате");
        KINDS.put("STAY", "Сроки проживания");
        KINDS.put("DATA", "Исправление данных");
        KINDS.put("OTHER", "Другое");
    }

    final StateService state; final ExtraService extra; final RoomService rooms; final MoveRequestRepo requests; final ObjectMapper json;
    @org.springframework.beans.factory.annotation.Autowired PhotoService photos;
    @Value("${app.stt.url:}") String sttUrl;
    @Value("${app.stt.lang:ru}") String sttLang;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "stt"); t.setDaemon(true); return t; });
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    public FlowService(StateService state, ExtraService extra, RoomService rooms, MoveRequestRepo requests, ObjectMapper json) {
        this.state = state; this.extra = extra; this.rooms = rooms; this.requests = requests; this.json = json;
    }

    private static ResponseStatusException bad(String m) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, m); }
    private static ResponseStatusException no(String m) { return new ResponseStatusException(HttpStatus.FORBIDDEN, m); }
    private static String str(Object o) { String s = o == null ? null : String.valueOf(o).trim(); return s == null || s.isEmpty() ? null : s; }

    // ================================================================ история заявки

    private void history(Ticket t, String who, String what) {
        List<Map<String, Object>> h = new ArrayList<>();
        try { if (t.history != null) h = json.readValue(t.history, new TypeReference<List<Map<String, Object>>>() {}); } catch (Exception ignored) { }
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("ts", Instant.now().toString()); e.put("who", who); e.put("what", what);
        h.add(e);
        try { t.history = json.writeValueAsString(h); } catch (Exception ignored) { }
    }

    private Ticket ticket(Long id) {
        return state.tickets.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Заявка не найдена"));
    }

    /** Вызывается сразу после создания заявки: первая запись истории, событие для ленты, расшифровка голоса. */
    @Transactional
    public Map<String, Object> created(Long id) {
        Ticket t = ticket(id);
        history(t, t.fio, "Создана: " + ExtraService.CATEGORY.get(t.category).toLowerCase()
                + (t.photo != null ? ", с фото" : "") + (t.audio != null ? ", с голосовым" : "") + (t.unlivable ? ", в комнате нельзя жить" : ""));
        state.tickets.save(t);
        state.log(t.fio, "Заявка о поломке создана", "№" + t.id + ", " + t.roomCode + ", " + ExtraService.CATEGORY.get(t.category).toLowerCase()
                + (t.unlivable ? ". Жилец сообщил, что в комнате нельзя жить" : ""));
        if (t.audio != null) transcribe(t.id);
        if (t.photo != null) photos.analyze(t.id);
        return extra.view(t);
    }

    /** Автор дополняет или исправляет заявку. Что именно изменилось и когда — остаётся в истории. */
    @Transactional
    public Map<String, Object> editTicket(Long id, Map<String, Object> body, String personId) {
        Ticket t = ticket(id);
        if (t.personId == null || !t.personId.equals(personId)) throw no("Изменить можно только свою заявку");
        if ("DONE".equals(t.status)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Заявка уже закрыта. Если поломка осталась, ответьте «Нет» на вопрос «Всё в порядке?»");
        List<String> changed = new ArrayList<>();
        String category = str(body.get("category"));
        if (category != null && ExtraService.CATEGORY.containsKey(category) && !category.equals(t.category)) {
            changed.add("вид поломки: " + ExtraService.CATEGORY.get(t.category).toLowerCase() + " → " + ExtraService.CATEGORY.get(category).toLowerCase());
            t.category = category;
        }
        if (body.containsKey("text")) {
            String text = str(body.get("text"));
            if (text != null && text.length() > 900) text = text.substring(0, 900);
            if (!Objects.equals(text, t.text)) { changed.add(text == null ? "текст убран" : "текст: «" + text + "»"); t.text = text; }
        }
        boolean newPhoto = false;
        String photo = str(body.get("photo"));
        if (photo != null && photo.startsWith("data:image/") && photo.length() < 3_000_000 && !photo.equals(t.photo)) {
            changed.add(t.photo == null ? "добавлено фото" : "фото заменено"); t.photo = photo;
            t.photoNote = null; t.photoCategory = null; t.photoUrgent = null; t.photoState = null; newPhoto = true;
        }
        String audio = str(body.get("audio"));
        boolean newAudio = false;
        if (audio != null && (audio.startsWith("data:audio/") || audio.startsWith("data:video/webm") || audio.startsWith("data:video/mp4"))
                && audio.length() < 4_000_000 && !audio.equals(t.audio)) {
            changed.add(t.audio == null ? "добавлено голосовое" : "голосовое заменено"); t.audio = audio; t.transcript = null; t.sttState = null; newAudio = true;
        }
        if (body.containsKey("unlivable")) {
            boolean u = Boolean.TRUE.equals(body.get("unlivable"));
            if (u != t.unlivable) { changed.add(u ? "в комнате нельзя жить" : "в комнате жить можно"); t.unlivable = u; }
        }
        if (changed.isEmpty()) return extra.view(t);
        t.editedAt = Instant.now();
        history(t, t.fio, "Изменена: " + String.join("; ", changed));
        state.tickets.save(t);
        state.log(t.fio, "Заявка о поломке изменена", "№" + t.id + ", " + t.roomCode + ": " + String.join("; ", changed));
        if (newAudio) transcribe(t.id);
        if (newPhoto) photos.analyze(t.id);
        return extra.view(t);
    }

    /** Запись в историю о действии коменданта (передача, закрытие). */
    @Transactional
    public void note(Long id, String who, String what) {
        Ticket t = ticket(id);
        history(t, who, what);
        state.tickets.save(t);
    }

    // ================================================================ служба

    /** Служба, к которой относится сотрудник по своему подразделению, или null. */
    public String serviceOf(Employee e) {
        if (e == null || e.department == null) return null;
        for (String s : new LinkedHashSet<>(ExtraService.SERVICE.values()))
            if (e.department.equals(s) || e.department.startsWith(s)) return s;
        return null;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> serviceTickets(String service) {
        List<Map<String, Object>> open = new ArrayList<>(), done = new ArrayList<>();
        for (Ticket t : state.tickets.findAllByOrderByIdDesc()) {
            if (service == null || !service.equals(t.service)) continue;
            if ("DONE".equals(t.status)) { if (done.size() < 10) done.add(extra.view(t)); } else open.add(extra.view(t));
        }
        open.addAll(done);
        return open;
    }

    @Transactional
    public Map<String, Object> take(Long id, AuthSession s) {
        Ticket t = ticket(id);
        if (s.service == null || !s.service.equals(t.service)) throw no("Заявка передана другой службе");
        if (!"ASSIGNED".equals(t.status)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Заявка уже закрыта или ещё не передана");
        if (s.personId != null && s.personId.equals(t.workerId)) return extra.view(t);
        if (t.workerId != null && !t.workerId.equals(s.personId)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Заявку уже взял в работу: " + t.workerName);
        t.workerId = s.personId; t.workerName = s.name; t.takenAt = Instant.now();
        history(t, s.name, "Взял в работу (" + t.service + ")");
        state.tickets.save(t);
        if (t.personId != null) state.notify(t.personId, "Заявку по комнате " + t.roomCode + " взял в работу: " + s.name + " (" + t.service + ").");
        state.log(s.name, "Заявка о поломке в работе", "№" + t.id + ", " + t.roomCode + ", " + t.service);
        return extra.view(t);
    }

    /** Мастер взял заявку по ошибке или не может сделать: возвращает её службе, жилец узнаёт. */
    @Transactional
    public Map<String, Object> untake(Long id, AuthSession s) {
        Ticket t = ticket(id);
        if (s.personId == null || !s.personId.equals(t.workerId)) throw no("Вернуть можно только заявку, которую взяли вы");
        if ("DONE".equals(t.status)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Заявка уже закрыта");
        t.workerId = null; t.workerName = null; t.takenAt = null;
        history(t, s.name, "Вернул заявку службе");
        state.tickets.save(t);
        if (t.personId != null) state.notify(t.personId, "Заявка по комнате " + t.roomCode + " снова ждёт мастера (" + t.service + ").");
        state.log(s.name, "Заявка о поломке возвращена службе", "№" + t.id + ", " + t.roomCode + ", " + t.service);
        return extra.view(t);
    }

    /** Жилец отзывает свою заявку, пока её не передали службе (ошибся кнопкой или отправил дважды). */
    @Transactional
    public Map<String, Object> cancelTicket(Long id, String personId) {
        Ticket t = ticket(id);
        if (t.personId == null || !t.personId.equals(personId)) throw no("Отозвать можно только свою заявку");
        if (!"NEW".equals(t.status) || t.service != null) throw new ResponseStatusException(HttpStatus.CONFLICT, "Заявку уже передали службе. Если она не нужна, скажите коменданту");
        state.tickets.delete(t);
        state.log(t.fio, "Заявка о поломке отозвана жильцом", "№" + t.id + ", " + t.roomCode + ", " + ExtraService.CATEGORY.get(t.category).toLowerCase());
        return Map.of("ok", true);
    }

    @Transactional
    public Map<String, Object> serviceDone(Long id, AuthSession s) {
        Ticket t = ticket(id);
        if (s.service == null || !s.service.equals(t.service)) throw no("Заявка передана другой службе");
        if ("DONE".equals(t.status)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Заявка уже закрыта");
        if (t.workerId != null && !t.workerId.equals(s.personId)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Заявку делает " + t.workerName + ": закрыть её может только он или комендант");
        if (t.workerId == null) { t.workerId = s.personId; t.workerName = s.name; t.takenAt = Instant.now(); }
        history(t, s.name, "Отметил: сделано");
        state.tickets.save(t);
        return extra.doneTicket(id, s.name);
    }

    // ================================================================ просьбы о переселении

    // ================================================================ склад: проверка разрешений

    private Map<String, Object> permitView(MoveRequest r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("permit", r.permit); m.put("fio", r.fio); m.put("personId", r.personId); m.put("bed", r.fromBed);
        m.put("kind", kindOf(r)); m.put("kindName", KINDS.get(kindOf(r))); m.put("text", r.text);
        m.put("decidedBy", r.decidedBy); m.put("decidedAt", r.decidedAt);
        m.put("usedAt", r.permitUsedAt); m.put("usedBy", r.permitUsedBy);
        return m;
    }

    /** Номер набирают с экрана телефона: «0012-345», «0012 345» и «№0012345» — одно и то же. */
    private MoveRequest byPermit(String no) {
        String digits = no == null ? "" : no.replaceAll("\\D", "");
        if (digits.length() < 4) throw bad("Введите номер разрешения с экрана жильца");
        for (MoveRequest r : requests.findAllByOrderByIdDesc())
            if (r.permit != null && r.permit.replaceAll("\\D", "").equals(digits)) return r;
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Разрешения с таким номером нет. Сверьте номер с экраном жильца");
    }

    /** Последние разрешения коменданта: кладовщик видит, что ещё не выдано. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> permits() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (MoveRequest r : requests.findAllByOrderByIdDesc()) { if (out.size() >= 30) break; if (r.permit != null) out.add(permitView(r)); }
        return out;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> permit(String no) { return permitView(byPermit(no)); }

    /** Выдано по разрешению: отметка, запись в журнал и сообщение жильцу. Второй раз по тому же номеру нельзя. */
    @Transactional
    public Map<String, Object> usePermit(String no, String actor) {
        MoveRequest r = byPermit(no);
        if (r.permitUsedAt != null) throw new ResponseStatusException(HttpStatus.CONFLICT, "По этому разрешению уже выдано" + (r.permitUsedBy != null ? ": " + r.permitUsedBy : ""));
        r.permitUsedAt = Instant.now(); r.permitUsedBy = actor;
        requests.save(r);
        state.log(actor, "Выдано по разрешению коменданта", "№ " + r.permit + ": " + r.fio + " (" + r.personId + "), " + KINDS.get(kindOf(r)).toLowerCase(Locale.ROOT) + ", место " + r.fromBed);
        state.notify(r.personId, "По разрешению № " + r.permit + " на складе отмечено: выдано.");
        return permitView(r);
    }

    private Map<String, Object> view(MoveRequest r, boolean withOptions) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.id); m.put("personId", r.personId); m.put("fio", r.fio); m.put("fromBed", r.fromBed);
        m.put("kind", kindOf(r)); m.put("kindName", KINDS.get(kindOf(r)));
        m.put("reason", r.reason); m.put("reasonName", isMove(r) ? REASONS.getOrDefault(r.reason, "Другое") : null); m.put("text", r.text); m.put("wish", r.wish);
        m.put("status", r.status); m.put("answer", r.answer); m.put("toBed", r.toBed);
        m.put("audio", r.audio); m.put("transcript", r.transcript); m.put("editedAt", r.editedAt);
        m.put("createdAt", r.createdAt); m.put("decidedAt", r.decidedAt); m.put("decidedBy", r.decidedBy);
        List<Map<String, Object>> th = thread(r);
        m.put("thread", th); m.put("permit", r.permit); m.put("permitUsedAt", r.permitUsedAt);
        // Чей ход: последнее слово за комендантом — ждём жильца, и наоборот.
        String last = th.isEmpty() ? null : String.valueOf(th.get(th.size() - 1).get("from"));
        m.put("waiting", "worker".equals(last) ? "commandant" : "commandant".equals(last) && "NEW".equals(r.status) ? "worker" : null);
        if (withOptions && "NEW".equals(r.status)) {
            if (isMove(r)) try {
                Item sug = rooms.suggest(r.personId);
                List<Option> opts = new ArrayList<>(sug.options);
                // Если человек назвал комнату, варианты из неё идут первыми.
                if (r.wish != null) opts.sort(Comparator.comparing((Option o) -> o.room != null && r.wish.toUpperCase(Locale.ROOT).contains(o.room) ? 0 : 1));
                m.put("options", opts.size() > 4 ? opts.subList(0, 4) : opts);
            } catch (Exception e) { m.put("options", List.of()); }
            Employee e = state.employees.findById(r.personId).orElse(null);
            if (e != null) { m.put("department", e.department); m.put("shift", e.shift); }
            // «Сосед работает в другую смену»: система сама сверяет, кто живёт в комнате, чтобы комендант не шёл проверять.
            if (isMove(r) && "SHIFT".equals(r.reason) && e != null) {
                Stay st = state.stays.findFirstByPersonIdAndActualOutIsNull(r.personId).orElse(null);
                List<String> other = new ArrayList<>(); int same = 0;
                if (st != null) for (Stay x : state.stays.findByRoomCodeAndActualOutIsNull(st.roomCode)) {
                    if (x.personId.equals(r.personId)) continue;
                    Employee o = state.employees.findById(x.personId).orElse(null);
                    if (o == null || o.shift == null) continue;
                    if (o.shift.equals(e.shift)) same++; else other.add(o.fio + " — " + ("DAY".equals(o.shift) ? "дневная" : "ночная"));
                }
                m.put("check", !other.isEmpty() ? "Проверка системы: жалоба подтверждается. В комнате живёт другая смена: " + String.join(", ", other)
                        : same > 0 ? "Проверка системы: по данным все соседи в той же смене (" + ("DAY".equals(e.shift) ? "дневная" : "ночная") + "). Возможно, сосед работает не по графику — уточните у человека"
                        : "Проверка системы: соседей в комнате сейчас нет");
                m.put("checkOk", !other.isEmpty());
            }
            if ("STAY".equals(kindOf(r))) {
                Stay st = state.stays.findFirstByPersonIdAndActualOutIsNull(r.personId).orElse(null);
                if (st != null) m.put("plannedOut", st.plannedOut);
            }
            m.put("earlier", requests.findByPersonIdOrderByIdDesc(r.personId).size() - 1);
        }
        return m;
    }

    /** Сколько просьб человек ещё может подать и почему. */
    @Transactional(readOnly = true)
    public Map<String, Object> requestsOf(String person) {
        List<MoveRequest> all = requests.findByPersonIdOrderByIdDesc(person);
        Instant since = Instant.now().minus(Duration.ofDays(REQUEST_DAYS));
        long used = all.stream().filter(r -> isMove(r) && r.createdAt.isAfter(since) && !"HEALTH".equals(r.reason) && !"CANCELLED".equals(r.status)).count();
        boolean open = all.stream().anyMatch(r -> "NEW".equals(r.status));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("list", all.stream().limit(8).map(r -> view(r, false)).toList());
        m.put("kinds", KINDS);
        m.put("limit", REQUEST_LIMIT); m.put("days", REQUEST_DAYS); m.put("used", used); m.put("open", open);
        m.put("reasons", REASONS);
        return m;
    }

    @Transactional
    public Map<String, Object> createRequest(String person, String kind, String reason, String text, String wish, String audio) {
        if (kind == null) kind = "MOVE";
        if (!KINDS.containsKey(kind)) throw bad("Выберите, о чём просьба");
        if (!"MOVE".equals(kind)) return createOther(person, kind, text, audio);
        Stay st = state.stays.findFirstByPersonIdAndActualOutIsNull(person)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Сейчас вы не проживаете в лагере"));
        if (reason == null || !REASONS.containsKey(reason)) throw bad("Выберите причину");
        List<MoveRequest> all = requests.findByPersonIdOrderByIdDesc(person);
        if (all.stream().anyMatch(r -> isMove(r) && "NEW".equals(r.status)))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "У вас уже есть просьба о переселении, по которой комендант ещё не ответил");
        Instant since = Instant.now().minus(Duration.ofDays(REQUEST_DAYS));
        long used = all.stream().filter(r -> isMove(r) && r.createdAt.isAfter(since) && !"HEALTH".equals(r.reason) && !"CANCELLED".equals(r.status)).count();
        if (!"HEALTH".equals(reason) && used >= REQUEST_LIMIT)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "За " + REQUEST_DAYS + " дней можно подать " + REQUEST_LIMIT
                    + " просьбы о переселении, вы уже подали " + used + ". По причине «Здоровье» просьба принимается без ограничения");
        MoveRequest r = new MoveRequest();
        r.personId = person; r.fio = st.fio; r.fromBed = st.bedCode; r.reason = reason; r.kind = "MOVE";
        r.text = text == null ? null : text.length() > 500 ? text.substring(0, 500) : text;
        r.wish = wish == null ? null : wish.length() > 60 ? wish.substring(0, 60) : wish;
        r.createdAt = Instant.now();
        if (okAudio(audio)) r.audio = audio;
        requests.save(r);
        if (r.audio != null) transcribeRequest(r.id);
        state.log(st.fio, "Просьба о переселении", "№" + r.id + ", сейчас " + st.bedCode + ". Причина: " + REASONS.get(reason)
                + (r.text != null ? " — " + r.text : "") + (r.wish != null ? ". Хочет: " + r.wish : "") + (r.audio != null ? ". С голосовым" : ""));
        return view(r, false);
    }

    /** Просьба не про переселение: бельё, уборка, сроки, другое. Лимита нет, но по одному виду — одна открытая просьба. */
    private Map<String, Object> createOther(String person, String kind, String text, String audio) {
        Stay st = state.stays.findFirstByPersonIdAndActualOutIsNull(person).orElse(null);
        // Исправить свои данные можно и не проживая в лагере: ошибка в справочнике от заселения не зависит.
        if (st == null && !"DATA".equals(kind)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Сейчас вы не проживаете в лагере");
        String fio = st != null ? st.fio : state.employees.findById(person).map(x -> x.fio).orElse(person);
        String bed = st != null ? st.bedCode : "не проживает";
        for (MoveRequest x : requests.findByPersonIdOrderByIdDesc(person))
            if ("NEW".equals(x.status) && kind.equals(kindOf(x)))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Такая просьба уже отправлена, комендант ещё не ответил. Её можно изменить");
        boolean voice = okAudio(audio);
        if (("OTHER".equals(kind) || "STAY".equals(kind) || "DATA".equals(kind)) && text == null && !voice) throw bad("Напишите или скажите голосом, что нужно");
        MoveRequest r = new MoveRequest();
        r.personId = person; r.fio = fio; r.fromBed = bed; r.kind = kind;
        r.text = text == null ? null : text.length() > 500 ? text.substring(0, 500) : text;
        r.createdAt = Instant.now();
        if (voice) r.audio = audio;
        requests.save(r);
        if (r.audio != null) transcribeRequest(r.id);
        state.log(fio, title(r), "№" + r.id + ", место " + bed + (r.text != null ? ". " + r.text : "") + (r.audio != null ? ". С голосовым" : ""));
        return view(r, false);
    }

    private static boolean okAudio(String a) {
        return a != null && (a.startsWith("data:audio/") || a.startsWith("data:video/webm") || a.startsWith("data:video/mp4")) && a.length() < 4_000_000;
    }

    /** Жилец правит свою просьбу, пока комендант не ответил. Лимит при этом не тратится. */
    @Transactional
    public Map<String, Object> editRequest(Long id, String person, Map<String, String> body) {
        MoveRequest r = requests.findById(id).orElseThrow(() -> bad("Просьба не найдена"));
        if (!r.personId.equals(person)) throw no("Это чужая просьба");
        if (!"NEW".equals(r.status)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Комендант уже ответил на эту просьбу");
        List<String> changed = new ArrayList<>();
        String reason = str(body.get("reason"));
        if (isMove(r) && reason != null && REASONS.containsKey(reason) && !reason.equals(r.reason)) {
            // Сменить причину на «не здоровье» можно, только если лимит это позволяет.
            if ("HEALTH".equals(r.reason)) {
                Instant since = Instant.now().minus(Duration.ofDays(REQUEST_DAYS));
                long used = requests.findByPersonIdOrderByIdDesc(person).stream().filter(x -> isMove(x) && !x.id.equals(r.id) && x.createdAt.isAfter(since)
                        && !"HEALTH".equals(x.reason) && !"CANCELLED".equals(x.status)).count();
                if (used >= REQUEST_LIMIT) throw new ResponseStatusException(HttpStatus.CONFLICT, "Лимит просьб исчерпан: причину «Здоровье» сменить нельзя");
            }
            changed.add("причина: " + REASONS.get(r.reason) + " → " + REASONS.get(reason)); r.reason = reason;
        }
        if (body.containsKey("text")) {
            String text = str(body.get("text")); if (text != null && text.length() > 500) text = text.substring(0, 500);
            if (!Objects.equals(text, r.text)) { changed.add(text == null ? "текст убран" : "текст: «" + text + "»"); r.text = text; }
        }
        if (body.containsKey("wish")) {
            String wish = str(body.get("wish")); if (wish != null && wish.length() > 60) wish = wish.substring(0, 60);
            if (!Objects.equals(wish, r.wish)) { changed.add(wish == null ? "пожелание убрано" : "хочет: " + wish); r.wish = wish; }
        }
        String audio = str(body.get("audio"));
        boolean newAudio = okAudio(audio) && !audio.equals(r.audio);
        if (newAudio) { changed.add(r.audio == null ? "добавлено голосовое" : "голосовое заменено"); r.audio = audio; r.transcript = null; }
        if (changed.isEmpty()) return view(r, false);
        r.editedAt = Instant.now();
        requests.save(r);
        state.log(r.fio, title(r) + " изменена", "№" + r.id + ": " + String.join("; ", changed));
        if (newAudio) transcribeRequest(r.id);
        return view(r, false);
    }

    /** Отправляет запись локальной модели речи и возвращает текст (или null). */
    private String recognize(String dataUrl) throws Exception {
        int comma = dataUrl.indexOf(',');
        String head = dataUrl.substring(0, comma);
        byte[] bytes = Base64.getDecoder().decode(dataUrl.substring(comma + 1));
        String ext = head.contains("mp4") || head.contains("m4a") || head.contains("aac") ? "m4a" : head.contains("ogg") ? "ogg"
                : head.contains("wav") ? "wav" : head.contains("mpeg") || head.contains("mp3") ? "mp3" : "webm";
        String boundary = "----altyn" + System.nanoTime();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        for (String[] f : new String[][]{{"response_format", "json"}, {"language", sttLang}, {"temperature", "0.0"}})
            body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + f[0] + "\"\r\n\r\n" + f[1] + "\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"voice." + ext
                + "\"\r\nContent-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(bytes);
        body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpRequest rq = HttpRequest.newBuilder(URI.create(sttUrl.replaceAll("/+$", "") + "/inference"))
                .timeout(Duration.ofSeconds(120)).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build();
        HttpResponse<String> rs = http.send(rq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        String text = rs.statusCode() == 200 ? str(json.readTree(rs.body()).path("text").asText(null)) : null;
        return text == null ? null : text.replaceAll("\\s+", " ").trim();
    }

    public void transcribeRequest(Long id) {
        if (!sttOn()) return;
        worker.submit(() -> {
            try {
                MoveRequest r = requests.findById(id).orElse(null);
                if (r == null || r.audio == null) return;
                String text = recognize(r.audio);
                MoveRequest fresh = requests.findById(id).orElse(null);
                if (text == null || fresh == null || !Objects.equals(fresh.audio, r.audio)) return;
                fresh.transcript = text; requests.save(fresh);
            } catch (Exception e) { log.info("Расшифровка голосового к просьбе не выполнена: {}", e.toString()); }
        });
    }

    @Transactional
    public Map<String, Object> cancelRequest(Long id, String person) {
        MoveRequest r = requests.findById(id).orElseThrow(() -> bad("Просьба не найдена"));
        if (!r.personId.equals(person)) throw no("Это чужая просьба");
        if (!"NEW".equals(r.status)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Комендант уже ответил на эту просьбу");
        r.status = "CANCELLED"; r.decidedAt = Instant.now();
        requests.save(r);
        state.log(r.fio, title(r) + " отозвана", "№" + r.id);
        return view(r, false);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> allRequests() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (MoveRequest r : requests.findAllByOrderByIdDesc()) { if (out.size() >= 80) break; out.add(view(r, true)); }
        return out;
    }

    /** Комендант одобряет (с местом) или отказывает (с ответом). Переселение идёт через обычную проверку правил. */
    @Transactional
    public Map<String, Object> decide(Long id, String bed, String answer, boolean done, String actor) { return decide(id, bed, answer, done, actor, null, false); }

    private List<Map<String, Object>> thread(MoveRequest r) {
        if (r.thread == null) return new ArrayList<>();
        try { return json.readValue(r.thread, new TypeReference<List<Map<String, Object>>>() {}); } catch (Exception e) { return new ArrayList<>(); }
    }

    /**
     * Переписка по просьбе. Комендант может уточнить или ответить, не закрывая просьбу; жилец отвечает с телефона.
     * После решения писать можно ещё три дня: вдруг на складе не выдали или ответ непонятен.
     */
    @Transactional
    public Map<String, Object> say(Long id, String person, String actor, boolean commandant, String text) {
        MoveRequest r = requests.findById(id).orElseThrow(() -> bad("Просьба не найдена"));
        if (!commandant && !r.personId.equals(person)) throw no("Это чужая просьба");
        text = str(text);
        if (text == null) throw bad("Напишите сообщение");
        if (text.length() > 400) text = text.substring(0, 400);
        if ("CANCELLED".equals(r.status)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Просьба отозвана");
        if (!"NEW".equals(r.status) && (r.decidedAt == null || r.decidedAt.isBefore(Instant.now().minus(java.time.Duration.ofDays(3)))))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Просьба закрыта больше трёх дней назад. Отправьте новую");
        List<Map<String, Object>> th = thread(r);
        if (th.size() >= 60) throw new ResponseStatusException(HttpStatus.CONFLICT, "В переписке слишком много сообщений. Отправьте новую просьбу");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("from", commandant ? "commandant" : "worker"); m.put("name", commandant ? actor : r.fio); m.put("text", text); m.put("ts", Instant.now().toString());
        th.add(m);
        try { r.thread = json.writeValueAsString(th); } catch (Exception e) { throw bad("Сообщение не сохранено"); }
        requests.save(r);
        String what = KINDS.get(kindOf(r)).toLowerCase(Locale.ROOT);
        if (commandant) {
            state.notify(r.personId, "Комендант написал по вашей просьбе (" + what + "): " + text);
            state.log(actor, "Ответ жильцу по просьбе", "№" + r.id + ", " + r.fio + ": " + text);
        } else state.log(r.fio, "Жилец написал по просьбе", "№" + r.id + " (" + what + "): " + text);
        return view(r, false);
    }

    /** То же, но для просьбы о сроках комендант может сразу поставить новую дату выезда, а для остальных — выдать разрешение. */
    @Transactional
    public Map<String, Object> decide(Long id, String bed, String answer, boolean done, String actor, java.time.LocalDate newOut, boolean permit) {
        // Ответ хранится в поле на 600 знаков, а к нему ещё дописываются дата выезда и номер разрешения.
        if (answer != null && answer.length() > 400) answer = answer.substring(0, 400);
        MoveRequest r = requests.findById(id).orElseThrow(() -> bad("Просьба не найдена"));
        if (!"NEW".equals(r.status)) throw new ResponseStatusException(HttpStatus.CONFLICT, "По этой просьбе уже есть решение");
        r.decidedAt = Instant.now(); r.decidedBy = actor; r.answer = answer;
        if (!isMove(r)) {
            // Бельё, уборка, сроки, другое: комендант отмечает «выполнено» или отказывает с ответом.
            String what = KINDS.get(kindOf(r)).toLowerCase(Locale.ROOT);
            if (done) {
                if ("STAY".equals(kindOf(r)) && newOut != null) {
                    Stay st = state.stays.findFirstByPersonIdAndActualOutIsNull(r.personId)
                            .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Человек сейчас не проживает: дату выезда менять не у кого"));
                    if (!newOut.isAfter(state.today())) throw bad("Дата выезда должна быть позже сегодняшней");
                    java.time.LocalDate was = st.plannedOut;
                    st.plannedOut = newOut;
                    state.stays.save(st);
                    String ch = "Дата выезда: " + (was == null ? "не была указана" : kg.altyn.camp.engine.Norm.ruDate(was)) + " → " + kg.altyn.camp.engine.Norm.ruDate(newOut) + ".";
                    answer = answer == null ? ch : ch + " " + answer; r.answer = answer;
                    state.log(actor, "Дата выезда изменена по просьбе жильца", st.fio + " (" + r.personId + "): " + ch);
                }
                r.status = "APPROVED";
                if (permit) {
                    // Номер разрешения: его видно у жильца на экране и у коменданта в решённых просьбах.
                    r.permit = String.format("%04d-%03d", r.id, java.util.concurrent.ThreadLocalRandom.current().nextInt(1000));
                    String p = "Разрешение № " + r.permit + ": покажите его на складе.";
                    answer = answer == null ? p : answer + " " + p; r.answer = answer;
                }
                if (answer == null) { answer = "Просьба выполнена."; r.answer = answer; }
                state.log(actor, "Просьба жильца выполнена", "№" + r.id + ", " + r.fio + ", " + r.fromBed + ": " + what + (answer != null ? ". Ответ: " + answer : ""));
                state.notify(r.personId, "Ваша просьба выполнена: " + what + "." + (answer != null ? " " + answer : ""));
            } else {
                if (answer == null) throw bad("Напишите, почему отказано: человек увидит ответ");
                r.status = "REJECTED";
                state.log(actor, "Просьба жильца отклонена", "№" + r.id + ", " + r.fio + ": " + what + ". Ответ: " + answer);
                state.notify(r.personId, "По вашей просьбе (" + what + ") отказано. " + answer);
            }
            requests.save(r);
            return view(r, false);
        }
        if (done && bed == null) {
            // Вопрос решён иначе: поговорили с соседом, человека переселили через карту комнат, сосед уехал.
            // Просьба закрывается с объяснением, само переселение здесь не выполняется.
            if (answer == null) throw bad("Напишите, как решён вопрос: жилец увидит ответ");
            r.status = "APPROVED";
            String now = state.stays.findFirstByPersonIdAndActualOutIsNull(r.personId).map(s -> s.bedCode).orElse(null);
            if (now != null && !now.equals(r.fromBed)) r.toBed = now;
            requests.save(r);
            state.log(actor, "Просьба о переселении решена иначе", "№" + r.id + ", " + r.fio + ", " + r.fromBed + (r.toBed != null ? " → " + r.toBed : "") + ". Ответ: " + answer);
            state.notify(r.personId, "Ваша просьба о переселении решена. " + answer);
            return view(r, false);
        }
        if (bed != null) {
            Map<String, Object> mv = rooms.move(r.personId, bed, actor);
            r.status = "APPROVED"; r.toBed = bed;
            Object v = mv.get("violations");
            // Жилец всегда видит, почему решено именно так: если комендант не написал сам, причину подставляет система.
            if (answer == null) {
                answer = v instanceof List && !((List<?>) v).isEmpty() ? "Свободного места строго по правилам не было, выбрано ближайшее подходящее."
                        : "Место подобрано по правилам: ваш корпус и ваша смена.";
                r.answer = answer;
            }
            state.log(actor, "Просьба о переселении одобрена", "№" + r.id + ", " + r.fio + ": " + r.fromBed + " → " + bed + ". Причина: " + REASONS.get(r.reason)
                    + (v instanceof List && !((List<?>) v).isEmpty() ? ". Отступления от правил: " + v : ""));
            state.notify(r.personId, "Ваша просьба о переселении одобрена. Новое место: " + bed + "." + (answer != null ? " " + answer : ""));
        } else {
            if (answer == null) throw bad("Напишите, почему отказано: человек увидит ответ");
            r.status = "REJECTED";
            state.log(actor, "Просьба о переселении отклонена", "№" + r.id + ", " + r.fio + ". Ответ: " + answer);
            state.notify(r.personId, "В переселении отказано. " + answer);
        }
        requests.save(r);
        return view(r, false);
    }

    // ================================================================ выселение

    static final Map<String, String> OUT_REASONS = new LinkedHashMap<>();
    static {
        OUT_REASONS.put("END", "Конец вахты");
        OUT_REASONS.put("SICK", "Больничный или по здоровью");
        OUT_REASONS.put("TRANSFER", "Перевод на другой объект");
        OUT_REASONS.put("FIRED", "Увольнение");
        OUT_REASONS.put("OTHER", "Другое");
    }

    /** Что произойдёт при выселении: комендант видит это до нажатия. Для выселенного сегодня — можно ли отменить. */
    @Transactional(readOnly = true)
    public Map<String, Object> checkoutPreview(String person) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("reasons", OUT_REASONS);
        java.time.LocalDate today = state.today();
        Stay s = state.stays.findFirstByPersonIdAndActualOutIsNull(person).orElse(null);
        if (s == null) {
            Stay last = state.stays.findByPersonIdOrderByDateInDesc(person).stream().filter(x -> today.equals(x.actualOut)).findFirst().orElse(null);
            boolean free = last != null && state.stays.findByBedCodeOrderByDateInDesc(last.bedCode).stream().noneMatch(x -> x.actualOut == null);
            m.put("living", false); m.put("undoBed", last == null ? null : last.bedCode); m.put("canUndo", free);
            if (last != null && !free) m.put("undoWhy", "Место " + last.bedCode + " уже занято другим человеком");
            return m;
        }
        m.put("living", true); m.put("fio", s.fio); m.put("bed", s.bedCode); m.put("plannedOut", s.plannedOut);
        long left = s.plannedOut == null ? 0 : java.time.temporal.ChronoUnit.DAYS.between(today, s.plannedOut);
        m.put("daysLeft", left); m.put("early", left > 0);
        m.put("tickets", state.tickets.findByPersonIdOrderByIdDesc(person).stream().filter(t -> !"DONE".equals(t.status)).count());
        m.put("requests", requests.findByPersonIdOrderByIdDesc(person).stream().filter(r -> "NEW".equals(r.status)).count());
        m.put("sport", state.sportBookings.findByPersonIdAndStatus(person, "BOOKED").stream().filter(b -> {
            SportSession ses = state.sportSessions.findById(b.sessionId).orElse(null); return ses != null && !ses.sessionDate.isBefore(today); }).count());
        return m;
    }

    /** Выселение с причиной. Жилец получает сообщение, его открытые просьбы закрываются, записи на спорт снимаются. */
    @Transactional
    public Map<String, Object> checkout(String person, String reason, String comment, String actor) {
        if (reason == null || !OUT_REASONS.containsKey(reason)) throw bad("Укажите причину выселения");
        if ("OTHER".equals(reason) && comment == null) throw bad("Напишите причину: её увидит жилец и она попадёт в журнал");
        Stay s = state.stays.findFirstByPersonIdAndActualOutIsNull(person)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Человек сейчас не проживает"));
        java.time.LocalDate today = state.today();
        boolean early = s.plannedOut != null && s.plannedOut.isAfter(today);
        String why = OUT_REASONS.get(reason) + (comment != null ? ": " + comment : "");
        s.actualOut = today;
        s.note = (s.note == null ? "" : s.note + " · ") + "Выезд: " + why;
        if (s.note.length() > 990) s.note = s.note.substring(0, 990);
        state.stays.save(s);
        int sport = state.cancelSportFrom(person, today);
        int closed = 0;
        for (MoveRequest r : requests.findByPersonIdOrderByIdDesc(person)) if ("NEW".equals(r.status)) {
            r.status = "CANCELLED"; r.decidedAt = Instant.now(); r.decidedBy = actor; r.answer = "Закрыта: жилец выехал"; requests.save(r); closed++;
        }
        state.notify(person, "Вы выселены с места " + s.bedCode + ". Причина: " + why + ". Если это ошибка, обратитесь к коменданту.");
        state.log(actor, "Выселение", s.fio + " (" + person + ") освободил место " + s.bedCode + ". Причина: " + why
                + (early ? ". Досрочно: по плану выезд " + Norm.ruDate(s.plannedOut) : "")
                + (sport > 0 ? ". Снято записей на спорт: " + sport : "") + (closed > 0 ? ". Закрыто просьб: " + closed : ""));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", true); m.put("bed", s.bedCode); m.put("fio", s.fio);
        return m;
    }

    /** Отмена выселения в тот же день, пока место свободно. Записи на спорт и закрытые просьбы не восстанавливаются. */
    @Transactional
    public Map<String, Object> checkoutUndo(String person, String actor) {
        if (state.stays.findFirstByPersonIdAndActualOutIsNull(person).isPresent()) throw new ResponseStatusException(HttpStatus.CONFLICT, "Человек уже проживает");
        java.time.LocalDate today = state.today();
        Stay s = state.stays.findByPersonIdOrderByDateInDesc(person).stream().filter(x -> today.equals(x.actualOut)).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Отменить можно только выселение, сделанное сегодня"));
        if (state.stays.findByBedCodeOrderByDateInDesc(s.bedCode).stream().anyMatch(x -> x.actualOut == null))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Место " + s.bedCode + " уже занято. Заселите человека на другое место");
        s.actualOut = null;
        s.note = (s.note == null ? "" : s.note + " · ") + "Выселение отменено";
        state.stays.save(s);
        state.notify(person, "Выселение отменено. Вы снова живёте на месте " + s.bedCode + ".");
        state.log(actor, "Выселение отменено", s.fio + " (" + person + ") снова на месте " + s.bedCode);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", true); m.put("bed", s.bedCode);
        return m;
    }

    // ================================================================ новый жилец вручную

    private static <T> List<Map<String, Object>> top(Map<T, Integer> counts, int n) {
        List<Map<String, Object>> out = new ArrayList<>();
        counts.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(n).forEach(e -> {
            Map<String, Object> m = new LinkedHashMap<>(); m.put("name", e.getKey()); m.put("count", e.getValue()); out.add(m); });
        return out;
    }

    /**
     * Подсказки для формы «Новый жилец»: всё берётся из того, что уже есть в системе.
     * Подразделение и лагерь выбираются из списка, а не печатаются: иначе правила расселения не узнают подразделение.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> personHints() {
        Map<String, String> whereLives = new HashMap<>();
        for (Stay s : state.stays.findByActualOutIsNull()) whereLives.put(s.personId, s.building);
        Map<String, Map<String, Object>> deps = new TreeMap<>();
        Map<String, Map<String, Map<String, Integer>>> cnt = new HashMap<>();
        Set<String> camps = new TreeSet<>(), crews = new TreeSet<>();
        long max = 0;
        for (Employee e : state.employees.findAll()) {
            try { max = Math.max(max, Long.parseLong(e.tab.trim())); } catch (Exception ignored) { }
            if (e.camp != null) camps.add(e.camp);
            if (e.crew != null && !e.crew.isBlank()) crews.add(e.crew);
            if (e.department == null || e.department.isBlank()) continue;
            Map<String, Map<String, Integer>> c = cnt.computeIfAbsent(e.department, k -> new HashMap<>());
            c.computeIfAbsent("all", k -> new HashMap<>()).merge("n", 1, Integer::sum);
            if (e.camp != null) c.computeIfAbsent("camp", k -> new HashMap<>()).merge(e.camp, 1, Integer::sum);
            if (e.position != null) c.computeIfAbsent("position", k -> new HashMap<>()).merge(e.position, 1, Integer::sum);
            if (e.shift != null) c.computeIfAbsent("shift", k -> new HashMap<>()).merge(e.shift, 1, Integer::sum);
            if (e.category != null) c.computeIfAbsent("category", k -> new HashMap<>()).merge(e.category, 1, Integer::sum);
            if (e.crew != null && !e.crew.isBlank()) c.computeIfAbsent("crew", k -> new HashMap<>()).merge(e.crew, 1, Integer::sum);
            String b = whereLives.get(e.tab);
            if (b != null) c.computeIfAbsent("building", k -> new HashMap<>()).merge(b, 1, Integer::sum);
        }
        for (Map.Entry<String, Map<String, Map<String, Integer>>> d : cnt.entrySet()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", d.getKey()); m.put("count", d.getValue().get("all").get("n"));
            for (String k : List.of("camp", "building", "shift", "category", "crew")) m.put(k, top(d.getValue().getOrDefault(k, Map.of()), 4));
            m.put("position", top(d.getValue().getOrDefault("position", Map.of()), 30));
            deps.put(d.getKey(), m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("departments", new ArrayList<>(deps.values())); out.put("camps", camps); out.put("crews", crews);
        out.put("nextTab", String.valueOf(max + 1)); out.put("today", state.today());
        return out;
    }

    /** Комендант заводит человека, которого нет ни в справочнике, ни в списке кадров. Заселение — отдельным шагом, с проверкой правил. */
    @Transactional
    public Map<String, Object> addPerson(Map<String, String> body, String actor) {
        String fio = str(body.get("fio")), tab = str(body.get("tab")), sex = str(body.get("sex")), dep = str(body.get("department"));
        String camp = str(body.get("camp")), shift = str(body.get("shift")), position = str(body.get("position")), crew = str(body.get("crew"));
        if (fio == null || fio.trim().split("\\s+").length < 2) throw bad("Укажите фамилию и имя");
        if (tab == null || !tab.matches("[0-9A-Za-zА-Яа-я-]{1,12}")) throw bad("Укажите табельный номер");
        if (!"M".equals(sex) && !"F".equals(sex)) throw bad("Укажите пол: от него зависит, в какую комнату можно заселить");
        if (!"DAY".equals(shift) && !"NIGHT".equals(shift)) throw bad("Укажите смену: дневная или ночная");
        Employee same = state.employees.findById(tab).orElse(null);
        if (same != null) throw new ResponseStatusException(HttpStatus.CONFLICT, "Табельный номер " + tab + " уже занят: " + same.fio);
        Map<String, Object> hints = personHints();
        Map<String, Object> d = null;
        for (Object o : (List<?>) hints.get("departments")) { Map<String, Object> m = (Map<String, Object>) o; if (m.get("name").equals(dep)) d = m; }
        if (d == null) throw bad("Выберите подразделение из списка: по нему система подбирает корпус");
        if (camp == null || !((Set<?>) hints.get("camps")).contains(camp)) throw bad("Выберите лагерь из списка");
        if (!"true".equals(body.get("force"))) {
            String k = kg.altyn.camp.engine.Norm.key(fio);
            for (Employee e : state.employees.findAll())
                if (k.equals(kg.altyn.camp.engine.Norm.key(e.fio)))
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Человек с таким ФИО уже есть: таб. № " + e.tab + ", " + e.department + ". Если это другой человек, нажмите «Всё равно добавить»");
        }
        Employee e = new Employee();
        e.addedAt = state.today();
        e.tab = tab; e.fio = fio.trim().replaceAll("\\s+", " "); e.sex = sex; e.department = dep; e.camp = camp; e.shift = shift;
        e.position = position; e.crew = crew;
        List<?> cat = (List<?>) d.get("category");
        if (!cat.isEmpty()) e.category = String.valueOf(((Map<?, ?>) cat.get(0)).get("name"));
        state.employees.save(e);
        state.log(actor, "Добавлен новый жилец", e.fio + ", таб. № " + e.tab + ", " + e.department + (e.position != null ? ", " + e.position : "") + ", " + e.camp
                + ", " + ("DAY".equals(shift) ? "дневная" : "ночная") + " смена");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", e.tab); out.put("fio", e.fio);
        return out;
    }

    // ================================================================ лента событий

    private static String kind(String action) {
        String a = action == null ? "" : action.toLowerCase(Locale.ROOT);
        if (a.contains("просьб")) return "request";
        if (a.contains("заявк") || a.contains("полом") || a.contains("фото")) return "ticket";
        if (a.contains("ремонт") || a.contains("комната возвращена")) return "repair";
        if (a.contains("расселен") || a.contains("список") || a.contains("загрузка")) return "settlement";
        if (a.contains("пересел") || a.contains("заселен") || a.contains("выселен") || a.contains("место") || a.contains("ручно")) return "move";
        return "other";
    }

    /** Всё, что происходит в лагерях, одной лентой: кто, что и когда. Плюс сводка того, что сейчас «висит». */
    @Transactional(readOnly = true)
    public Map<String, Object> events(String type) {
        List<Map<String, Object>> list = new ArrayList<>();
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String k : List.of("ticket", "request", "move", "repair", "settlement", "other")) counts.put(k, 0);
        for (AuditLog a : state.auditRepo().findTop200ByOrderByIdDesc()) {
            String k = kind(a.action);
            counts.merge(k, 1, Integer::sum);
            if (type != null && !type.isBlank() && !type.equals(k)) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", a.id); m.put("ts", a.ts); m.put("actor", a.actor); m.put("action", a.action); m.put("details", a.details); m.put("kind", k);
            String act = a.action == null ? "" : a.action.toLowerCase(Locale.ROOT);
            m.put("tone", act.contains("не устранена") || act.contains("отклонена") || act.contains("нельзя жить") ? "bad"
                    : act.contains("закрыта") && k.equals("ticket") || act.contains("одобрена") || act.contains("применено") ? "good" : "plain");
            list.add(m);
        }
        List<Ticket> ts = state.tickets.findAll();
        Map<String, Object> now = new LinkedHashMap<>();
        now.put("ticketsNew", ts.stream().filter(t -> "NEW".equals(t.status)).count());
        now.put("ticketsWork", ts.stream().filter(t -> "ASSIGNED".equals(t.status)).count());
        now.put("ticketsOverdue", ts.stream().filter(t -> !"DONE".equals(t.status) && Duration.between(t.createdAt, Instant.now()).compareTo(ExtraService.OVERDUE) > 0).count());
        now.put("ticketsNotFixed", ts.stream().filter(t -> Boolean.FALSE.equals(t.confirmed) && !"DONE".equals(t.status)).count());
        now.put("requestsNew", requests.findAllByOrderByIdDesc().stream().filter(r -> "NEW".equals(r.status)).count());
        now.put("repairRooms", state.rooms.findAll().stream().filter(r -> "REPAIR".equals(r.status)).count());
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("now", now); res.put("counts", counts); res.put("events", list);
        return res;
    }

    // ================================================================ расшифровка голосовых

    public boolean sttOn() { return sttUrl != null && !sttUrl.isBlank(); }

    /** Отправляет запись локальной модели распознавания речи. Если модель не запущена, заявка просто остаётся с записью. */
    public void transcribe(Long id) {
        if (!sttOn()) return;
        worker.submit(() -> {
            try {
                Ticket t = state.tickets.findById(id).orElse(null);
                if (t == null || t.audio == null) return;
                int comma = t.audio.indexOf(',');
                String head = t.audio.substring(0, comma);
                byte[] bytes = Base64.getDecoder().decode(t.audio.substring(comma + 1));
                String ext = head.contains("mp4") || head.contains("m4a") || head.contains("aac") ? "m4a" : head.contains("ogg") ? "ogg"
                        : head.contains("wav") ? "wav" : head.contains("mpeg") || head.contains("mp3") ? "mp3" : "webm";
                String boundary = "----altyn" + System.nanoTime();
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                for (String[] f : new String[][]{{"response_format", "json"}, {"language", sttLang}, {"temperature", "0.0"}})
                    body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + f[0] + "\"\r\n\r\n" + f[1] + "\r\n").getBytes(StandardCharsets.UTF_8));
                body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"voice." + ext
                        + "\"\r\nContent-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                body.write(bytes);
                body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
                HttpRequest rq = HttpRequest.newBuilder(URI.create(sttUrl.replaceAll("/+$", "") + "/inference"))
                        .timeout(Duration.ofSeconds(120)).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                        .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build();
                HttpResponse<String> rs = http.send(rq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                String text = rs.statusCode() == 200 ? str(json.readTree(rs.body()).path("text").asText(null)) : null;
                Ticket fresh = state.tickets.findById(id).orElse(null);
                if (fresh == null || !Objects.equals(fresh.audio, t.audio)) return;
                if (text == null) { fresh.sttState = "FAILED"; state.tickets.save(fresh); return; }
                fresh.transcript = text.replaceAll("\\s+", " ").trim();
                fresh.sttState = "DONE";
                history(fresh, "Система", "Голосовое расшифровано");
                state.tickets.save(fresh);
            } catch (Exception e) {
                log.info("Расшифровка голосового не выполнена: {}", e.toString());
                try { Ticket t = state.tickets.findById(id).orElse(null); if (t != null) { t.sttState = "OFF"; state.tickets.save(t); } } catch (Exception ignored) { }
            }
        });
    }
}
