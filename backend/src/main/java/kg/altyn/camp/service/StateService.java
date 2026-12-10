package kg.altyn.camp.service;

import kg.altyn.camp.domain.Entities.*;
import kg.altyn.camp.domain.Repos.*;
import kg.altyn.camp.engine.Model.Snapshot;
import kg.altyn.camp.seed.SourceData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

/**
 * Общее состояние системы: текущая дата, снимок для движка, журнал, сообщения, загрузка исходных данных.
 * На методах нет @Transactional намеренно: другие сервисы обращаются к полям-репозиториям напрямую,
 * а у прокси-объекта эти поля были бы пустыми. Транзакции здесь открываются через TransactionTemplate.
 */
@Service
public class StateService {
    private static final Logger log = LoggerFactory.getLogger(StateService.class);

    final RoomRepo rooms; final BedRepo beds; final EmployeeRepo employees; final GuestBookingRepo bookings;
    final StayRepo stays; final AuditRepo audit; final NotificationRepo notifications; final SettingRepo settings;
    final SportObjectRepo sportObjects; final SportSlotRepo sportSlots; final SportSessionRepo sportSessions;
    final SportBookingRepo sportBookings; final RunRepo runs; final TicketRepo tickets;
    @org.springframework.beans.factory.annotation.Autowired MoveRequestRepo moveRequests;
    @org.springframework.beans.factory.annotation.Autowired SupplyItemRepo supplyItems;
    @org.springframework.beans.factory.annotation.Autowired SupplyOrderRepo supplyOrders;
    @org.springframework.beans.factory.annotation.Autowired SupplyWishRepo supplyWishes;
    final TransactionTemplate tx;

    @Value("${app.data-dir}") String dataDir;
    @Value("${app.initial-date}") String initialDate;
    @Value("${app.guest-buildings}") String guestBuildingsProp;
    @Value("${app.rotation-days}") int rotationDays;

    public StateService(RoomRepo rooms, BedRepo beds, EmployeeRepo employees, GuestBookingRepo bookings, StayRepo stays,
                        AuditRepo audit, NotificationRepo notifications, SettingRepo settings, SportObjectRepo sportObjects,
                        SportSlotRepo sportSlots, SportSessionRepo sportSessions, SportBookingRepo sportBookings, RunRepo runs,
                        TicketRepo tickets, PlatformTransactionManager tm) {
        this.tickets = tickets;
        this.tx = new TransactionTemplate(tm);
        this.rooms = rooms; this.beds = beds; this.employees = employees; this.bookings = bookings; this.stays = stays;
        this.audit = audit; this.notifications = notifications; this.settings = settings; this.sportObjects = sportObjects;
        this.sportSlots = sportSlots; this.sportSessions = sportSessions; this.sportBookings = sportBookings; this.runs = runs;
    }

    public List<String> guestBuildings() {
        List<String> out = new ArrayList<>();
        for (String s : guestBuildingsProp.split(",")) if (!s.isBlank()) out.add(s.trim());
        return out;
    }

    public int rotationDays() { return rotationDays; }

    @Value("${app.zone:Asia/Bishkek}") String zone;

    /** Время суток в лагере: по нему считается, какое занятие идёт сейчас. */
    public java.time.LocalTime clock() {
        try { return java.time.LocalTime.now(java.time.ZoneId.of(zone)); } catch (Exception e) { return java.time.LocalTime.now(); }
    }

    /** Снимает будущие записи на спорт у человека, который выехал: места возвращаются остальным. */
    public int cancelSportFrom(String personId, LocalDate from) {
        int n = 0;
        for (SportBooking b : sportBookings.findByPersonIdAndStatus(personId, "BOOKED")) {
            SportSession s = sportSessions.findById(b.sessionId).orElse(null);
            if (s == null || s.sessionDate.isBefore(from)) continue;
            b.status = "CANCELLED";
            sportBookings.save(b);
            n++;
        }
        return n;
    }

    public RoomRepo roomsRepo() { return rooms; }

    public AuditRepo auditRepo() { return audit; }

    public Path dataPath() { return Path.of(dataDir); }

    /**
     * Дата, на которую загружено исходное проживание: заданная при запуске, иначе из имени файла
     * «заселение_на_ДД.ММ.ГГГГ.csv» (справочники можно подменить своими), иначе дата кейса.
     */
    LocalDate seedDate() {
        try {
            if (initialDate != null && !initialDate.isBlank()) return LocalDate.parse(initialDate.trim());
        } catch (Exception ignored) { }
        try (java.util.stream.Stream<Path> st = java.nio.file.Files.list(dataPath())) {
            java.util.regex.Pattern p = java.util.regex.Pattern.compile("(\\d{2})\\.(\\d{2})\\.(\\d{4})");
            for (Path f : st.toList()) {
                String n = java.text.Normalizer.normalize(f.getFileName().toString(), java.text.Normalizer.Form.NFC).toLowerCase(java.util.Locale.ROOT);
                if (!n.startsWith("заселение") || !n.endsWith(".csv")) continue;
                java.util.regex.Matcher m = p.matcher(n);
                if (m.find()) return LocalDate.of(Integer.parseInt(m.group(3)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(1)));
            }
        } catch (Exception ignored) { }
        return LocalDate.of(2026, 12, 10);
    }

