package kg.altyn.camp.web;

import kg.altyn.camp.domain.Entities.AuditLog;
import kg.altyn.camp.domain.Entities.Room;
import kg.altyn.camp.service.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;

/** REST API. Вход без паролей: роль и имя приходят в заголовке X-Actor и нужны только для журнала. */
@RestController
@RequestMapping("/api")
public class Api {
    final StateService state;
    final SettlementService settlement;
    final RoomService roomsSvc;
    final SportService sport;
    final ExtraService extra;
    final AuthService auth;
    @org.springframework.beans.factory.annotation.Autowired jakarta.servlet.http.HttpServletRequest http;
    @org.springframework.beans.factory.annotation.Autowired ForecastService forecastSvc;
    @org.springframework.beans.factory.annotation.Autowired FlowService flow;
    @org.springframework.beans.factory.annotation.Autowired PhotoService photoSvc;

    /** Прогноз по будущим спискам и песочница «что если». Ничего не сохраняет. */
    /** На чём основан прогноз и какие решения есть: каждое решение посчитано прогоном по всем спискам. */
    @GetMapping("/forecast/decisions")
    public Map<String, Object> forecastDecisions() { return forecastSvc.decisions(); }

    @GetMapping("/forecast/lists")
    public Map<String, Object> forecastLists(@RequestParam(value = "close", required = false) String close,
                                             @RequestParam(value = "add", required = false, defaultValue = "0") int add,
                                             @RequestParam(value = "camp", required = false) String camp,
                                             @RequestParam(value = "shift", required = false) String shift) {
        return forecastSvc.forecast(close, add, camp, shift);
    }
    @org.springframework.beans.factory.annotation.Value("${app.ai.api-key:}") String aiKey;

    public Api(StateService state, SettlementService settlement, RoomService roomsSvc, SportService sport, ExtraService extra, AuthService auth) {
        this.extra = extra; this.auth = auth;
        this.state = state; this.settlement = settlement; this.roomsSvc = roomsSvc; this.sport = sport;
    }

    /** Исходные данные загружаются до того, как сервер начнёт принимать запросы. */
    @jakarta.annotation.PostConstruct
    public void onStart() { state.seedIfEmpty(); auth.seed(); }

    // ------------------------------------------------------------ вход

    @PostMapping("/login")
    public Map<String, Object> login(@RequestBody Map<String, String> body) { return auth.login(body.get("login"), body.get("password")); }

    @PostMapping("/logout")
    public Map<String, Object> logout(@RequestHeader(value = "X-Token", required = false) String token) { auth.logout(token); return Map.of("ok", true); }

    @GetMapping("/me")
    public Map<String, Object> me() { return AuthService.view((kg.altyn.camp.domain.Entities.AuthSession) http.getAttribute(AuthFilter.ATTR)); }

    private kg.altyn.camp.domain.Entities.AuthSession me0() { return (kg.altyn.camp.domain.Entities.AuthSession) http.getAttribute(AuthFilter.ATTR); }

    @PostMapping("/me/link")
    public Map<String, Object> link(@RequestBody Map<String, String> body) { return auth.link(me0(), body.get("tab"), body.get("password")); }

    // ------------------------------------------------------------ заявки: изменение и работа службы

    @PostMapping("/tickets/{id}/edit")
    public Map<String, Object> editTicket(@PathVariable Long id, @RequestBody Map<String, Object> body) { return flow.editTicket(id, body, me0().personId); }

