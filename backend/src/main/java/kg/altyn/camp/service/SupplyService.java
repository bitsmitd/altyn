package kg.altyn.camp.service;

import kg.altyn.camp.domain.Entities.*;
import kg.altyn.camp.domain.Repos.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

/**
 * Склад: жилец заказывает вещь, кладовщик одобряет и выдаёт, ведёт остатки.
 * Если вещи нет, жилец просит её завезти; одинаковые пожелания складываются, а когда вещь приходит, просившие получают сообщение.
 * Набор при заезде положен один на проживание и одобрения не ждёт.
 * Расселение и проживание служба не меняет.
 */
@Service
public class SupplyService {
    /** Остаток, при котором вещь считается заканчивающейся. */
    static final int LOW = 5;
    private static final Object[][] START = {
            {"Набор при заезде (мыло, зубная паста, щётка)", 60, true}, {"Зубная паста", 40, false}, {"Зубная щётка", 30, false},
            {"Мыло", 50, false}, {"Шампунь", 25, false}, {"Бритвенный станок", 20, false}, {"Стиральный порошок", 4, false}, {"Туалетная бумага", 0, false}};

    final StateService state; final SupplyItemRepo items; final SupplyOrderRepo orders; final SupplyWishRepo wishes; final ForecastService forecast;

    public SupplyService(StateService state, SupplyItemRepo items, SupplyOrderRepo orders, SupplyWishRepo wishes, ForecastService forecast) {
        this.state = state; this.items = items; this.orders = orders; this.wishes = wishes; this.forecast = forecast;
    }

