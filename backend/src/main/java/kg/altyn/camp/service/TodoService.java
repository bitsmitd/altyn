package kg.altyn.camp.service;

import kg.altyn.camp.domain.Entities.Employee;
import kg.altyn.camp.domain.Entities.GuestBooking;
import kg.altyn.camp.domain.Entities.SettlementRun;
import kg.altyn.camp.domain.Entities.Stay;
import kg.altyn.camp.engine.Model.Item;
import kg.altyn.camp.engine.Norm;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.*;

/**
 * Дела коменданта на сегодня — один список вместо обхода всех разделов:
 * кого нужно заселить, кого выселить, какие списки отдела кадров ещё не разобраны, что ждёт ответа.
 * Ничего не меняет, только собирает.
 */
@Service
public class TodoService {
    final StateService state; final SettlementService settlement; final ExtraService extra; final SyncService sync;

    public TodoService(StateService state, SettlementService settlement, ExtraService extra, SyncService sync) {
        this.state = state; this.settlement = settlement; this.extra = extra; this.sync = sync;
    }

    private static Map<String, Object> person(String id, String fio, String kind, String why, String tag) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id); m.put("fio", fio); m.put("kind", kind); m.put("why", why); m.put("tag", tag);
        return m;
    }

    @Transactional(readOnly = true)
    @SuppressWarnings("unchecked")
    public Map<String, Object> todo() {
        LocalDate today = state.today();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("today", today);

        List<Stay> active = state.stays.findByActualOutIsNull();
        Set<String> living = new HashSet<>();
        for (Stay s : active) living.add(s.personId);

        // ---------- кого нужно заселить
        List<Map<String, Object>> settle = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Map<String, Object> u : settlement.unresolved()) {
            Item it = (Item) u.get("item");
            if (!seen.add(it.key)) continue;
            Map<String, Object> m = person(it.key, it.fio, it.kind, it.reason == null ? "По правилам место не нашлось" : it.reason,
                    "из списка на " + Norm.ruDateShort((LocalDate) u.get("date")));
            m.put("department", it.department); m.put("runId", u.get("runId"));
            settle.add(m);
        }
        for (Map<String, Object> st : extra.stranded()) {
            String id = String.valueOf(st.get("id"));
            if (!seen.add(id)) continue;
            Map<String, Object> m = person(id, String.valueOf(st.get("fio")), "EMPLOYEE",
                    "Комната " + st.get("room") + " закрыта на ремонт, а человек всё ещё в ней: нужно другое место", "ремонт");
            m.put("bed", st.get("bed"));
            settle.add(m);
        }
        for (Employee e : state.employees.findAll()) {
            if (e.addedAt == null || living.contains(e.tab) || !seen.add(e.tab)) continue;
            if (!state.stays.findByPersonIdOrderByDateInDesc(e.tab).isEmpty()) continue;
            Map<String, Object> m = person(e.tab, e.fio, "EMPLOYEE", "Добавлен вручную " + Norm.ruDateShort(e.addedAt) + ", место не выбрано", "добавлен вручную");
            m.put("department", e.department);
            settle.add(m);
        }
        for (GuestBooking g : state.bookings.findAll()) {
            if (g.dateIn == null || g.dateOut == null || g.dateIn.isAfter(today) || !g.dateOut.isAfter(today)) continue;
            if (living.contains(g.id) || !seen.add(g.id)) continue;
            if (!state.stays.findByPersonIdOrderByDateInDesc(g.id).isEmpty()) continue;
            Map<String, Object> m = person(g.id, g.fio, "GUEST", "Бронь с " + Norm.ruDateShort(g.dateIn) + " по " + Norm.ruDateShort(g.dateOut) + ", гость не заселён", "гость");
            m.put("department", g.org);
            settle.add(m);
        }
        out.put("settle", settle);

        // ---------- списки отдела кадров, которые ждут коменданта
        List<Map<String, Object>> lists = new ArrayList<>();
        int missed = 0;
        // Список на дату раньше уже применённого система не принимает: про такой честно говорим, что расселить его нельзя.
        LocalDate lastApplied = null;
        for (SettlementRun r : state.runs.findAll())
            if ("APPLIED".equals(r.status) && r.runDate != null && (lastApplied == null || r.runDate.isAfter(lastApplied))) lastApplied = r.runDate;
        for (Map<String, Object> f : (List<Map<String, Object>>) sync.folder().get("files")) {
            String status = String.valueOf(f.get("status"));
            LocalDate d = (LocalDate) f.get("date");
            if (d == null || "APPLIED".equals(status) || "ERROR".equals(status) || "REPLACED".equals(status)) continue;
            String kind;
            if ("CHANGED".equals(status)) kind = "CHANGED";
            else if (d.isBefore(today)) { kind = "MISSED"; missed++; }
            else if (d.equals(today)) kind = "TODAY";
            else if ("DRAFT".equals(status)) kind = "DRAFT";
            else continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", f.get("name")); m.put("date", d); m.put("arrivals", f.get("arrivals")); m.put("departures", f.get("departures"));
            m.put("kind", kind); m.put("runId", f.get("runId")); m.put("draft", "DRAFT".equals(status)); m.put("applied", f.get("applied"));
            if (lastApplied != null && d.isBefore(lastApplied) && !Boolean.TRUE.equals(f.get("applied"))) m.put("blockedBy", lastApplied);
            lists.add(m);
        }
        out.put("lists", lists); out.put("missed", missed);

        // ---------- кого нужно выселить
        List<Map<String, Object>> leaveToday = new ArrayList<>(), overdue = new ArrayList<>();
        for (Stay s : active) {
            if (s.plannedOut == null || s.plannedOut.isAfter(today)) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", s.personId); m.put("fio", s.fio); m.put("kind", s.kind); m.put("bed", s.bedCode); m.put("plannedOut", s.plannedOut);
            m.put("days", java.time.temporal.ChronoUnit.DAYS.between(s.plannedOut, today));
            m.put("left", s.leftAt != null);
            (s.plannedOut.equals(today) ? leaveToday : overdue).add(m);
        }
        Comparator<Map<String, Object>> byDate = Comparator.comparing(m -> (LocalDate) m.get("plannedOut"));
        overdue.sort(byDate.thenComparing(m -> String.valueOf(m.get("bed"))));
        leaveToday.sort(Comparator.comparing(m -> String.valueOf(m.get("bed"))));
        out.put("leaveToday", leaveToday);
        out.put("overdueTotal", overdue.size());
        out.put("overdue", overdue.size() > 300 ? overdue.subList(0, 300) : overdue);

        // ---------- что ждёт ответа
        long tickets = state.tickets.countByStatus("NEW");
        long requests = state.moveRequests.countByStatus("NEW");
        out.put("tickets", tickets); out.put("requests", requests);

        // ---------- правки в таблицах, которые приложение само не вносит
        List<Map<String, Object>> notes = settlement.openNotes();
        out.put("notes", notes);

        int listsHot = (int) lists.stream().filter(l -> !"DRAFT".equals(l.get("kind"))).count();
        out.put("count", settle.size() + overdue.size() + leaveToday.size() + listsHot + notes.size());
        return out;
    }
}