    @GetMapping("/service/tickets")
    public Map<String, Object> serviceTickets() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("service", me0().service); m.put("tickets", flow.serviceTickets(me0().service));
        return m;
    }

    @PostMapping("/tickets/{id}/take")
    public Map<String, Object> takeTicket(@PathVariable Long id) { return flow.take(id, me0()); }

    @PostMapping("/tickets/{id}/untake")
    public Map<String, Object> untakeTicket(@PathVariable Long id) { return flow.untake(id, me0()); }

    @PostMapping("/tickets/{id}/cancel")
    public Map<String, Object> cancelTicket(@PathVariable Long id) { return flow.cancelTicket(id, me0().personId); }

    /** Инструктор ищет проживающего по фамилии или табельному номеру, чтобы добавить его на занятие без записи. */
    @GetMapping("/sport/candidates")
    public List<Map<String, Object>> candidates(@RequestParam("q") String q) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (q == null || q.trim().length() < 2) return out;
        for (Map<String, Object> p : roomsSvc.people(q.trim(), true)) {
            if (!"EMPLOYEE".equals(p.get("kind"))) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", p.get("id")); m.put("fio", p.get("fio")); m.put("camp", p.get("camp"));
            out.add(m);
            if (out.size() >= 8) break;
        }
        return out;
    }

    @PostMapping("/tickets/{id}/service-done")
    public Map<String, Object> serviceDone(@PathVariable Long id) { return flow.serviceDone(id, me0()); }

    // ------------------------------------------------------------ просьбы о переселении

    @GetMapping("/requests/my")
    public Map<String, Object> myRequests(@RequestParam("person") String person) { own(person); return flow.requestsOf(person); }

    @PostMapping("/requests")
    public Map<String, Object> createRequest(@RequestBody Map<String, String> body) {
        own(body.get("person"));
        return flow.createRequest(body.get("person"), body.get("kind"), body.get("reason"), blank(body.get("text")), blank(body.get("wish")), body.get("audio"));
    }

    @PostMapping("/requests/{id}/edit")
    public Map<String, Object> editRequest(@PathVariable Long id, @RequestBody Map<String, String> body) { return flow.editRequest(id, me0().personId, body); }

    @PostMapping("/requests/{id}/cancel")
    public Map<String, Object> cancelRequest(@PathVariable Long id) { return flow.cancelRequest(id, me0().personId); }

    @GetMapping("/requests")
    public List<Map<String, Object>> requests() { return flow.allRequests(); }

    @PostMapping("/requests/{id}/decide")
    public Map<String, Object> decideRequest(@PathVariable Long id, @RequestBody Map<String, String> body, @RequestHeader(value = "X-Actor", required = false) String a) {
        java.time.LocalDate out = blank(body.get("date")) == null ? null : date(body.get("date"));
        return housing(() -> flow.decide(id, blank(body.get("bed")), blank(body.get("answer")), "true".equals(body.get("done")), actor(a), out, "true".equals(body.get("permit"))));
    }

    // ------------------------------------------------------------ склад: разрешения коменданта

    @GetMapping("/permits")
    public List<Map<String, Object>> permits() { return flow.permits(); }

    @GetMapping("/permits/{no}")
    public Map<String, Object> permit(@PathVariable String no) { return flow.permit(no); }

    @PostMapping("/permits/{no}/use")
    public Map<String, Object> usePermit(@PathVariable String no, @RequestHeader(value = "X-Actor", required = false) String a) {
        // По одному: два нажатия подряд не должны отметить выдачу дважды.
        synchronized (PERMIT_LOCK) { return flow.usePermit(no, actor(a)); }
    }
    private static final Object PERMIT_LOCK = new Object();

    /** Переписка по просьбе: комендант уточняет или отвечает, жилец отвечает по своей просьбе. */
    @PostMapping("/requests/{id}/say")
    public Map<String, Object> sayRequest(@PathVariable Long id, @RequestBody Map<String, String> body, @RequestHeader(value = "X-Actor", required = false) String a) {
        boolean com = "commandant".equals(me0().role);
        return flow.say(id, me0().personId, com ? actor(a) : null, com, body.get("text"));
    }

    // ------------------------------------------------------------ лента событий

    @GetMapping("/events")
    public Map<String, Object> events(@RequestParam(value = "type", required = false) String type) { return flow.events(type); }

    /** Не число там, где ждали номер: это ошибка запроса, а не сервера. */
    @ExceptionHandler(NumberFormatException.class)
    public org.springframework.http.ResponseEntity<Map<String, Object>> badNumber(NumberFormatException e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", 400); m.put("message", "В запросе не хватает номера или он записан не числом");
        return org.springframework.http.ResponseEntity.badRequest().body(m);
    }

    private static String blank(String s) { return s == null || s.isBlank() ? null : s.trim(); }

    @GetMapping("/demo-accounts")
    public List<Map<String, Object>> demoAccounts() { return auth.demo(); }

    /** Вахтовик действует только за себя: чужой табельный номер в запросе отклоняется. */
    private void own(Object person) {
        kg.altyn.camp.domain.Entities.AuthSession s = (kg.altyn.camp.domain.Entities.AuthSession) http.getAttribute(AuthFilter.ATTR);
        if (s == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Войдите в систему");
        if ("commandant".equals(s.role) || "manager".equals(s.role)) return;
        if (!String.valueOf(person).equals(s.personId))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Действие доступно только для своей учётной записи");
    }

    private static String actor(String header) {
        if (header == null || header.isBlank()) return "Комендант";
        try { return URLDecoder.decode(header, StandardCharsets.UTF_8); } catch (Exception e) { return header; }
    }

    private static LocalDate date(String s) {
        if (s == null || s.isBlank()) return null;
        LocalDate d = kg.altyn.camp.engine.Norm.date(s);
        if (d == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Не удалось прочитать дату: " + s);
        return d;
    }

    // ------------------------------------------------------------ общее

    @GetMapping("/state")
    public Map<String, Object> stateInfo() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("today", state.today());
        Map<String, List<String>> camps = new LinkedHashMap<>();
        for (Room r : state.roomsRepo().findAll()) {
            List<String> b = camps.computeIfAbsent(r.camp, k -> new ArrayList<>());
            if (!b.contains(r.building)) b.add(r.building);
        }
        camps.values().forEach(Collections::sort);
        m.put("camps", camps);
        m.put("guestBuildings", state.guestBuildings());
        m.put("empty", camps.isEmpty());
        // Ключ включает только подсказку по фото поломки. Расселение всегда идёт по правилам.
        m.put("ai", false);
        m.put("photoAi", photoSvc.on());
        m.put("assistAi", assist.aiOn());
        return m;
    }

    @PostMapping("/state/today")
    public Map<String, Object> setToday(@RequestBody Map<String, String> body, @RequestHeader(value = "X-Actor", required = false) String a) {
        LocalDate d = date(body.get("date"));
        if (d == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Не указана дата");
        state.setToday(d);
        state.log(actor(a), "Изменена текущая дата", d.toString());
        return Map.of("today", d);
    }

    @PostMapping("/admin/reset")
    public Map<String, Object> reset(@RequestBody(required = false) Map<String, Object> body) {
        boolean dropSheets = body != null && Boolean.TRUE.equals(body.get("sheets"));
        Map<String, Object> r = new LinkedHashMap<>(housing(() -> state.reset()));
        auth.unlinkAll(); auth.seed();
        r.put("sheetsRemoved", sync.forget(dropSheets));
        return r;
    }

    @GetMapping("/audit")
    public List<AuditLog> audit() { return state.auditRepo().findTop200ByOrderByIdDesc(); }

    // ------------------------------------------------------------ расселение

    @PostMapping("/settlement/upload")
    public SettlementService.RunView upload(@RequestParam("file") MultipartFile file,
                                            @RequestParam(value = "date", required = false) String dateStr,
                                            @RequestParam(value = "mode", required = false) String mode,
                                            @RequestHeader(value = "X-Actor", required = false) String a) throws Exception {
        if (file.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Файл пустой");
        return settlement.upload(file.getBytes(), file.getOriginalFilename(), date(dateStr), mode, actor(a));
    }

    /** Расселение без списка: только гости по броням на дату. */
    @PostMapping("/settlement/guests")
    public SettlementService.RunView guestsOnly(@RequestBody Map<String, String> body, @RequestHeader(value = "X-Actor", required = false) String a) {
        return settlement.guestsOnly(date(body.get("date")), actor(a));
    }

    @GetMapping("/settlement/runs")
    public List<SettlementService.RunView> runs() { return settlement.list(); }

    @GetMapping("/settlement/runs/{id}")
    public SettlementService.RunView run(@PathVariable Long id) { return settlement.get(id); }

    @PostMapping("/settlement/runs/{id}/decision")
    public SettlementService.RunView decision(@PathVariable Long id, @RequestBody Map<String, String> body,
                                              @RequestHeader(value = "X-Actor", required = false) String a) {
        return housing(() -> settlement.decide(id, body.get("key"), body.get("bed"), body.get("source"), body.get("comment"), actor(a)));
    }

    /** Какое правило не важно для этого расселения: фраза коменданта → что понято. Ничего не меняет. */
    @PostMapping("/settlement/runs/{id}/rules/parse")
    public Map<String, Object> rulesParse(@PathVariable Long id, @RequestBody Map<String, String> body) {
        return assist.rulesPhrase(body.get("text"), settlement.get(id).relaxed);
    }

    /** Отключить или вернуть правила для одного расселения. План пересчитывается. */
    @PostMapping("/settlement/runs/{id}/rules")
    public SettlementService.RunView rulesSet(@PathVariable Long id, @RequestBody Map<String, Object> body, @RequestHeader(value = "X-Actor", required = false) String a) {
        List<String> relaxed = new ArrayList<>();
        if (body.get("relaxed") instanceof List<?> l) for (Object o : l) relaxed.add(String.valueOf(o));
        return housing(() -> settlement.setRules(id, relaxed, actor(a)));
    }

    @PostMapping("/settlement/runs/{id}/accept-all")
    public SettlementService.RunView acceptAll(@PathVariable Long id, @RequestHeader(value = "X-Actor", required = false) String a) {
        return housing(() -> settlement.acceptAll(id, actor(a)));
    }

    @PostMapping("/settlement/runs/{id}/apply")
    public SettlementService.RunView apply(@PathVariable Long id, @RequestHeader(value = "X-Actor", required = false) String a) {
        return housing(() -> settlement.apply(id, actor(a)));
    }

    @DeleteMapping("/settlement/runs/{id}")
    public Map<String, Object> deleteRun(@PathVariable Long id, @RequestHeader(value = "X-Actor", required = false) String a) {
        settlement.delete(id, actor(a));
        return Map.of("ok", true);
    }

    // ------------------------------------------------------------ связь с Excel

    @org.springframework.beans.factory.annotation.Autowired kg.altyn.camp.service.SyncService sync;
    @org.springframework.beans.factory.annotation.Autowired kg.altyn.camp.service.TodoService todo;

    /**
     * Все изменения проживания идут по одному: заселение, переселение, выселение, ремонт, применение расселения.
     * Замок берётся до начала транзакции и отпускается после её записи в базу, поэтому два одновременных запроса
     * не могут оба увидеть место свободным и заселить на него двух человек.
     */
    private static final java.util.concurrent.locks.ReentrantLock HOUSING = kg.altyn.camp.service.Housing.LOCK;
    private static <T> T housing(java.util.function.Supplier<T> f) {
        HOUSING.lock();
        try { return f.get(); } finally { HOUSING.unlock(); }
    }

    /** Ключ постоянной ссылки для Excel: комендант и руководитель подключают таблицу сами. */
    @GetMapping("/export/link")
    public Map<String, Object> exportLink() { return Map.of("key", sync.key()); }

    @GetMapping("/settlement/folder")
    public Map<String, Object> folder() { sync.refreshGoogle(); return sync.folder(); }

    /** Файл списка из папки: браузер коменданта отправляет его в Google, чтобы создать таблицу. */
    @GetMapping("/settlement/folder/file")
    public org.springframework.http.ResponseEntity<byte[]> folderFile(@RequestParam("name") String name) {
        return org.springframework.http.ResponseEntity.ok().header("Content-Type", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet").body(sync.fileBytes(name));
    }

    /** Подключить Google Таблицу со списком на вахту: приложение само забирает её и показывает изменения. */
    @PostMapping("/settlement/google")
    public Map<String, Object> googleAdd(@RequestBody Map<String, String> body, @RequestHeader(value = "X-Actor", required = false) String a) {
        return sync.addSheet(body.get("url"), actor(a));
    }

    @PostMapping("/settlement/google/remove")
    public Map<String, Object> googleRemove(@RequestBody Map<String, String> body, @RequestHeader(value = "X-Actor", required = false) String a) {
        return sync.removeSheet(body.get("id"), actor(a));
    }

    /** Дела коменданта на сегодня: кого заселить, кого выселить, какие списки не разобраны. */
    @GetMapping("/todo")
    public Map<String, Object> todo() { sync.refreshGoogle(); return todo.todo(); }

    /** Сменщик другого пола закреплён за местом, которое ему не подходит: комендант снимает закрепление. */
    @PostMapping("/todo/note/unpin")
    public Map<String, Object> noteUnpin(@RequestBody Map<String, Object> body, @RequestHeader(value = "X-Actor", required = false) String a) {
        return housing(() -> { settlement.unpinPartner(Long.valueOf(String.valueOf(body.get("id"))), actor(a)); return todo.todo(); });
    }

    /** Комендант разобрал вопрос, который появился из-за правки в таблице. */
    @PostMapping("/todo/note/done")
    public Map<String, Object> noteDone(@RequestBody Map<String, Object> body, @RequestHeader(value = "X-Actor", required = false) String a) {
        settlement.closeNote(Long.valueOf(String.valueOf(body.get("id"))), actor(a));
        return todo.todo();
    }

    /** Включить или выключить автоматическое внесение правок из таблиц в базу. */
    @PostMapping("/settlement/autosync")
    public Map<String, Object> autosync(@RequestBody Map<String, Object> body, @RequestHeader(value = "X-Actor", required = false) String a) {
        return sync.setAuto(Boolean.TRUE.equals(body.get("on")), actor(a));
    }

    @PostMapping("/settlement/folder/seen")
    public Map<String, Object> folderSeen(@RequestBody Map<String, String> body) { return sync.seen(body.get("name")); }

    @PostMapping("/settlement/folder/take")
    public SettlementService.RunView folderTake(@RequestBody Map<String, String> body, @RequestHeader(value = "X-Actor", required = false) String a) {
        return sync.take(body.get("name"), actor(a));
    }

    /** Постоянная ссылка для Excel («Данные → Из Интернета»): актуальное проживание без входа, по ключу. */
    @GetMapping("/open/living.xlsx")
    public org.springframework.http.ResponseEntity<byte[]> openLiving(@RequestParam("key") String key) throws Exception {
        sync.checkKey(key);
        return xlsx(extra.exportLiving(), "living.xlsx");
    }

    @GetMapping("/open/living.csv")
    public org.springframework.http.ResponseEntity<byte[]> openLivingCsv(@RequestParam("key") String key) throws Exception {
        sync.checkKey(key);
        return org.springframework.http.ResponseEntity.ok().header("Content-Type", "text/csv; charset=utf-8")
                .header("Cache-Control", "no-store").body(kg.altyn.camp.service.SyncService.csv(extra.exportLiving()));
    }

    @GetMapping("/settlement/unresolved")
    public List<Map<String, Object>> unresolved() { return settlement.unresolved(); }

    // ------------------------------------------------------------ комнаты и люди

    @GetMapping("/buildings")
    public List<Map<String, Object>> buildings() { return roomsSvc.buildings(); }

    @GetMapping("/buildings/{code}/rooms")
    public List<Map<String, Object>> rooms(@PathVariable String code) { return roomsSvc.rooms(code); }

    @GetMapping("/rooms/{code}")
    public Map<String, Object> room(@PathVariable String code) { return roomsSvc.room(code); }

    @PostMapping("/rooms/{code}/repair")
    public Map<String, Object> repair(@PathVariable String code, @RequestBody Map<String, Object> body,
                                      @RequestHeader(value = "X-Actor", required = false) String a) {
        boolean repair = !Boolean.FALSE.equals(body.get("repair"));
        boolean apply = Boolean.TRUE.equals(body.get("apply"));
        return housing(() -> roomsSvc.repair(code, repair, apply, actor(a)));
    }

    @GetMapping("/beds/free")
    public List<Map<String, Object>> freeBeds(@RequestParam(value = "building", required = false) String building,
                                              @RequestParam(value = "person", required = false) String person) {
        return roomsSvc.freeBeds(building, person);
    }

    @GetMapping("/beds/{code}/history")
    public Object bedHistory(@PathVariable String code) { return roomsSvc.bedHistory(code); }

    @GetMapping("/people")
    public List<Map<String, Object>> people(@RequestParam(value = "q", required = false) String q,
                                            @RequestParam(value = "living", required = false, defaultValue = "false") boolean living) {
        return roomsSvc.people(q, living);
    }

    @GetMapping("/people/{id}")
    public Map<String, Object> person(@PathVariable String id) { return roomsSvc.person(id); }

    @GetMapping("/people/{id}/suggest")
    public Object suggest(@PathVariable String id) { return roomsSvc.suggest(id); }

    @GetMapping("/stays/checkout-preview")
    public Map<String, Object> checkoutPreview(@RequestParam("person") String person) { return flow.checkoutPreview(person); }

    @PostMapping("/stays/checkout-undo")
    public Map<String, Object> checkoutUndo(@RequestBody Map<String, String> body, @RequestHeader(value = "X-Actor", required = false) String a) {
        return housing(() -> flow.checkoutUndo(body.get("personId"), actor(a)));
    }

    @GetMapping("/people-hints")
    public Map<String, Object> personHints() { return flow.personHints(); }

    @PostMapping("/people/add")
    public Map<String, Object> addPerson(@RequestBody Map<String, String> body, @RequestHeader(value = "X-Actor", required = false) String a) {
        return housing(() -> flow.addPerson(body, actor(a)));
    }

    @PostMapping("/stays/move")
    public Map<String, Object> move(@RequestBody Map<String, String> body, @RequestHeader(value = "X-Actor", required = false) String a) {
        return housing(() -> roomsSvc.move(body.get("personId"), body.get("bed"), actor(a)));
    }

    @PostMapping("/stays/place")
    public Map<String, Object> place(@RequestBody Map<String, String> body, @RequestHeader(value = "X-Actor", required = false) String a) {
        return housing(() -> roomsSvc.place(body.get("personId"), body.get("bed"), date(body.get("plannedOut")), actor(a)));
    }

    @PostMapping("/stays/checkout")
    public Map<String, Object> checkout(@RequestBody Map<String, String> body, @RequestHeader(value = "X-Actor", required = false) String a) {
        return housing(() -> flow.checkout(body.get("personId"), body.get("reason"), blank(body.get("comment")), actor(a)));
    }

    /** Обзор для руководителя: корпуса, нерешённые случаи, спорт за неделю. */
    @GetMapping("/overview")
    public Map<String, Object> overview() {
        Map<String, Object> m = new LinkedHashMap<>();
        LocalDate today = state.today();
        m.put("today", today);
        m.put("buildings", roomsSvc.buildings());
        m.put("unresolved", settlement.unresolved());
        m.put("sportFrom", today.minusDays(6));
        m.put("sportTo", today);
        m.put("sport", sport.stats(today.minusDays(6), today));
        return m;
    }

    // ------------------------------------------------------------ поломки, бельё, помощник, прогноз, выгрузка

    @PostMapping("/tickets")
    public Map<String, Object> createTicket(@RequestBody Map<String, Object> body) { own(body.get("person")); return flow.created((Long) extra.createTicket(body).get("id")); }

    @GetMapping("/tickets")
    public List<Map<String, Object>> tickets(@RequestParam(value = "person", required = false) String person) { return extra.tickets(person); }

    @PostMapping("/tickets/{id}/assign")
    public Map<String, Object> assignTicket(@PathVariable Long id, @RequestBody Map<String, String> body, @RequestHeader(value = "X-Actor", required = false) String a) {
        Map<String, Object> r = extra.assignTicket(id, body.get("service"), actor(a));
        flow.note(id, actor(a), "Передана: " + r.get("service"));
        return r;
    }

    @PostMapping("/tickets/{id}/done")
    public Map<String, Object> doneTicket(@PathVariable Long id, @RequestHeader(value = "X-Actor", required = false) String a) {
        flow.note(id, actor(a), "Отмечена как устранённая");
        return extra.doneTicket(id, actor(a));
    }

    @PostMapping("/tickets/{id}/confirm")
    public Map<String, Object> confirmTicket(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        extra.tickets(null).stream().filter(t -> id.equals(t.get("id"))).findFirst().ifPresent(t -> own(t.get("personId")));
        boolean ok = !Boolean.FALSE.equals(body.get("ok"));
        flow.note(id, "Жилец", ok ? "Подтвердил: всё в порядке" : "Сообщил: поломка осталась, заявка возвращена в работу");
        return extra.confirmTicket(id, ok);
    }

    @PostMapping("/stays/linen")
    public Map<String, Object> linen(@RequestBody Map<String, Object> body, @RequestHeader(value = "X-Actor", required = false) String a) {
        return extra.linen(String.valueOf(body.get("personId")), !Boolean.FALSE.equals(body.get("given")), actor(a));
    }

    @GetMapping("/stays/arrivals")
    public List<Map<String, Object>> arrivals(@RequestParam(value = "date", required = false) String d) { return extra.arrivals(date(d)); }

    @GetMapping("/rooms-stranded")
    public List<Map<String, Object>> stranded() { return extra.stranded(); }

    @GetMapping("/forecast")
    public Map<String, Object> forecast(@RequestParam(value = "days", required = false, defaultValue = "14") int days) {
        return extra.forecast(Math.max(1, Math.min(60, days)));
    }

    @org.springframework.beans.factory.annotation.Autowired kg.altyn.camp.service.SupplyService supply;

    // ------------------------------------------------------------ склад: заказ вещей

    /** Действия склада идут по одному: два нажатия подряд не должны одобрить или выдать дважды. */
    private static final Object SUPPLY_LOCK = new Object();

    /** Жилец: что есть на складе, мои заказы и пожелания. */
    @GetMapping("/supply")
    public Map<String, Object> supplyMine(@org.springframework.web.bind.annotation.RequestParam("person") String person) { own(person); return supply.mine(person); }

    @PostMapping("/supply/orders")
    public Map<String, Object> supplyOrder(@RequestBody Map<String, String> body) { own(body.get("person")); synchronized (SUPPLY_LOCK) { return supply.order(body.get("person"), body.get("item")); } }

    @PostMapping("/supply/wishes")
    public Map<String, Object> supplyWish(@RequestBody Map<String, String> body) { own(body.get("person")); synchronized (SUPPLY_LOCK) { return supply.wish(body.get("person"), body.get("item"), blank(body.get("name"))); } }

    @PostMapping("/supply/orders/{id}/cancel")
    public Map<String, Object> supplyCancel(@PathVariable Long id) {
        kg.altyn.camp.domain.Entities.AuthSession s = me0();
        synchronized (SUPPLY_LOCK) { return supply.cancel(id, "commandant".equals(s.role) ? null : s.personId); }
    }

    /** Кладовщик, комендант, руководитель: задачи склада, заказы, остатки, пожелания. */
    @GetMapping("/supply/desk")
    public Map<String, Object> supplyDesk() { return supply.desk(); }

    @PostMapping("/supply/orders/{id}/decide")
    public Map<String, Object> supplyDecide(@PathVariable Long id, @RequestBody Map<String, String> body, @RequestHeader(value = "X-Actor", required = false) String a) {
        synchronized (SUPPLY_LOCK) { return supply.decide(id, "true".equals(body.get("ok")), blank(body.get("answer")), actor(a)); }
    }

    @PostMapping("/supply/orders/{id}/issue")
    public Map<String, Object> supplyIssue(@PathVariable Long id, @RequestHeader(value = "X-Actor", required = false) String a) { synchronized (SUPPLY_LOCK) { return supply.issue(id, actor(a)); } }

    @PostMapping("/supply/stock")
    public Map<String, Object> supplyStock(@RequestBody Map<String, String> body, @RequestHeader(value = "X-Actor", required = false) String a) {
        synchronized (SUPPLY_LOCK) { return supply.arrive(body.get("item"), body.get("add"), actor(a)); }
    }

    @PostMapping("/supply/items")
    public Map<String, Object> supplyItem(@RequestBody Map<String, String> body, @RequestHeader(value = "X-Actor", required = false) String a) {
        synchronized (SUPPLY_LOCK) { return supply.addItem(blank(body.get("name")), body.get("stock"), actor(a)); }
    }

    @org.springframework.beans.factory.annotation.Autowired kg.altyn.camp.service.KnowledgeService knowledge;

    /** База знаний: какие документы в ней лежат. */
    @GetMapping("/knowledge")
    public Map<String, Object> knowledge() { return knowledge.info(); }

    /** Вопрос к базе знаний: поиск фрагментов и ответ по ним. В данных лагеря ничего не меняет. */
    @GetMapping("/knowledge/ask")
    public Map<String, Object> knowledgeAsk(@org.springframework.web.bind.annotation.RequestParam("q") String q) { return knowledge.ask(q); }

    @org.springframework.beans.factory.annotation.Autowired kg.altyn.camp.service.AssistService assist;

    @PostMapping("/assistant")
    public Map<String, Object> assistant(@RequestBody Map<String, String> body, @RequestHeader(value = "X-Actor", required = false) String a) {
        kg.altyn.camp.domain.Entities.AuthSession s = me0();
        boolean canEdit = s != null && "commandant".equals(s.role);
        return assist.assistant(body.get("text"), body.get("room"), body.get("person"), "true".equals(body.get("photo")), actor(a), canEdit);
    }

    @PostMapping("/assistant/do")
    public Map<String, Object> assistantDo(@RequestBody Map<String, Object> body, @RequestHeader(value = "X-Actor", required = false) String a) {
        return housing(() -> assist.assistantDo(body, actor(a)));
    }

    private static org.springframework.http.ResponseEntity<byte[]> xlsx(byte[] data, String name) {
        return org.springframework.http.ResponseEntity.ok()
                .header("Content-Disposition", "attachment; filename*=UTF-8''" + java.net.URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20"))
                .header("Content-Type", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                .body(data);
    }

    @GetMapping("/export/living.xlsx")
    public org.springframework.http.ResponseEntity<byte[]> exportLiving() throws Exception {
        return xlsx(extra.exportLiving(), "Проживание на " + kg.altyn.camp.engine.Norm.ruDate(state.today()) + ".xlsx");
    }

    @GetMapping("/export/run/{id}.xlsx")
    public org.springframework.http.ResponseEntity<byte[]> exportRun(@PathVariable Long id) throws Exception {
        return xlsx(extra.exportRun(id), "Расселение " + id + ".xlsx");
    }

    // ------------------------------------------------------------ спорт

    @GetMapping("/sport/schedule")
    public Map<String, Object> schedule(@RequestParam String person, @RequestParam(value = "date", required = false) String d) {
        Map<String, Object> r = new LinkedHashMap<>(sport.schedule(person, date(d)));
        // Очередь на занятия, где мест нет: сколько человек ждёт и каким по счёту стоит этот человек.
        if (r.get("date") instanceof java.time.LocalDate day && r.get("slots") instanceof List<?> slots) {
            Map<Long, int[]> q = worker.queue(day, person);
            for (Object o : slots) {
                @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) o;
                int[] x = q.get((Long) m.get("slotId"));
                m.put("waiting", x == null ? 0 : x[0]); m.put("myWait", x == null ? 0 : x[1]);
                // В очередь можно, только если единственная причина отказа — нет мест.
                m.put("canWait", "Мест нет".equals(m.get("blocked")));
            }
        }
        return r;
    }

    @GetMapping("/sport/my")
    public List<Map<String, Object>> myBookings(@RequestParam String person) { return sport.myBookings(person); }

    @PostMapping("/sport/book")
    public Map<String, Object> book(@RequestBody Map<String, String> body) {
        own(body.get("person"));
        Map<String, Object> r = sport.book(body.get("person"), Long.valueOf(body.get("slotId")), date(body.get("date")));
        // Записался сам — из очереди на это занятие выходит, иначе после отмены его записало бы снова.
        try { worker.unwait(body.get("person"), Long.valueOf(body.get("slotId")), date(body.get("date"))); } catch (Exception ignored) { }
        return r;
    }

    @PostMapping("/sport/cancel")
    public Map<String, Object> cancel(@RequestBody Map<String, String> body) {
        own(body.get("person"));
        Long bookingId = Long.valueOf(body.get("bookingId"));
        Object[] ses = worker.sessionOf(bookingId);
        Map<String, Object> r = sport.cancel(bookingId, body.get("person"));
        // Место освободилось: первый из очереди записывается сам и получает сообщение.
        try { worker.promote((Long) ses[0], (java.time.LocalDate) ses[1]); } catch (Exception ignored) { }
        return r;
    }

    @PostMapping("/sport/wait")
    public Map<String, Object> sportWait(@RequestBody Map<String, String> body) {
        own(body.get("person"));
        return worker.enqueue(body.get("person"), Long.valueOf(body.get("slotId")), date(body.get("date")));
    }

    @PostMapping("/sport/unwait")
    public Map<String, Object> sportUnwait(@RequestBody Map<String, String> body) {
        own(body.get("person"));
        return worker.unwait(body.get("person"), Long.valueOf(body.get("slotId")), date(body.get("date")));
    }

    // ------------------------------------------------------------ вахтовик: заезд, выезд, записка сменщику

    @org.springframework.beans.factory.annotation.Autowired kg.altyn.camp.service.WorkerService worker;

    @GetMapping("/worker/home")
    public Map<String, Object> workerHome(@RequestParam String person) { return worker.home(person); }

    @PostMapping("/worker/note")
    public Map<String, Object> workerNote(@RequestBody Map<String, String> body) { own(body.get("person")); return worker.leaveNote(body.get("person"), body.get("text")); }

    @PostMapping("/worker/note/seen")
    public Map<String, Object> workerNoteSeen(@RequestBody Map<String, String> body) { own(body.get("person")); return worker.seenNote(body.get("person"), Long.valueOf(body.get("id"))); }

    /** Фраза жильца своими словами → что это: поломка или просьба. Ничего не создаёт. */
    @PostMapping("/worker/understand")
    public Map<String, Object> workerUnderstand(@RequestBody Map<String, String> body) { own(body.get("person")); return assist.workerPhrase(body.get("text")); }

    @PostMapping("/worker/arrived")
    public Map<String, Object> workerArrived(@RequestBody Map<String, String> body) { own(body.get("person")); return worker.arrived(body.get("person")); }

    @PostMapping("/worker/leaving")
    public Map<String, Object> workerLeaving(@RequestBody Map<String, String> body) {
        own(body.get("person"));
        return worker.leaving(body.get("person"), "true".equals(body.get("linen")), "true".equals(body.get("things")));
    }

    @PostMapping("/tickets/{id}/remind")
    public Map<String, Object> remindTicket(@PathVariable Long id, @RequestBody Map<String, String> body) {
        own(body.get("person"));
        Map<String, Object> r = extra.remindTicket(id, body.get("person"));
        flow.note(id, "Жилец", "Напомнил о заявке");
        return r;
    }

    @PostMapping("/tickets/{id}/nudge")
    public Map<String, Object> nudgeTicket(@PathVariable Long id, @RequestHeader(value = "X-Actor", required = false) String a) {
        Map<String, Object> r = extra.nudgeTicket(id, actor(a));
        flow.note(id, actor(a), "Напомнил службе: " + r.get("service"));
        return r;
    }

    /** Кого заселили в приложении, а в таблице отдела кадров его нет: готовые строки для таблицы. */
    @GetMapping("/settlement/missing")
    public Map<String, Object> missingInSheet() { return sync.missing(); }

    @GetMapping("/sport/instructors")
    public List<Map<String, Object>> instructors() { return sport.instructors(); }

    @GetMapping("/sport/instructor")
    public Map<String, Object> instructorDay(@RequestParam(value = "name", required = false) String name,
                                             @RequestParam(value = "date", required = false) String d) {
        return sport.instructorDay(name, date(d));
    }

    @GetMapping("/sport/session")
    public Map<String, Object> session(@RequestParam Long slotId, @RequestParam String date) { return sport.session(slotId, date(date)); }

    @PostMapping("/sport/attendance")
    public Map<String, Object> attendance(@RequestBody Map<String, Object> body) {
        Object att = body.get("attended");
        return sport.attendance(Long.valueOf(String.valueOf(body.get("bookingId"))), att == null ? null : Boolean.valueOf(String.valueOf(att)));
    }

    @PostMapping("/sport/walkin")
    public Map<String, Object> walkIn(@RequestBody Map<String, String> body) {
        return sport.walkIn(Long.valueOf(body.get("slotId")), date(body.get("date")), body.get("person"));
    }
}