    private static ResponseStatusException bad(String m) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, m); }
    private static ResponseStatusException busy(String m) { return new ResponseStatusException(HttpStatus.CONFLICT, m); }

    /** Исходный список вещей появляется при первом обращении и после сброса данных. */
    private synchronized void seed() {
        if (items.count() > 0) return;
        for (Object[] s : START) { SupplyItem i = new SupplyItem(); i.name = (String) s[0]; i.stock = (Integer) s[1]; i.kit = (Boolean) s[2]; items.save(i); }
    }

    private static Long id(String s) {
        try { return Long.valueOf(s.trim()); } catch (Exception e) { throw bad("Выберите вещь из списка"); }
    }

    private Map<String, Object> view(SupplyOrder o) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", o.id); m.put("personId", o.personId); m.put("fio", o.fio); m.put("bed", o.bed); m.put("itemId", o.itemId); m.put("item", o.itemName);
        m.put("status", o.status); m.put("answer", o.answer); m.put("createdAt", o.createdAt); m.put("decidedAt", o.decidedAt); m.put("decidedBy", o.decidedBy); m.put("issuedAt", o.issuedAt);
        return m;
    }

    private static String key(SupplyWish w) { return w.itemId != null ? "i" + w.itemId : "n" + w.name.toLowerCase(Locale.ROOT); }

    // ------------------------------------------------------------ жилец

    /** Жилец: список вещей, мои заказы, о чём я уже просил. */
    @Transactional
    public Map<String, Object> mine(String person) {
        seed();
        Set<Long> asked = new HashSet<>();
        List<String> own = new ArrayList<>();
        for (SupplyWish w : wishes.findByPersonId(person)) { if (w.itemId != null) asked.add(w.itemId); else own.add(w.name); }
        List<SupplyOrder> my = orders.findByPersonIdOrderByIdDesc(person);
        List<Map<String, Object>> list = new ArrayList<>();
        for (SupplyItem i : items.findAll()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", i.id); m.put("name", i.name); m.put("kit", i.kit); m.put("available", i.stock > 0); m.put("asked", asked.contains(i.id));
            m.put("open", my.stream().anyMatch(o -> i.id.equals(o.itemId) && ("NEW".equals(o.status) || "APPROVED".equals(o.status))));
            list.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", list); out.put("orders", my.stream().limit(12).map(this::view).toList()); out.put("ownWishes", own);
        out.put("living", state.stays.findFirstByPersonIdAndActualOutIsNull(person).isPresent());
        return out;
    }

    /** Заказ вещи. Набор при заезде одобряется сам, остальное ждёт кладовщика. */
    @Transactional
    public synchronized Map<String, Object> order(String person, String itemId) {
        seed();
        Stay st = state.stays.findFirstByPersonIdAndActualOutIsNull(person).orElseThrow(() -> busy("Сейчас вы не проживаете в лагере: заказ со склада доступен жильцам"));
        SupplyItem i = items.findById(id(itemId)).orElseThrow(() -> bad("Такой вещи в списке нет"));
        List<SupplyOrder> my = orders.findByPersonIdOrderByIdDesc(person);
        if (my.stream().anyMatch(o -> i.id.equals(o.itemId) && ("NEW".equals(o.status) || "APPROVED".equals(o.status))))
            throw busy("Такой заказ уже есть: дождитесь выдачи или отмените его");
        if (i.kit && my.stream().anyMatch(o -> i.id.equals(o.itemId) && "ISSUED".equals(o.status) && Objects.equals(o.stayId, st.id)))
            throw busy("Набор при заезде за это проживание уже получен");
        if (i.stock <= 0) throw busy("Сейчас этой вещи нет на складе. Нажмите «Попросить завезти»: кладовщик увидит, и вам придёт сообщение, когда привезут");
        SupplyOrder o = new SupplyOrder();
        o.personId = person; o.fio = st.fio; o.bed = st.bedCode; o.itemId = i.id; o.itemName = i.name; o.stayId = st.id; o.createdAt = Instant.now();
        if (i.kit) { i.stock--; items.save(i); o.status = "APPROVED"; o.decidedAt = o.createdAt; o.decidedBy = "Система"; o.answer = "Набор при заезде положен каждому жильцу"; }
        orders.save(o);
        state.log(st.fio, "Заказ со склада", "№" + o.id + ", " + i.name + ", место " + st.bedCode + (i.kit ? ". Одобрен сам: набор при заезде" : ""));
        return view(o);
    }

    /** «Попросить завезти»: вещь из списка, которой нет, или своя строка. Одно пожелание на человека и вещь. */
    @Transactional
    public synchronized Map<String, Object> wish(String person, String itemId, String name) {
        seed();
        SupplyWish w = new SupplyWish(); w.personId = person; w.createdAt = Instant.now();
        if (itemId != null && !itemId.isBlank()) {
            SupplyItem i = items.findById(id(itemId)).orElseThrow(() -> bad("Такой вещи в списке нет"));
            if (i.stock > 0) throw busy("Эта вещь есть на складе: её можно заказать");
            w.itemId = i.id; w.name = i.name;
        } else {
            if (name == null || name.strip().length() < 2) throw bad("Напишите, что привезти");
            String n = name.strip(); if (n.length() > 60) n = n.substring(0, 60);
            final String fn = n;
            SupplyItem same = items.findAll().stream().filter(x -> x.name.equalsIgnoreCase(fn)).findFirst().orElse(null);
            if (same != null) { if (same.stock > 0) throw busy("Эта вещь есть на складе: её можно заказать"); w.itemId = same.id; w.name = same.name; } else w.name = n;
        }
        for (SupplyWish x : wishes.findByPersonId(person)) if (key(x).equals(key(w))) throw busy("Вы уже просили это завезти. Когда привезут, придёт сообщение");
        if (wishes.findByPersonId(person).size() >= 10) throw busy("У вас уже 10 пожеланий: дождитесь завоза");
        wishes.save(w);
        Employee e = state.employees.findById(person).orElse(null);
        state.log(e != null ? e.fio : person, "Просьба завезти на склад", w.name);
        Map<String, Object> out = new LinkedHashMap<>(); out.put("name", w.name);
        out.put("count", wishes.findAll().stream().filter(x -> key(x).equals(key(w))).count());
        return out;
    }

    /** Жилец отменяет свой заказ, пока вещь не выдана. Отложенная вещь возвращается в остаток. */
    @Transactional
    public synchronized Map<String, Object> cancel(Long orderId, String person) {
        SupplyOrder o = orders.findById(orderId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Заказ не найден"));
        if (person != null && !person.equals(o.personId)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Отменить можно только свой заказ");
        if (!"NEW".equals(o.status) && !"APPROVED".equals(o.status)) throw busy("Заказ уже закрыт");
        if ("APPROVED".equals(o.status)) items.findById(o.itemId).ifPresent(i -> { i.stock++; items.save(i); });
        o.status = "CANCELLED"; o.decidedAt = Instant.now(); orders.save(o);
        state.log(o.fio, "Заказ со склада отменён", "№" + o.id + ", " + o.itemName);
        return view(o);
    }

    // ------------------------------------------------------------ кладовщик

    /** Одобрить (вещь откладывается для жильца) или отказать с причиной. */
    @Transactional
    public synchronized Map<String, Object> decide(Long orderId, boolean ok, String answer, String actor) {
        SupplyOrder o = orders.findById(orderId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Заказ не найден"));
        if (!"NEW".equals(o.status)) throw busy("По этому заказу решение уже принято");
        if (ok) {
            SupplyItem i = items.findById(o.itemId).orElseThrow(() -> busy("Вещь убрана из списка: откажите в заказе"));
            if (i.stock <= 0) throw busy("На складе эта вещь закончилась. Откажите или сначала внесите завоз");
            i.stock--; items.save(i);
            o.status = "APPROVED";
            state.notify(o.personId, "Склад одобрил заказ № " + o.id + ": " + o.itemName + ". Подойдите на склад и назовите номер заказа.");
        } else {
            if (answer == null) throw bad("Напишите причину отказа: жилец её увидит");
            o.status = "REJECTED";
            state.notify(o.personId, "Склад отказал в заказе № " + o.id + " (" + o.itemName + "). " + answer);
        }
        o.answer = answer == null ? null : answer.length() > 400 ? answer.substring(0, 400) : answer;
        o.decidedAt = Instant.now(); o.decidedBy = actor; orders.save(o);
        state.log(actor, ok ? "Заказ со склада одобрен" : "В заказе со склада отказано", "№" + o.id + ", " + o.fio + ", " + o.itemName + (answer != null ? ". " + answer : ""));
        return view(o);
    }

    /** Отметить выдачу одобренного заказа. */
    @Transactional
    public synchronized Map<String, Object> issue(Long orderId, String actor) {
        SupplyOrder o = orders.findById(orderId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Заказ не найден"));
        if ("ISSUED".equals(o.status)) throw busy("Этот заказ уже выдан");
        if (!"APPROVED".equals(o.status)) throw busy("Выдать можно только одобренный заказ");
        o.status = "ISSUED"; o.issuedAt = Instant.now(); orders.save(o);
        state.notify(o.personId, "Выдано со склада: " + o.itemName + " (заказ № " + o.id + ").");
        state.log(actor, "Выдано со склада", "№" + o.id + ", " + o.fio + " (" + o.personId + "), " + o.itemName);
        return view(o);
    }

    /** Завоз: остаток растёт. Если вещи не было, просившие её получают сообщение, а их пожелания закрываются. */
    @Transactional
    public synchronized Map<String, Object> arrive(String itemId, String add, String actor) {
        seed();
        SupplyItem i = items.findById(id(itemId)).orElseThrow(() -> bad("Такой вещи в списке нет"));
        int n;
        try { n = Integer.parseInt(add.trim()); } catch (Exception e) { throw bad("Укажите, сколько привезли: целое число"); }
        if (n < 1 || n > 10000) throw bad("Количество должно быть от 1 до 10000");
        i.stock += n; items.save(i);
        int told = tell(i);
        state.log(actor, "Завоз на склад", i.name + ": +" + n + ", стало " + i.stock + (told > 0 ? ". Сообщение получили: " + told : ""));
        Map<String, Object> out = new LinkedHashMap<>(); out.put("id", i.id); out.put("name", i.name); out.put("stock", i.stock); out.put("told", told);
        return out;
    }

    /** Новая вещь в списке, например та, что просили своими словами. */
    @Transactional
    public synchronized Map<String, Object> addItem(String name, String stock, String actor) {
        seed();
        if (name == null || name.strip().length() < 2) throw bad("Напишите название вещи");
        String n = name.strip(); if (n.length() > 60) n = n.substring(0, 60);
        final String fn = n;
        if (items.findAll().stream().anyMatch(x -> x.name.equalsIgnoreCase(fn))) throw busy("Такая вещь уже есть в списке");
        int s;
        try { s = stock == null || stock.isBlank() ? 0 : Integer.parseInt(stock.trim()); } catch (Exception e) { throw bad("Остаток: целое число"); }
        if (s < 0 || s > 10000) throw bad("Остаток должен быть от 0 до 10000");
        SupplyItem i = new SupplyItem(); i.name = n; i.stock = s; items.save(i);
        // Пожелания своими словами с тем же названием привязываются к новой вещи.
        for (SupplyWish w : wishes.findAll()) if (w.itemId == null && w.name.equalsIgnoreCase(n)) { w.itemId = i.id; w.name = i.name; wishes.save(w); }
        int told = s > 0 ? tell(i) : 0;
        state.log(actor, "Новая вещь на складе", n + ", остаток " + s + (told > 0 ? ". Сообщение получили: " + told : ""));
        Map<String, Object> out = new LinkedHashMap<>(); out.put("id", i.id); out.put("name", i.name); out.put("stock", i.stock); out.put("told", told);
        return out;
    }

    private int tell(SupplyItem i) {
        List<SupplyWish> ws = wishes.findByItemId(i.id);
        for (SupplyWish w : ws) state.notify(w.personId, "На склад привезли: " + i.name + ". Теперь можно заказать.");
        wishes.deleteAll(ws);
        return ws.size();
    }

    /** Экран кладовщика (и сводка для коменданта и руководителя): задачи, заказы, остатки, пожелания, ближайший заезд. */
    @Transactional
    public Map<String, Object> desk() {
        seed();
        List<SupplyOrder> fresh = orders.findByStatusOrderByIdAsc("NEW"), ready = orders.findByStatusOrderByIdAsc("APPROVED");
        List<SupplyOrder> done = orders.findTop30ByStatusInOrderByIdDesc(List.of("ISSUED", "REJECTED", "CANCELLED"));
        List<SupplyWish> allW = wishes.findAll();
        Map<String, Map<String, Object>> agg = new LinkedHashMap<>();
        for (SupplyWish w : allW) {
            Map<String, Object> m = agg.computeIfAbsent(key(w), k -> { Map<String, Object> x = new LinkedHashMap<>(); x.put("name", w.name); x.put("itemId", w.itemId); x.put("count", 0); return x; });
            m.put("count", (Integer) m.get("count") + 1);
        }
        List<Map<String, Object>> wl = new ArrayList<>(agg.values());
        wl.sort((a, b) -> (Integer) b.get("count") - (Integer) a.get("count"));
        Map<Long, Long> issued = new HashMap<>();
        for (SupplyOrder o : orders.findAll()) if ("ISSUED".equals(o.status)) issued.merge(o.itemId, 1L, Long::sum);
        List<Map<String, Object>> il = new ArrayList<>(); int low = 0; SupplyItem kit = null;
        for (SupplyItem i : items.findAll()) {
            Map<String, Object> m = new LinkedHashMap<>();
            long held = ready.stream().filter(o -> i.id.equals(o.itemId)).count();
            m.put("id", i.id); m.put("name", i.name); m.put("kit", i.kit); m.put("stock", i.stock); m.put("held", held); m.put("low", i.stock <= LOW);
            m.put("issued", issued.getOrDefault(i.id, 0L)); m.put("wishes", allW.stream().filter(w -> i.id.equals(w.itemId)).count());
            if (i.stock <= LOW) low++;
            if (i.kit && kit == null) kit = i;
            il.add(m);
        }
        // Последняя выдача той же вещи тому же человеку: кладовщик видит её рядом с новым заказом.
        List<Map<String, Object>> fl = new ArrayList<>();
        for (SupplyOrder o : fresh) {
            Map<String, Object> m = view(o);
            orders.findByPersonIdOrderByIdDesc(o.personId).stream().filter(x -> "ISSUED".equals(x.status) && Objects.equals(x.itemId, o.itemId)).findFirst()
                    .ifPresent(x -> m.put("lastIssuedAt", x.issuedAt));
            SupplyItem i = items.findById(o.itemId).orElse(null);
            m.put("stock", i == null ? 0 : i.stock);
            fl.add(m);
        }
        Map<String, Object> todo = new LinkedHashMap<>();
        todo.put("approve", fresh.size()); todo.put("issue", ready.size()); todo.put("low", low); todo.put("wishes", wl.size());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("todo", todo); out.put("fresh", fl); out.put("ready", ready.stream().map(this::view).toList()); out.put("done", done.stream().map(this::view).toList());
        out.put("items", il); out.put("wishes", wl); out.put("lowAt", LOW);
        // Ближайший заезд по спискам отдела кадров: хватит ли наборов при заезде.
        try {
            LocalDate today = state.today();
            for (var l : forecast.futureLists()) {
                if (l.date == null || l.date.isBefore(today) || l.arrivals.isEmpty()) continue;
                Map<String, Object> next = new LinkedHashMap<>();
                int have = kit == null ? 0 : kit.stock;
                next.put("date", l.date.toString()); next.put("people", l.arrivals.size()); next.put("kits", have); next.put("lack", Math.max(0, l.arrivals.size() - have));
                out.put("next", next);
                break;
            }
        } catch (Exception ignored) { /* без списков подсказки о заезде нет */ }
        return out;
    }
}