    public LocalDate today() {
        return settings.findById("today").map(s -> LocalDate.parse(s.value)).orElseGet(this::seedDate);
    }

    public void setToday(LocalDate d) {
        AppSetting s = new AppSetting();
        s.key = "today"; s.value = d.toString();
        settings.save(s);
    }

    public Snapshot snapshot() {
        return SnapshotBuilder.build(rooms.findAll(), beds.findAll(), stays.findByActualOutIsNull(), employees.findAll(),
                bookings.findAll(), stays.guestIdsWithStay(), guestBuildings(), rotationDays);
    }

    public void log(String actor, String action, String details) {
        AuditLog a = new AuditLog();
        a.ts = Instant.now(); a.actor = actor == null || actor.isBlank() ? "Система" : actor; a.action = action; a.details = details;
        audit.save(a);
    }

    public void notify(String personId, String text) {
        Notification n = new Notification();
        n.personId = personId; n.ts = Instant.now(); n.text = text;
        notifications.save(n);
    }

    /** Первый запуск: загрузка исходных данных кейса, если база пуста. */
    public Map<String, Object> seedIfEmpty() {
        if (rooms.count() > 0) return Map.of("loaded", false);
        return tx.execute(st -> seed());
    }

    /** Полная перезагрузка исходных данных из папки. Все изменения в базе стираются. */
    public Map<String, Object> reset() {
        return tx.execute(st -> resetInTx());
    }

    private Map<String, Object> resetInTx() {
        sportBookings.deleteAllInBatch(); sportSessions.deleteAllInBatch(); sportSlots.deleteAllInBatch(); sportObjects.deleteAllInBatch();
        tickets.deleteAllInBatch();
        moveRequests.deleteAllInBatch();
        // Склад: заказы, пожелания и остатки возвращаются к исходным (список вещей создаётся заново при первом обращении).
        supplyWishes.deleteAllInBatch(); supplyOrders.deleteAllInBatch(); supplyItems.deleteAllInBatch();
        notifications.deleteAllInBatch(); audit.deleteAllInBatch(); runs.deleteAllInBatch(); stays.deleteAllInBatch();
        bookings.deleteAllInBatch(); employees.deleteAllInBatch(); beds.deleteAllInBatch(); rooms.deleteAllInBatch();
        settings.deleteAllInBatch();
        return seed();
    }

    private Map<String, Object> seed() {
        Map<String, Object> res = new LinkedHashMap<>();
        try {
            SourceData d = SourceData.load(dataPath());
            rooms.saveAll(d.rooms);
            beds.saveAll(d.beds);
            employees.saveAll(d.employees);
            bookings.saveAll(d.bookings);
            stays.saveAll(d.stays);
            Map<String, Long> objectId = new HashMap<>();
            for (SportObject o : sportObjects.saveAll(d.sportObjects)) objectId.put(o.name + "|" + o.camp, o.id);
            for (Object[] s : d.sportSlots) {
                Long oid = objectId.get(s[0] + "|" + s[1]);
                if (oid == null) {
                    // Секция есть в расписании, но не описана в списке объектов: создаём её без лимита мест.
                    SportObject o = new SportObject();
                    o.name = (String) s[0]; o.camp = (String) s[1]; o.capacity = 0;
                    oid = sportObjects.save(o).id;
                    objectId.put(o.name + "|" + o.camp, oid);
                    d.warnings.add("Секция «" + o.name + "» (" + o.camp + ") есть в расписании, но не описана в списке объектов");
                }
                SportSlot x = new SportSlot();
                x.objectId = oid; x.dayOfWeek = (Integer) s[2];
                x.startTime = (java.time.LocalTime) s[3]; x.endTime = (java.time.LocalTime) s[4]; x.type = (String) s[5];
                sportSlots.save(x);
            }
            setToday(seedDate());
            res.put("loaded", true);
            res.put("rooms", d.rooms.size()); res.put("beds", d.beds.size()); res.put("employees", d.employees.size());
            res.put("stays", d.stays.size()); res.put("bookings", d.bookings.size());
            res.put("sportObjects", d.sportObjects.size()); res.put("sportSlots", d.sportSlots.size());
            res.put("warnings", d.warnings);
            log("Система", "Загрузка исходных данных", "Комнат " + d.rooms.size() + ", мест " + d.beds.size() + ", сотрудников "
                    + d.employees.size() + ", проживает " + d.stays.size() + (d.warnings.isEmpty() ? "" : ". Замечаний: " + d.warnings.size()));
            log.info("Исходные данные загружены из {}: {}", dataPath().toAbsolutePath(), res);
        } catch (Exception e) {
            log.error("Не удалось загрузить исходные данные из {}", dataPath().toAbsolutePath(), e);
            res.put("loaded", false);
            res.put("error", String.valueOf(e.getMessage()));
        }
        return res;
    }
}
