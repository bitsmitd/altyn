package kg.altyn.camp.service;

import kg.altyn.camp.domain.Entities.*;
import kg.altyn.camp.engine.Norm;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Спортзал и секции: расписание лагеря, запись с лимитом мест, отметка посещения.
 * Лимит проверяется на сервере под блокировкой строки занятия: при одновременной записи
 * двух человек на последнее место проходит один.
 */
@Service
public class SportService {
    static final LocalTime DAY_START = LocalTime.of(8, 0), DAY_END = LocalTime.of(20, 0);
    static final String[] DAYS = {"Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс"};

    final StateService state;
    final TransactionTemplate newTx;

    public SportService(StateService state, PlatformTransactionManager tm) {
        this.state = state;
        this.newTx = new TransactionTemplate(tm);
        this.newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    private static ResponseStatusException bad(String msg) { return new ResponseStatusException(HttpStatus.CONFLICT, msg); }

    /** Пересекается ли занятие с рабочей сменой. Дневная 08:00–20:00, ночная 20:00–08:00. */
    static boolean overlapsWork(String shift, LocalTime from, LocalTime to) {
        if (shift == null) return false;
        boolean inDay = from.isBefore(DAY_END) && to.isAfter(DAY_START);
        if (Norm.DAY.equals(shift)) return inDay;
        return from.isBefore(DAY_START) || to.isAfter(DAY_END) || !to.isAfter(from);
    }

    /** Почему человек не может прийти на занятие в эту дату (или null, если может). */
    private String blockReason(Employee e, Stay stay, SportObject obj, SportSlot slot, LocalDate date) {
        if (e == null) return "Запись доступна только сотрудникам";
        if (stay == null) return "Вы сейчас не на вахте";
        if (!stay.camp.equals(obj.camp)) return "Занятие проходит в другом лагере";
        if (date.isBefore(state.today())) return "Дата уже прошла";
        if (date.equals(state.today()) && !slot.endTime.isAfter(state.clock())) return "Занятие уже закончилось";
        if (date.isBefore(stay.dateIn) || (stay.plannedOut != null && !date.isBefore(stay.plannedOut)))
            return "Дата вне вашей вахты (" + Norm.ruDateShort(stay.dateIn) + " – " + Norm.ruDateShort(stay.plannedOut) + ")";
        if (overlapsWork(e.shift, slot.startTime, slot.endTime)) return "Рабочая смена";
        return null;
    }

    /** Расписание лагеря на дату глазами вахтовика: что доступно, сколько мест занято, где он записан. */
    @Transactional(readOnly = true)
    public Map<String, Object> schedule(String personId, LocalDate date) {
        Employee e = state.employees.findById(personId).orElse(null);
        Stay stay = state.stays.findFirstByPersonIdAndActualOutIsNull(personId).orElse(null);
        String camp = stay != null ? stay.camp : e != null ? e.camp : null;
        LocalDate today = state.today();
        if (date == null) date = today;

        Map<Long, SportObject> objects = new HashMap<>();
        for (SportObject o : state.sportObjects.findAll()) objects.put(o.id, o);
        Map<Long, SportSlot> allSlots = new HashMap<>();
        for (SportSlot s : state.sportSlots.findAll()) allSlots.put(s.id, s);
        Map<Long, SportSession> sessionBySlot = new HashMap<>();
        for (SportSession s : state.sportSessions.findBySessionDateBetween(date, date)) sessionBySlot.put(s.slotId, s);
        Map<Long, List<SportBooking>> bookings = new HashMap<>();
        if (!sessionBySlot.isEmpty()) {
            for (SportBooking b : state.sportBookings.findBySessionIdInAndStatus(
                    sessionBySlot.values().stream().map(s -> s.id).collect(Collectors.toList()), "BOOKED"))
                bookings.computeIfAbsent(b.sessionId, k -> new ArrayList<>()).add(b);
        }

        // Мои записи на эту дату — чтобы запретить пересекающиеся занятия.
        List<SportSlot> mineSlots = new ArrayList<>();
        for (Map.Entry<Long, SportSession> en : sessionBySlot.entrySet()) {
            for (SportBooking b : bookings.getOrDefault(en.getValue().id, List.of()))
                if (b.personId.equals(personId)) mineSlots.add(allSlots.get(en.getKey()));
        }

        List<Map<String, Object>> slots = new ArrayList<>();
        int dow = date.getDayOfWeek().getValue();
        for (SportSlot s : allSlots.values()) {
            SportObject o = objects.get(s.objectId);
            if (o == null || s.dayOfWeek != dow || camp == null || !camp.equals(o.camp)) continue;
            SportSession ses = sessionBySlot.get(s.id);
            List<SportBooking> bs = ses == null ? List.of() : bookings.getOrDefault(ses.id, List.of());
            SportBooking mine = bs.stream().filter(b -> b.personId.equals(personId)).findFirst().orElse(null);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("slotId", s.id); m.put("object", o.name); m.put("type", s.type);
            m.put("start", s.startTime.toString()); m.put("end", s.endTime.toString());
            m.put("capacity", o.capacity); m.put("booked", bs.size()); m.put("instructor", o.instructor);
            m.put("bookingId", mine == null ? null : mine.id);
            String block = blockReason(e, stay, o, s, date);
            if (block == null && mine == null) {
                if (o.capacity > 0 && bs.size() >= o.capacity) block = "Мест нет";
                else for (SportSlot other : mineSlots) {
                    if (other != null && other.startTime.isBefore(s.endTime) && s.startTime.isBefore(other.endTime)) {
                        block = "Пересекается с вашей записью"; break;
                    }
                }
            }
            m.put("blocked", mine == null ? block : null);
            // Код причины для перевода на телефоне: текст остаётся запасным вариантом.
            m.put("blockedCode", mine != null || block == null ? null : block.startsWith("Рабочая") ? "WORK" : block.startsWith("Пересекается") ? "OVERLAP" : block.startsWith("Занятие уже") ? "PAST" : null);
            m.put("full", o.capacity > 0 && bs.size() >= o.capacity);
            slots.add(m);
        }
        slots.sort(Comparator.comparing((Map<String, Object> m) -> (String) m.get("start")).thenComparing(m -> (String) m.get("object")));

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("date", date); res.put("today", today); res.put("camp", camp);
        res.put("shift", e == null ? null : e.shift);
        res.put("from", stay == null ? null : (stay.dateIn.isBefore(today) ? today : stay.dateIn));
        res.put("to", stay == null || stay.plannedOut == null ? null : stay.plannedOut.minusDays(1));
        res.put("slots", slots);
        res.put("now", nowInGym(camp));
        return res;
    }

    /** Сколько людей в залах лагеря прямо сейчас — по отметкам инструктора на идущих занятиях. */
    public List<Map<String, Object>> nowInGym(String camp) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (camp == null) return out;
        LocalDate today = state.today();
        java.time.LocalTime now = state.clock();
        int dow = today.getDayOfWeek().getValue();
        for (SportSlot s : state.sportSlots.findAll()) {
            if (s.dayOfWeek != dow || now.isBefore(s.startTime) || !now.isBefore(s.endTime)) continue;
            SportObject o = state.sportObjects.findById(s.objectId).orElse(null);
            if (o == null || !camp.equals(o.camp)) continue;
            SportSession ses = state.sportSessions.findBySlotIdAndSessionDate(s.id, today).orElse(null);
            List<SportBooking> bs = ses == null ? List.of() : state.sportBookings.findBySessionIdAndStatus(ses.id, "BOOKED");
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("object", o.name); m.put("type", s.type); m.put("capacity", o.capacity);
            m.put("start", s.startTime.toString()); m.put("end", s.endTime.toString());
            m.put("inside", (int) bs.stream().filter(b -> Boolean.TRUE.equals(b.attended)).count());
            m.put("booked", bs.size());
            out.add(m);
        }
        return out;
    }

