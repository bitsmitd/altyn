package kg.altyn.camp.service;

import kg.altyn.camp.domain.Entities.*;
import kg.altyn.camp.domain.Repos.PartnerNoteRepo;
import kg.altyn.camp.domain.Repos.SportWaitRepo;
import kg.altyn.camp.engine.Model.ParsedList;
import kg.altyn.camp.engine.Model.Row;
import kg.altyn.camp.engine.Norm;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * То, что вахтовик делает и видит сам, без коменданта: когда заезд и на какое место, записка сменщику,
 * «я заселился», «сдаю место», очередь на занятие. Ничего из этого не меняет расселение:
 * место по-прежнему назначают правила и комендант.
 */
@Service
public class WorkerService {
    final StateService state; final SyncService sync; final SportService sport;
    final PartnerNoteRepo notes; final SportWaitRepo waits;

    public WorkerService(StateService state, SyncService sync, SportService sport, PartnerNoteRepo notes, SportWaitRepo waits) {
        this.state = state; this.sync = sync; this.sport = sport; this.notes = notes; this.waits = waits;
    }

    private static ResponseStatusException bad(String m) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, m); }

    private Bed ownBed(String person) {
        for (Bed b : state.beds.findAll()) if (person.equals(b.ownerA) || person.equals(b.ownerB)) return b;
        return null;
    }

    private String fio(String tab) {
        if (tab == null) return null;
        return state.employees.findById(tab).map(e -> e.fio).orElse(tab);
    }

    /** Всё для главного экрана вахтовика одним запросом. */
    @Transactional(readOnly = true)
    public Map<String, Object> home(String person) {
        LocalDate today = state.today();
        Stay stay = state.stays.findFirstByPersonIdAndActualOutIsNull(person).orElse(null);
        Bed own = ownBed(person);
        String partner = own == null ? null : person.equals(own.ownerA) ? own.ownerB : own.ownerA;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("today", today);
        if (partner != null) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("tab", partner); p.put("fio", fio(partner));
            p.put("here", state.stays.findFirstByPersonIdAndActualOutIsNull(partner).isPresent());
            out.put("partner", p);
        }

        // ---------- скоро заезд: человек дома и есть в одном из будущих списков
        if (stay == null) {
            for (ParsedList l : sync.lists()) {
                if (l.date == null || l.date.isBefore(today)) continue;
                boolean mine = false;
                for (Row r : l.arrivals) if (person.equals(r.tab)) { mine = true; break; }
                if (!mine) continue;
                Map<String, Object> a = new LinkedHashMap<>();
                a.put("date", l.date); a.put("days", ChronoUnit.DAYS.between(today, l.date));
                if (own != null) {
                    a.put("bed", own.code); a.put("room", own.roomCode); a.put("building", own.building);
                    Stay on = state.stays.findByBedCodeOrderByDateInDesc(own.code).stream().filter(s -> s.actualOut == null).findFirst().orElse(null);
                    if (on != null) {
                        boolean leaves = false;
                        for (Row r : l.departures) if (on.personId.equals(r.tab)) { leaves = true; break; }
                        a.put("now", on.fio); a.put("nowLeaves", leaves);
                    }
                }
                out.put("arrival", a);
                break;
            }
        }

        // ---------- завтра или сегодня выезд
        if (stay != null) {
            out.put("arrivedAt", stay.arrivedAt); out.put("leftAt", stay.leftAt);
            // «Я заселился» предлагается в первые два дня после заезда.
            out.put("canArrive", stay.arrivedAt == null && stay.dateIn != null && !stay.dateIn.isBefore(today.minusDays(2)));
            if (stay.plannedOut != null) {
                long days = ChronoUnit.DAYS.between(today, stay.plannedOut);
                if (days <= 1) {
                    Map<String, Object> d = new LinkedHashMap<>();
                    d.put("date", stay.plannedOut); d.put("days", days); d.put("bed", stay.bedCode);
                    // Кто заезжает на это место: сменщик, если он есть в списке на день выезда.
                    if (partner != null) for (ParsedList l : sync.lists()) {
                        if (l.date == null || Math.abs(ChronoUnit.DAYS.between(l.date, stay.plannedOut)) > 1) continue;
                        for (Row r : l.arrivals) if (partner.equals(r.tab)) { d.put("next", fio(partner)); d.put("nextDate", l.date); }
                    }
                    out.put("departure", d);
                }
            }
        }

        // ---------- записки сменщика
        PartnerNote forMe = notes.findByToIdOrderByIdDesc(person).stream().filter(n -> n.seenAt == null).findFirst().orElse(null);
        if (forMe != null) out.put("noteForMe", view(forMe));
        PartnerNote mine = notes.findByFromIdOrderByIdDesc(person).stream().findFirst().orElse(null);
        if (mine != null && (stay == null || mine.createdAt.isAfter(Instant.now().minus(java.time.Duration.ofDays(20))))) out.put("myNote", view(mine));
        return out;
    }

    private static Map<String, Object> view(PartnerNote n) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", n.id); m.put("from", n.fromFio); m.put("text", n.text); m.put("bed", n.bedCode); m.put("createdAt", n.createdAt); m.put("seenAt", n.seenAt);
        return m;
    }

    /** Записка сменщику. Одна действующая: новая заменяет прежнюю непрочитанную. */
    @Transactional
    public Map<String, Object> leaveNote(String person, String text) {
        if (text == null || text.isBlank()) throw bad("Напишите, что передать сменщику");
        Bed own = ownBed(person);
        String partner = own == null ? null : person.equals(own.ownerA) ? own.ownerB : own.ownerA;
        if (partner == null) throw new ResponseStatusException(HttpStatus.CONFLICT, "У вас нет сменщика на этом месте: записку оставить некому");
        // Правка непрочитанной записки в первые 10 минут не шлёт сменщику второе уведомление.
        boolean quiet = false;
        for (PartnerNote old : notes.findByFromIdOrderByIdDesc(person)) if (old.seenAt == null) {
            if (old.createdAt != null && java.time.Duration.between(old.createdAt, Instant.now()).toMinutes() < 10) quiet = true;
            notes.delete(old);
        }
        PartnerNote n = new PartnerNote();
        n.fromId = person; n.fromFio = fio(person); n.toId = partner; n.bedCode = own.code;
        n.text = text.trim().length() > 380 ? text.trim().substring(0, 380) : text.trim();
        n.createdAt = Instant.now();
        notes.save(n);
        if (!quiet) state.notify(partner, "Сменщик " + n.fromFio + " оставил вам записку: «" + n.text + "»");
        return home(person);
    }

    @Transactional
    public Map<String, Object> seenNote(String person, Long id) {
        PartnerNote n = notes.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Записка не найдена"));
        if (!person.equals(n.toId)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Это чужая записка");
        if (n.seenAt == null) { n.seenAt = Instant.now(); notes.save(n); state.notify(n.fromId, "Сменщик прочитал вашу записку."); }
        return home(person);
    }

    /** Жилец сам подтверждает заезд: комендант видит, кто действительно приехал. */
    @Transactional
    public Map<String, Object> arrived(String person) {
        Stay s = state.stays.findFirstByPersonIdAndActualOutIsNull(person)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Сейчас вы не проживаете в лагере"));
        if (s.arrivedAt == null) {
            s.arrivedAt = Instant.now();
            state.stays.save(s);
            state.log(s.fio, "Жилец подтвердил заезд", s.fio + " (" + person + "): место " + s.bedCode);
        }
        return home(person);
    }

    /** Перед выездом: бельё сдал, вещи убрал. Выселяет всё равно комендант или список. */
    @Transactional
    public Map<String, Object> leaving(String person, boolean linen, boolean things) {
        Stay s = state.stays.findFirstByPersonIdAndActualOutIsNull(person)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Сейчас вы не проживаете в лагере"));
        if (s.plannedOut == null || ChronoUnit.DAYS.between(state.today(), s.plannedOut) > 1)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Сдать место можно в день выезда или накануне");
        if (!linen || !things) throw bad("Отметьте оба пункта: бельё сдано и вещи убраны");
        s.leftAt = Instant.now(); s.leftNote = "бельё сдано, вещи убраны";
        state.stays.save(s);
        state.log(s.fio, "Жилец сдал место перед выездом", s.fio + " (" + person + "): место " + s.bedCode + " — бельё сдано, вещи убраны");
        return home(person);
    }

    // ================================================================ очередь на занятие

    /** Записаться или встать в очередь. Сначала обычная запись со всеми проверками; в очередь — только если мест нет. */
    public Map<String, Object> enqueue(String person, Long slotId, LocalDate date) {
        try {
            Map<String, Object> r = new LinkedHashMap<>(sport.book(person, slotId, date));
            for (SportWait w : waits.findBySlotIdAndSessionDateOrderByIdAsc(slotId, date)) if (person.equals(w.personId)) waits.delete(w);
            r.put("booked", true);
            return r;
        } catch (ResponseStatusException e) {
            if (e.getReason() == null || !e.getReason().startsWith("Мест нет")) throw e;
        }
        return join(person, slotId, date);
    }

    /** Раз в минуту: место могло освободиться не отменой, а выездом или переселением — тогда первого из очереди тоже записываем. */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 60000, initialDelay = 90000)
    public void sweepWaits() {
        try {
            Set<String> seen = new HashSet<>();
            for (SportWait w : waits.findAll()) {
                if (w.sessionDate == null || w.sessionDate.isBefore(state.today())) { waits.delete(w); continue; }
                if (seen.add(w.slotId + "|" + w.sessionDate)) promote(w.slotId, w.sessionDate);
            }
        } catch (Exception ignored) { }
    }

    @Transactional
    synchronized Map<String, Object> join(String person, Long slotId, LocalDate date) {
        if (date == null || date.isBefore(state.today())) throw bad("Занятие уже прошло");
        List<SportWait> q = waits.findBySlotIdAndSessionDateOrderByIdAsc(slotId, date);
        int pos = 0;
        for (int i = 0; i < q.size(); i++) if (person.equals(q.get(i).personId)) pos = i + 1;
        if (pos == 0) {
            SportWait w = new SportWait();
            w.slotId = slotId; w.sessionDate = date; w.personId = person; w.fio = fio(person); w.createdAt = Instant.now();
            waits.save(w);
            pos = q.size() + 1;
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("waiting", true); r.put("position", pos);
        return r;
    }

    @Transactional
    public Map<String, Object> unwait(String person, Long slotId, LocalDate date) {
        for (SportWait w : waits.findBySlotIdAndSessionDateOrderByIdAsc(slotId, date)) if (person.equals(w.personId)) waits.delete(w);
        return Map.of("ok", true);
    }

    /** Освободилось место: записываем первого из очереди, кому занятие всё ещё подходит. */
    public void promote(Long slotId, LocalDate date) {
        if (slotId == null || date == null) return;
        for (SportWait w : waits.findBySlotIdAndSessionDateOrderByIdAsc(slotId, date)) {
            try {
                sport.book(w.personId, slotId, date);
                waits.delete(w);
                SportSlot slot = state.sportSlots.findById(slotId).orElse(null);
                SportObject obj = slot == null ? null : state.sportObjects.findById(slot.objectId).orElse(null);
                state.notify(w.personId, "Освободилось место: вы записаны на " + (obj != null ? obj.name : "занятие") + " " + Norm.ruDate(date)
                        + (slot != null ? " в " + slot.startTime : "") + ". Если не пойдёте — отмените запись.");
                return;
            } catch (ResponseStatusException e) {
                // Мест снова нет — очередь ждёт дальше. Занятие человеку больше не подходит — убираем его из очереди и пробуем следующего.
                if (e.getReason() != null && e.getReason().startsWith("Мест нет")) return;
                waits.delete(w);
            }
        }
    }

    /** Какому занятию принадлежит запись: [slotId, дата]. */
    @Transactional(readOnly = true)
    public Object[] sessionOf(Long bookingId) {
        Object[] out = new Object[2];
        state.sportBookings.findById(bookingId).flatMap(b -> state.sportSessions.findById(b.sessionId)).ifPresent(s -> { out[0] = s.slotId; out[1] = s.sessionDate; });
        return out;
    }

    /** Очередь по занятиям на дату: сколько ждут и каким по счёту стоит этот человек. */
    @Transactional(readOnly = true)
    public Map<Long, int[]> queue(LocalDate date, String person) {
        Map<Long, int[]> out = new HashMap<>();
        Map<Long, Integer> n = new HashMap<>();
        for (SportWait w : waits.findBySessionDateBetween(date, date)) {
            int pos = n.merge(w.slotId, 1, Integer::sum);
            int[] x = out.computeIfAbsent(w.slotId, k -> new int[2]);
            x[0] = pos;
            if (person != null && person.equals(w.personId)) x[1] = pos;
        }
        return out;
    }
}