    /** Занятие на дату создаётся при первой записи. Отдельная транзакция: одновременное создание не должно ронять запись. */
    private Long ensureSession(Long slotId, LocalDate date) {
        Optional<SportSession> ex = state.sportSessions.findBySlotIdAndSessionDate(slotId, date);
        if (ex.isPresent()) return ex.get().id;
        try {
            return newTx.execute(st -> {
                SportSession s = new SportSession();
                s.slotId = slotId; s.sessionDate = date;
                return state.sportSessions.saveAndFlush(s).id;
            });
        } catch (DataIntegrityViolationException dup) {
            return newTx.execute(st -> state.sportSessions.findBySlotIdAndSessionDate(slotId, date).orElseThrow().id);
        }
    }

    /** Запись на занятие. Все проверки и вставка идут под блокировкой строки занятия. */
    public Map<String, Object> book(String personId, Long slotId, LocalDate date) {
        SportSlot slot = state.sportSlots.findById(slotId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Занятие не найдено"));
        if (date == null) throw bad("Не указана дата занятия");
        if (date.getDayOfWeek().getValue() != slot.dayOfWeek) throw bad("В эту дату такого занятия нет в расписании");
        Long sessionId = ensureSession(slotId, date);
        return new TransactionTemplate(newTx.getTransactionManager()).execute(st -> {
            state.sportSessions.lockById(sessionId).orElseThrow();
            SportObject obj = state.sportObjects.findById(slot.objectId).orElseThrow();
            Employee e = state.employees.findById(personId).orElse(null);
            Stay stay = state.stays.findFirstByPersonIdAndActualOutIsNull(personId).orElse(null);
            String block = blockReason(e, stay, obj, slot, date);
            if (block != null) throw bad("Записаться нельзя: " + block.toLowerCase(Locale.ROOT));
            List<SportBooking> bs = state.sportBookings.findBySessionIdAndStatus(sessionId, "BOOKED");
            if (bs.stream().anyMatch(b -> b.personId.equals(personId))) throw bad("Вы уже записаны на это занятие");
            if (obj.capacity > 0 && bs.size() >= obj.capacity) throw bad("Мест нет: занято " + bs.size() + " из " + obj.capacity);
            // Пересечение с другими записями этого человека в тот же день.
            for (SportBooking mine : state.sportBookings.findByPersonIdAndStatus(personId, "BOOKED")) {
                SportSession ms = state.sportSessions.findById(mine.sessionId).orElse(null);
                if (ms == null || !ms.sessionDate.equals(date)) continue;
                SportSlot other = state.sportSlots.findById(ms.slotId).orElse(null);
                if (other != null && other.startTime.isBefore(slot.endTime) && slot.startTime.isBefore(other.endTime))
                    throw bad("Записаться нельзя: пересекается с вашей записью на " + other.startTime);
            }
            SportBooking b = new SportBooking();
            b.sessionId = sessionId; b.personId = personId; b.fio = e.fio; b.createdAt = Instant.now();
            state.sportBookings.save(b);
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("bookingId", b.id); res.put("booked", bs.size() + 1); res.put("capacity", obj.capacity);
            return res;
        });
    }

    @Transactional
    public Map<String, Object> cancel(Long bookingId, String personId) {
        SportBooking b = state.sportBookings.findById(bookingId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Запись не найдена"));
        if (personId != null && !b.personId.equals(personId)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Это чужая запись");
        b.status = "CANCELLED";
        state.sportBookings.save(b);
        return Map.of("ok", true);
    }

    /** Записи человека: предстоящие и прошедшие. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> myBookings(String personId) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (SportBooking b : state.sportBookings.findByPersonIdAndStatus(personId, "BOOKED")) {
            SportSession ses = state.sportSessions.findById(b.sessionId).orElse(null);
            if (ses == null) continue;
            SportSlot slot = state.sportSlots.findById(ses.slotId).orElse(null);
            SportObject obj = slot == null ? null : state.sportObjects.findById(slot.objectId).orElse(null);
            if (obj == null) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("bookingId", b.id); m.put("date", ses.sessionDate); m.put("object", obj.name); m.put("type", slot.type);
            m.put("start", slot.startTime.toString()); m.put("end", slot.endTime.toString());
            m.put("attended", b.attended); m.put("past", ses.sessionDate.isBefore(state.today()));
            out.add(m);
        }
        out.sort(Comparator.comparing((Map<String, Object> m) -> (LocalDate) m.get("date")).thenComparing(m -> (String) m.get("start")));
        return out;
    }

    // ---------------------------------------------------------------- инструктор

    @Transactional(readOnly = true)
    public List<Map<String, Object>> instructors() {
        Map<String, Map<String, Object>> m = new LinkedHashMap<>();
        for (SportObject o : state.sportObjects.findAll()) {
            if (o.instructor == null) continue;
            Map<String, Object> x = m.computeIfAbsent(o.instructor, k -> {
                Map<String, Object> y = new LinkedHashMap<>();
                y.put("name", k); y.put("objects", new ArrayList<String>());
                return y;
            });
            ((List<String>) x.get("objects")).add(o.name + ", " + o.camp);
        }
        return new ArrayList<>(m.values());
    }

    /** Занятия инструктора на дату с числом записавшихся и пришедших. */
    @Transactional(readOnly = true)
    public Map<String, Object> instructorDay(String instructor, LocalDate date) {
        if (date == null) date = state.today();
        int dow = date.getDayOfWeek().getValue();
        Map<Long, SportObject> objects = new HashMap<>();
        for (SportObject o : state.sportObjects.findAll()) if (instructor == null || instructor.equals(o.instructor)) objects.put(o.id, o);
        List<Map<String, Object>> out = new ArrayList<>();
        int booked = 0, came = 0;
        for (SportSlot s : state.sportSlots.findAll()) {
            SportObject o = objects.get(s.objectId);
            if (o == null || s.dayOfWeek != dow) continue;
            SportSession ses = state.sportSessions.findBySlotIdAndSessionDate(s.id, date).orElse(null);
            List<SportBooking> bs = ses == null ? List.of() : state.sportBookings.findBySessionIdAndStatus(ses.id, "BOOKED");
            int att = (int) bs.stream().filter(b -> Boolean.TRUE.equals(b.attended)).count();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("slotId", s.id); m.put("object", o.name); m.put("camp", o.camp); m.put("type", s.type);
            m.put("start", s.startTime.toString()); m.put("end", s.endTime.toString());
            m.put("capacity", o.capacity); m.put("booked", bs.size()); m.put("attended", att);
            m.put("marked", (int) bs.stream().filter(b -> b.attended != null).count());
            out.add(m);
            booked += bs.size(); came += att;
        }
        out.sort(Comparator.comparing((Map<String, Object> m) -> (String) m.get("start")).thenComparing(m -> (String) m.get("object")));
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("date", date); res.put("today", state.today()); res.put("day", DAYS[dow - 1]);
        res.put("sessions", out); res.put("booked", booked); res.put("attended", came);
        return res;
    }

    /** Список записавшихся на занятие. */
    @Transactional(readOnly = true)
    public Map<String, Object> session(Long slotId, LocalDate date) {
        SportSlot s = state.sportSlots.findById(slotId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Занятие не найдено"));
        SportObject o = state.sportObjects.findById(s.objectId).orElseThrow();
        SportSession ses = state.sportSessions.findBySlotIdAndSessionDate(slotId, date).orElse(null);
        List<SportBooking> bs = ses == null ? new ArrayList<>() : new ArrayList<>(state.sportBookings.findBySessionIdAndStatus(ses.id, "BOOKED"));
        bs.sort(Comparator.comparing(b -> String.valueOf(b.fio)));
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("slotId", slotId); res.put("date", date); res.put("object", o.name); res.put("camp", o.camp); res.put("type", s.type);
        res.put("start", s.startTime.toString()); res.put("end", s.endTime.toString()); res.put("capacity", o.capacity);
        res.put("bookings", bs);
        res.put("booked", bs.size());
        res.put("attended", (int) bs.stream().filter(b -> Boolean.TRUE.equals(b.attended)).count());
        return res;
    }

    @Transactional
    public Map<String, Object> attendance(Long bookingId, Boolean attended) {
        SportBooking b = state.sportBookings.findById(bookingId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Запись не найдена"));
        b.attended = attended;
        state.sportBookings.save(b);
        return Map.of("ok", true);
    }

    /** Пришедший без записи: добавляется, только если остались места. */
    public Map<String, Object> walkIn(Long slotId, LocalDate date, String personId) {
        SportSlot slot = state.sportSlots.findById(slotId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Занятие не найдено"));
        if (date == null) throw bad("Укажите дату занятия");
        if (personId == null || personId.isBlank()) throw bad("Укажите табельный номер");
        Long sessionId = ensureSession(slotId, date);
        return new TransactionTemplate(newTx.getTransactionManager()).execute(st -> {
            state.sportSessions.lockById(sessionId).orElseThrow();
            SportObject obj = state.sportObjects.findById(slot.objectId).orElseThrow();
            Employee e = state.employees.findById(personId).orElseThrow(() -> bad("Сотрудник с табельным номером " + personId + " не найден"));
            Stay stay = state.stays.findFirstByPersonIdAndActualOutIsNull(personId).orElse(null);
            if (stay == null || !stay.camp.equals(obj.camp)) throw bad("Сотрудник сейчас не проживает в этом лагере");
            List<SportBooking> bs = state.sportBookings.findBySessionIdAndStatus(sessionId, "BOOKED");
            if (bs.stream().anyMatch(b -> b.personId.equals(personId))) throw bad("Сотрудник уже записан на это занятие");
            if (obj.capacity > 0 && bs.size() >= obj.capacity) throw bad("Мест нет: занято " + bs.size() + " из " + obj.capacity);
            SportBooking b = new SportBooking();
            b.sessionId = sessionId; b.personId = personId; b.fio = e.fio; b.createdAt = Instant.now();
            b.walkIn = true; b.attended = true;
            state.sportBookings.save(b);
            return Map.of("ok", true, "bookingId", b.id);
        });
    }

    /** Посещаемость по объектам за период: сколько мест было, сколько записей и сколько пришло. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> stats(LocalDate from, LocalDate to) {
        Map<Long, SportObject> objects = new LinkedHashMap<>();
        for (SportObject o : state.sportObjects.findAll()) objects.put(o.id, o);
        Map<Long, SportSlot> slots = new HashMap<>();
        Map<Long, int[]> acc = new LinkedHashMap<>();
        for (Long id : objects.keySet()) acc.put(id, new int[4]);
        for (SportSlot s : state.sportSlots.findAll()) {
            slots.put(s.id, s);
            SportObject o = objects.get(s.objectId);
            if (o == null) continue;
            for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
                if (d.getDayOfWeek().getValue() == s.dayOfWeek) { acc.get(o.id)[0]++; acc.get(o.id)[1] += o.capacity; }
            }
        }
        for (SportSession ses : state.sportSessions.findBySessionDateBetween(from, to)) {
            SportSlot s = slots.get(ses.slotId);
            if (s == null || !acc.containsKey(s.objectId)) continue;
            for (SportBooking b : state.sportBookings.findBySessionIdAndStatus(ses.id, "BOOKED")) {
                acc.get(s.objectId)[2]++;
                if (Boolean.TRUE.equals(b.attended)) acc.get(s.objectId)[3]++;
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<Long, int[]> en : acc.entrySet()) {
            SportObject o = objects.get(en.getKey());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("object", o.name); m.put("camp", o.camp); m.put("instructor", o.instructor);
            m.put("sessions", en.getValue()[0]); m.put("places", en.getValue()[1]);
            m.put("booked", en.getValue()[2]); m.put("attended", en.getValue()[3]);
            out.add(m);
        }
        return out;
    }
}
