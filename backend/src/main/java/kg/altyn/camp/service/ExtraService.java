package kg.altyn.camp.service;

import kg.altyn.camp.domain.Entities.*;
import kg.altyn.camp.engine.Model.Item;
import kg.altyn.camp.engine.Model.Option;
import kg.altyn.camp.engine.Norm;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Надстройки над расселением и спортом: заявки о поломках, отметка о белье, помощник коменданта,
 * прогноз загрузки и выгрузка в Excel. Основная работа системы от них не зависит.
 */
@Service
public class ExtraService {
    final StateService state;
    final RoomService rooms;
    final SettlementService settlement;

    public ExtraService(StateService state, RoomService rooms, SettlementService settlement) {
        this.state = state; this.rooms = rooms; this.settlement = settlement;
    }

    private static ResponseStatusException bad(String msg) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg); }

    // ================================================================ заявки о поломках

    static final Map<String, String> CATEGORY = new LinkedHashMap<>();
    static final Map<String, String> SERVICE = new LinkedHashMap<>();
    static {
        CATEGORY.put("PLUMBING", "Сантехника"); SERVICE.put("PLUMBING", "Ремонтная служба");
        CATEGORY.put("ELECTRIC", "Электрика"); SERVICE.put("ELECTRIC", "Энергетика");
        CATEGORY.put("HEATING", "Отопление"); SERVICE.put("HEATING", "Энергетика");
        CATEGORY.put("TECH", "Техника"); SERVICE.put("TECH", "Хозслужба");
        CATEGORY.put("FURNITURE", "Мебель"); SERVICE.put("FURNITURE", "Хозслужба");
        CATEGORY.put("OTHER", "Другое"); SERVICE.put("OTHER", "Хозслужба");
    }
    /** Заявка считается просроченной, если не устранена за двое суток. */
    static final Duration OVERDUE = Duration.ofHours(48);

    Map<String, Object> view(Ticket t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", t.id); m.put("personId", t.personId); m.put("fio", t.fio);
        m.put("room", t.roomCode); m.put("building", t.building); m.put("camp", t.camp);
        m.put("category", t.category); m.put("categoryName", CATEGORY.getOrDefault(t.category, "Другое"));
        m.put("text", t.text); m.put("photo", t.photo); m.put("audio", t.audio); m.put("unlivable", t.unlivable);
        m.put("status", t.status); m.put("service", t.service); m.put("assignedBy", t.assignedBy);
        m.put("createdAt", t.createdAt); m.put("assignedAt", t.assignedAt); m.put("doneAt", t.doneAt);
        m.put("confirmed", t.confirmed);
        m.put("editedAt", t.editedAt); m.put("history", t.history); m.put("workerName", t.workerName); m.put("workerId", t.workerId); m.put("takenAt", t.takenAt);
        m.put("transcript", t.transcript); m.put("sttState", t.sttState);
        m.put("photoNote", t.photoNote); m.put("photoUrgent", t.photoUrgent); m.put("photoState", t.photoState);
        if (t.photoCategory != null) {
            m.put("photoCategoryName", CATEGORY.get(t.photoCategory)); m.put("photoService", SERVICE.get(t.photoCategory));
            m.put("photoMismatch", !"OTHER".equals(t.photoCategory) && !t.photoCategory.equals(t.category));
        }
        if (t.transcript != null) {
            // О чём говорится в голосовом: если звучит не одна тема, комендант видит обе службы.
            List<String> cats = guessAll(norm(t.transcript));
            List<String> heard = new ArrayList<>(), services = new ArrayList<>();
            for (String c : cats) { heard.add(CATEGORY.get(c)); if (!services.contains(SERVICE.get(c))) services.add(SERVICE.get(c)); }
            m.put("heard", heard); m.put("heardServices", services);
        }
        Map<String, Object> adv = advice(t);
        m.put("advice", adv);
        m.put("recommend", adv.get("service"));
        m.put("reminds", t.reminds == null ? 0 : t.reminds); m.put("remindedAt", t.remindedAt); m.put("nudgedAt", t.nudgedAt);
        m.put("control", control(t));
        m.put("overdue", !"DONE".equals(t.status) && t.createdAt != null && Duration.between(t.createdAt, Instant.now()).compareTo(OVERDUE) > 0);
        Room r = t.roomCode == null ? null : state.rooms.findById(t.roomCode).orElse(null);
        m.put("roomRepair", r != null && "REPAIR".equals(r.status));
        return m;
    }

    /** Что делать первым делом, если модель этого не сказала: по виду поломки. */
    static final Map<String, String> FIRST = Map.of(
            "PLUMBING", "Перекрыть воду в комнате и убрать воду с пола, пока идёт мастер",
            "ELECTRIC", "Обесточить комнату на щитке и не трогать розетки и провода",
            "HEATING", "Проверить, тепло ли в соседних комнатах: если холодно везде — это общая авария",
            "TECH", "Отключить прибор от розетки",
            "FURNITURE", "Не пользоваться сломанной мебелью, дверью или окном до прихода мастера",
            "OTHER", "Уточнить у жильца, что именно случилось");

    /**
     * Совет по заявке: что произошло, кого отправить и почему. Собирается из всего, что есть:
     * вид поломки от жильца, его слова и голосовое, разбор фото моделью. Решает комендант — здесь только готовое предложение.
     */
    Map<String, Object> advice(Ticket t) {
        Map<String, Object> a = new LinkedHashMap<>();
        boolean photo = "DONE".equals(t.photoState) && t.photoCategory != null && t.photoNote != null;
        boolean photoKnows = photo && !"OTHER".equals(t.photoCategory);
        String cat = photoKnows ? t.photoCategory : t.category;
        String service = SERVICE.getOrDefault(cat, "Хозслужба");
        String claimed = SERVICE.getOrDefault(t.category, "Хозслужба");
        // --- что произошло
        List<String> what = new ArrayList<>();
        if (photo) what.add("На фото: " + t.photoNote);
        if (t.text != null) what.add("Жилец пишет: «" + t.text + "»");
        if (t.transcript != null) what.add("В голосовом: «" + t.transcript + "»");
        if (what.isEmpty()) what.add("Жилец выбрал вид поломки «" + CATEGORY.getOrDefault(t.category, "Другое").toLowerCase(Locale.ROOT) + "» и ничего не добавил");
        a.put("what", what);
        // --- кого отправить и почему
        String why;
        if (photoKnows && !t.photoCategory.equals(t.category))
            why = "Жилец выбрал «" + CATEGORY.get(t.category).toLowerCase(Locale.ROOT) + "», но на фото видно другое: " + CATEGORY.get(t.photoCategory).toLowerCase(Locale.ROOT)
                    + ". Этим занимается " + service;
        else if (photoKnows) why = "Фото подтверждает то, что выбрал жилец: " + CATEGORY.get(cat).toLowerCase(Locale.ROOT) + ". Этим занимается " + service;
        else if (photo) why = "По фото поломку не разобрать, поэтому служба выбрана по виду поломки от жильца: " + CATEGORY.getOrDefault(t.category, "Другое").toLowerCase(Locale.ROOT);
        else why = "Служба выбрана по виду поломки, который указал жилец: " + CATEGORY.getOrDefault(t.category, "Другое").toLowerCase(Locale.ROOT)
                    + (t.photo == null ? ". Фото нет" : "");
        a.put("service", service); a.put("why", why);
        // --- возможно, нужна вторая служба
        Set<String> also = new LinkedHashSet<>();
        if (!claimed.equals(service)) also.add(claimed);
        if (t.transcript != null) for (String c : guessAll(norm(t.transcript))) if (!SERVICE.get(c).equals(service)) also.add(SERVICE.get(c));
        a.put("also", new ArrayList<>(also));
        // --- срочность и первое действие
        boolean urgent = Boolean.TRUE.equals(t.photoUrgent) || t.unlivable;
        a.put("urgent", urgent);
        a.put("urgentWhy", Boolean.TRUE.equals(t.photoUrgent) && t.unlivable ? "на фото видна опасность, и жилец сообщил, что жить в комнате нельзя"
                : Boolean.TRUE.equals(t.photoUrgent) ? "на фото видна опасность для людей или имущества" : t.unlivable ? "жилец сообщил, что жить в комнате нельзя" : null);
        a.put("first", t.photoAdvice != null ? t.photoAdvice : urgent ? FIRST.getOrDefault(cat, FIRST.get("OTHER")) : null);
        a.put("closeRoom", t.unlivable);
        a.put("by", photo ? "ai" : "rules");
        return a;
    }

    private static String ago(Instant from) {
        long min = Math.max(0, Duration.between(from, Instant.now()).toMinutes());
        return min < 60 ? min + " мин" : min < 48 * 60 ? (min / 60) + " ч" : (min / 1440) + " дн.";
    }

    /** Контроль исполнения: на каком шаге заявка, сколько она на нём стоит и не пора ли вмешаться. */
    Map<String, Object> control(Ticket t) {
        Map<String, Object> c = new LinkedHashMap<>();
        String stage, text; boolean stuck = false; String hint = null;
        if ("DONE".equals(t.status)) {
            stage = "DONE";
            text = Boolean.TRUE.equals(t.confirmed) ? "Устранена, жилец подтвердил" : "Служба отметила «сделано» " + ago(t.doneAt) + " назад, жилец ещё не подтвердил";
        } else if ("NEW".equals(t.status)) {
            stage = "NEW"; text = Duration.between(t.createdAt, Instant.now()).toMinutes() < 5 ? "Новая: ждёт вашего решения" : "Ждёт вашего решения " + ago(t.createdAt);
            stuck = Duration.between(t.createdAt, Instant.now()).toHours() >= 2;
            if (stuck) hint = "Заявка ещё никому не передана";
        } else if (t.workerId == null) {
            // Заявку могли закрыть, не передавая службе, а жилец вернул её в работу: тогда срок считается от подачи.
            Instant since = t.assignedAt != null ? t.assignedAt : t.createdAt;
            String svc = t.service == null ? "служба не указана" : t.service;
            stage = "ASSIGNED"; text = Duration.between(since, Instant.now()).toMinutes() < 10 ? "Передана: " + svc + ". Ждём, когда служба возьмёт в работу"
                    : "Передана: " + svc + ". Никто не взял в работу уже " + ago(since);
            stuck = Duration.between(since, Instant.now()).toHours() >= 2;
            if (stuck) hint = "Напомните службе или передайте другой";
        } else {
            Instant since = t.takenAt != null ? t.takenAt : t.assignedAt != null ? t.assignedAt : t.createdAt;
            stage = "TAKEN"; text = "В работе: " + t.workerName + ", " + ago(since);
            stuck = Duration.between(since, Instant.now()).toHours() >= 24;
            if (stuck) hint = "В работе больше суток: уточните у мастера, что мешает";
        }
        if (Boolean.FALSE.equals(t.confirmed) && !"DONE".equals(t.status)) { stuck = true; hint = "Жилец сообщил, что поломка осталась: заявка вернулась в работу"; }
        if (t.reminds != null && t.reminds > 0 && !"DONE".equals(t.status)) { stuck = true; if (hint == null) hint = "Жилец напомнил о заявке"; }
        c.put("stage", stage); c.put("text", text); c.put("stuck", stuck); c.put("hint", hint);
        return c;
    }

    /** Жилец напоминает о своей заявке: не чаще раза в 12 часов и не раньше чем через час без движения. */
    @Transactional
    public Map<String, Object> remindTicket(Long id, String person) {
        Ticket t = ticket(id);
        if (person == null || !person.equals(t.personId)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Это чужая заявка");
        if ("DONE".equals(t.status)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Заявка уже закрыта");
        Instant last = t.createdAt;
        for (Instant x : new Instant[]{t.assignedAt, t.takenAt, t.editedAt}) if (x != null && x.isAfter(last)) last = x;
        if (Duration.between(last, Instant.now()).toMinutes() < 60)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "По заявке было движение меньше часа назад. Напомнить можно через " + (60 - Duration.between(last, Instant.now()).toMinutes()) + " мин");
        if (t.remindedAt != null && Duration.between(t.remindedAt, Instant.now()).toHours() < 12)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Вы уже напоминали. Повторно — через " + (12 - Duration.between(t.remindedAt, Instant.now()).toHours()) + " ч");
        t.remindedAt = Instant.now(); t.reminds = (t.reminds == null ? 0 : t.reminds) + 1;
        state.tickets.save(t);
        state.log(t.fio, "Напоминание о поломке", t.roomCode + ", " + CATEGORY.get(t.category).toLowerCase(Locale.ROOT) + ": заявка ждёт " + ago(t.createdAt)
                + ("NEW".equals(t.status) ? ", ещё не передана службе" : t.workerId == null ? ", передана: " + t.service + ", никто не взял" : ", в работе: " + t.workerName));
        if (t.workerId != null) state.notify(t.workerId, "Жилец напоминает о заявке: комната " + t.roomCode + ", " + CATEGORY.get(t.category).toLowerCase(Locale.ROOT) + ".");
        return view(t);
    }

    /** Комендант напоминает службе о заявке, которую никто не взял или которая долго в работе. */
    @Transactional
    public Map<String, Object> nudgeTicket(Long id, String actor) {
        Ticket t = ticket(id);
        if (!"ASSIGNED".equals(t.status)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Напомнить можно только по заявке, переданной службе");
        if (t.nudgedAt != null && Duration.between(t.nudgedAt, Instant.now()).toMinutes() < 10)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Службе уже напомнили " + ago(t.nudgedAt) + " назад. Повторно — через 10 минут после напоминания");
        t.nudgedAt = Instant.now();
        state.tickets.save(t);
        if (t.workerId != null) state.notify(t.workerId, "Комендант просит ускорить: комната " + t.roomCode + ", " + CATEGORY.get(t.category).toLowerCase(Locale.ROOT) + ".");
        state.log(actor, "Службе напомнили о заявке", t.roomCode + ", " + CATEGORY.get(t.category).toLowerCase(Locale.ROOT) + " → " + t.service
                + (t.workerName != null ? " (" + t.workerName + ")" : ", никто не взял"));
        return view(t);
    }

    @Transactional
    public Map<String, Object> createTicket(Map<String, Object> body) {
        String person = str(body.get("person"));
        String category = str(body.get("category"));
        if (person == null) throw bad("Не указан работник");
        if (category == null || !CATEGORY.containsKey(category)) throw bad("Выберите, что сломалось");
        Employee e = state.employees.findById(person).orElse(null);
        Stay s = state.stays.findFirstByPersonIdAndActualOutIsNull(person).orElse(null);
        String roomCode = str(body.get("room"));
        Room room = roomCode != null ? state.rooms.findById(roomCode).orElse(null) : s != null ? state.rooms.findById(s.roomCode).orElse(null) : null;
        if (room == null) throw bad("Сейчас вы не проживаете в лагере: укажите комнату");
        Ticket t = new Ticket();
        t.personId = person; t.fio = e != null ? e.fio : s != null ? s.fio : person;
        t.roomCode = room.code; t.building = room.building; t.camp = room.camp;
        t.category = category;
        String text = str(body.get("text"));
        t.text = text == null ? null : text.length() > 900 ? text.substring(0, 900) : text;
        String photo = str(body.get("photo"));
        if (photo != null && photo.startsWith("data:image/") && photo.length() < 3_000_000) t.photo = photo;
        String audio = str(body.get("audio"));
        if (audio != null && (audio.startsWith("data:audio/") || audio.startsWith("data:video/webm") || audio.startsWith("data:video/mp4")) && audio.length() < 4_000_000) t.audio = audio;
        t.unlivable = Boolean.TRUE.equals(body.get("unlivable"));
        t.createdAt = Instant.now();
        state.tickets.save(t);
        return view(t);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> tickets(String person) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Ticket t : person == null || person.isBlank() ? state.tickets.findAllByOrderByIdDesc() : state.tickets.findByPersonIdOrderByIdDesc(person))
            out.add(view(t));
        return out;
    }

    private Ticket ticket(Long id) {
        return state.tickets.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Заявка не найдена"));
    }

    @Transactional
    public Map<String, Object> assignTicket(Long id, String service, String actor) {
        Ticket t = ticket(id);
        if ("DONE".equals(t.status)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Заявка уже закрыта");
        boolean again = "ASSIGNED".equals(t.status);
        t.service = service == null || service.isBlank() ? String.valueOf(advice(t).get("service")) : service.trim();
        // Передали другой службе: прежний мастер снимается, отсчёт начинается заново.
        if (again) { t.workerId = null; t.workerName = null; t.takenAt = null; }
        t.status = "ASSIGNED"; t.assignedAt = Instant.now(); t.assignedBy = actor;
        state.tickets.save(t);
        state.notify(t.personId, "Заявка по комнате " + t.roomCode + " (" + CATEGORY.get(t.category).toLowerCase() + ") передана: " + t.service + ".");
        state.log(actor, "Заявка о поломке передана", t.roomCode + ", " + CATEGORY.get(t.category).toLowerCase() + " → " + t.service);
        return view(t);
    }

    @Transactional
    public Map<String, Object> doneTicket(Long id, String actor) {
        Ticket t = ticket(id);
        t.status = "DONE"; t.doneAt = Instant.now(); t.confirmed = null;
        if (t.service == null) t.service = SERVICE.getOrDefault(t.category, "Хозслужба");
        state.tickets.save(t);
        state.notify(t.personId, "Поломка в комнате " + t.roomCode + " (" + CATEGORY.get(t.category).toLowerCase() + ") отмечена как устранённая. Проверьте, всё ли в порядке.");
        state.log(actor, "Заявка о поломке закрыта", t.roomCode + ", " + CATEGORY.get(t.category).toLowerCase());
        return view(t);
    }

    /** Ответ жильца после ремонта. «Нет» возвращает заявку коменданту. */
    @Transactional
    public Map<String, Object> confirmTicket(Long id, boolean ok) {
        Ticket t = ticket(id);
        t.confirmed = ok;
        // Если поломка осталась, заявка возвращается в работу той же службе (или коменданту, если службы не было).
        if (!ok) { t.status = t.service != null ? "ASSIGNED" : "NEW"; t.doneAt = null; }
        state.tickets.save(t);
        if (!ok) state.log(t.fio, "Поломка не устранена", t.roomCode + ", " + CATEGORY.get(t.category).toLowerCase() + ": жилец сообщил, что поломка осталась");
        return view(t);
    }

    // ================================================================ бельё

    @Transactional
    public Map<String, Object> linen(String personId, boolean given, String actor) {
        Stay s = state.stays.findFirstByPersonIdAndActualOutIsNull(personId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Человек сейчас не проживает"));
        s.linen = given;
        state.stays.save(s);
        if (given) state.notify(personId, "Бельё выдано. Ваше место " + s.bedCode + ".");
        return Map.of("ok", true, "linen", given);
    }

    /** Заехавшие на дату: кому бельё выдано, кому ещё нет. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> arrivals(LocalDate date) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Stay s : state.stays.arrivedOn(date == null ? state.today() : date)) {
            if (s.actualOut != null) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", s.personId); m.put("fio", s.fio); m.put("bed", s.bedCode); m.put("kind", s.kind);
            m.put("linen", Boolean.TRUE.equals(s.linen));
            m.put("arrived", s.arrivedAt != null);
            out.add(m);
        }
        out.sort(Comparator.comparing(m -> String.valueOf(m.get("bed"))));
        return out;
    }

    /** Жильцы, которые остались в комнатах на ремонте: по правилам места им не нашлось, решает комендант. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> stranded() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Room r : state.rooms.findAll()) {
            if (!"REPAIR".equals(r.status)) continue;
            for (Stay s : state.stays.findByRoomCodeAndActualOutIsNull(r.code)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", s.personId); m.put("fio", s.fio); m.put("bed", s.bedCode); m.put("room", r.code); m.put("plannedOut", s.plannedOut);
                out.add(m);
            }
        }
        out.sort(Comparator.comparing(m -> String.valueOf(m.get("bed"))));
        return out;
    }

    // ================================================================ прогноз загрузки

    /**
     * Загрузка по дням вперёд. Место, закреплённое за парой сменщиков, считается занятым всегда:
     * один уезжает, второй в тот же день приезжает. Гости и новички без пары освобождают место по плану,
     * будущие гости добавляются по броням.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> forecast(int days) {
        LocalDate today = state.today();
        Set<String> guestB = new HashSet<>(state.guestBuildings());
        Map<String, Room> roomMap = new HashMap<>();
        for (Room r : state.rooms.findAll()) roomMap.put(r.code, r);
        Map<String, Bed> bedMap = new HashMap<>();
        Map<String, Integer> capacity = new TreeMap<>();
        Map<String, String> campOf = new HashMap<>();
        for (Bed b : state.beds.findAll()) {
            bedMap.put(b.code, b);
            Room r = roomMap.get(b.roomCode);
            campOf.put(b.building, b.camp);
            if (r != null && !"REPAIR".equals(r.status)) capacity.merge(b.building, 1, Integer::sum);
            else capacity.putIfAbsent(b.building, 0);
        }
        List<Stay> stays = state.stays.findByActualOutIsNull();
        Set<String> seenGuests = new HashSet<>(state.stays.guestIdsWithStay());
        List<GuestBooking> bookings = state.bookings.findAll();
        String guestBuilding = guestB.isEmpty() ? null : guestB.iterator().next();

        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < days; i++) {
            LocalDate d = today.plusDays(i);
            Map<String, Integer> used = new TreeMap<>();
            for (String b : capacity.keySet()) used.put(b, 0);
            for (Stay s : stays) {
                Bed b = bedMap.get(s.bedCode);
                boolean pair = b != null && b.ownerA != null && b.ownerB != null && "EMPLOYEE".equals(s.kind);
                if (pair || s.plannedOut == null || s.plannedOut.isAfter(d)) used.merge(s.building, 1, Integer::sum);
            }
            int guestsDue = 0;
            for (GuestBooking g : bookings) {
                if (seenGuests.contains(g.id) || g.dateIn == null || g.dateOut == null) continue;
                if (!g.dateIn.isAfter(d) && g.dateOut.isAfter(d)) {
                    guestsDue++;
                    // Женщины-гости живут на женском этаже, остальные — в гостевом корпусе.
                    if (guestBuilding != null && !"F".equals(g.sex)) used.merge(guestBuilding, 1, Integer::sum);
                }
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("date", d);
            row.put("used", used);
            row.put("guestsDue", guestsDue);
            List<String> shortage = new ArrayList<>();
            for (Map.Entry<String, Integer> en : used.entrySet()) {
                int cap = capacity.getOrDefault(en.getKey(), 0);
                if (en.getValue() > cap) shortage.add(en.getKey() + ": не хватит " + (en.getValue() - cap) + " мест");
                else if (en.getValue() == cap && guestB.contains(en.getKey())) shortage.add(en.getKey() + ": мест впритык, запаса нет");
            }
            row.put("shortage", shortage);
            rows.add(row);
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("today", today); res.put("capacity", capacity); res.put("camps", campOf); res.put("guestBuildings", guestB); res.put("days", rows);
        return res;
    }

    // ================================================================ выгрузка в Excel

    private static CellStyle head(Workbook wb) {
        CellStyle st = wb.createCellStyle();
        Font f = wb.createFont(); f.setBold(true);
        st.setFont(f);
        st.setFillForegroundColor(IndexedColors.GOLD.getIndex());
        st.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        return st;
    }

    private static void row(Sheet sh, int n, CellStyle st, Object... vals) {
        Row r = sh.createRow(n);
        for (int i = 0; i < vals.length; i++) {
            Cell c = r.createCell(i);
            Object v = vals[i];
            if (v instanceof Number) c.setCellValue(((Number) v).doubleValue()); else c.setCellValue(v == null ? "" : String.valueOf(v));
            if (st != null) c.setCellStyle(st);
        }
    }

    private static byte[] bytes(Workbook wb, int... widths) throws Exception {
        for (int s = 0; s < wb.getNumberOfSheets(); s++) {
            Sheet sh = wb.getSheetAt(s);
            for (int i = 0; i < 14; i++) sh.setColumnWidth(i, 256 * (i < widths.length ? widths[i] : 18));
            sh.createFreezePane(0, 1);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        wb.write(out);
        wb.close();
        return out.toByteArray();
    }

    private static String shiftRu(String s) { return "DAY".equals(s) ? "Дневная" : "NIGHT".equals(s) ? "Ночная" : ""; }

    /** Кто где живёт сейчас: одна строка на человека, с соседями и сменщиком. Второй лист — свободные места. */
    @Transactional(readOnly = true)
    public byte[] exportLiving() throws Exception {
        Workbook wb = new XSSFWorkbook();
        CellStyle st = head(wb);
        Sheet sh = wb.createSheet("Проживание");
        row(sh, 0, st, "Лагерь", "Корпус", "Комната", "Место", "Кто", "Таб. № / бронь", "ФИО", "Подразделение", "Смена", "Заехал", "Выезд по плану", "Соседи по комнате", "Сменщик");
        List<Stay> stays = new ArrayList<>(state.stays.findByActualOutIsNull());
        stays.sort(Comparator.comparing(s -> s.bedCode));
        Map<String, List<Stay>> byRoom = new HashMap<>();
        for (Stay s : stays) byRoom.computeIfAbsent(s.roomCode, k -> new ArrayList<>()).add(s);
        Map<String, Employee> emps = new HashMap<>();
        for (Employee e : state.employees.findAll()) emps.put(e.tab, e);
        Map<String, GuestBooking> guests = new HashMap<>();
        for (GuestBooking g : state.bookings.findAll()) guests.put(g.id, g);
        Map<String, Bed> beds = new HashMap<>();
        for (Bed b : state.beds.findAll()) beds.put(b.code, b);
        int n = 1;
        for (Stay s : stays) {
            Employee e = emps.get(s.personId);
            GuestBooking g = guests.get(s.personId);
            List<String> mates = new ArrayList<>();
            for (Stay o : byRoom.get(s.roomCode)) if (!o.personId.equals(s.personId)) mates.add(o.fio);
            Bed b = beds.get(s.bedCode);
            String partner = "";
            if (b != null && e != null) {
                String pt = s.personId.equals(b.ownerA) ? b.ownerB : s.personId.equals(b.ownerB) ? b.ownerA : null;
                Employee pe = pt == null ? null : emps.get(pt);
                partner = pe != null ? pe.fio : pt == null ? "" : pt;
            }
            row(sh, n++, null, s.camp, s.building, s.roomCode, s.bedCode, "GUEST".equals(s.kind) ? "Гость" : "Сотрудник", s.personId, s.fio,
                    e != null ? e.department : g != null ? g.org : "", e != null ? shiftRu(e.shift) : "",
                    Norm.ruDate(s.dateIn), s.plannedOut == null ? "" : Norm.ruDate(s.plannedOut), String.join(", ", mates), partner);
        }
        Sheet fr = wb.createSheet("Свободные места");
        row(fr, 0, st, "Лагерь", "Корпус", "Комната", "Место", "Этаж", "Женский этаж", "В комнате живёт", "Смена комнаты");
        n = 1;
        for (Map<String, Object> f : rooms.freeBeds(null))
            row(fr, n++, null, f.get("camp"), f.get("building"), f.get("room"), f.get("bed"), f.get("floor"),
                    Boolean.TRUE.equals(f.get("femaleFloor")) ? "да" : "", f.get("roomOccupied"), shiftRu(str(f.get("roomShift"))));
        return bytes(wb, 22, 9, 11, 13, 12, 14, 32, 28, 11, 12, 14, 44, 30);
    }

    /** Итог расселения на дату: кто куда заселён и почему, кто остался без места. */
    @Transactional(readOnly = true)
    public byte[] exportRun(Long id) throws Exception {
        SettlementService.RunView v = settlement.get(id);
        Workbook wb = new XSSFWorkbook();
        CellStyle st = head(wb);
        Sheet sh = wb.createSheet("Расселение " + Norm.ruDate(v.date));
        row(sh, 0, st, "Таб. № / бронь", "ФИО", "Кто", "Подразделение", "Смена", "Корпус", "Комната", "Место", "Итог", "Почему это место", "Замечания");
        int n = 1;
        if (v.plan != null) for (Item it : v.plan.items) {
            String status = "PLACED".equals(it.status) ? "Размещён" : "NEEDS_DECISION".equals(it.status) ? "Требует решения"
                    : "NO_PLACE".equals(it.status) ? "Не хватило места" : "Пропущен";
            row(sh, n++, null, it.key, it.fio, "GUEST".equals(it.kind) ? "Гость" : it.isNew ? "Новый сотрудник" : "Сотрудник", it.department,
                    shiftRu(it.shift), it.building, it.room, it.bed, status, it.reason, String.join("; ", it.warnings));
        }
        return bytes(wb, 14, 32, 16, 28, 11, 9, 11, 13, 18, 70, 50);
    }

    // ================================================================ помощник коменданта

    static final Pattern ROOM = Pattern.compile("(?<![а-яa-z0-9])([пл])\\s*-?\\s*(\\d)\\s*[-\\s]?\\s*(\\d{3})(?:\\s*-\\s*(\\d))?(?!\\d)");
    static final Pattern BUILDING = Pattern.compile("(?<![а-яa-z0-9])([пл])\\s*-?\\s*(\\d)(?!\\d)");
    static final Pattern TAB = Pattern.compile("(?<!\\d)(\\d{4})(?!\\d)");
    static final Set<String> STOP = new HashSet<>(Arrays.asList(("найди найти покажи показать где живет живут кто комнату комната комнате место в на из по его ее ее эту этого этот эта это человека "
            + "сотрудника работника пересели переселить переведи пересади другую другое другой туда потому что причина у него нее аллергия пожалуйста мне и а с карточку открой закрой ремонт "
            + "сколько свободных мест свободно заявки поломки поломках выезжает выезжают завтра сегодня гостя гость почему зачем поселен поселили поселился заселен заселили заселился "
            + "получил дали досталось остался осталась без места живет живёт именно там тут здесь так этом корпусе корпус попал попала не нет").split(" ")));

    private static String str(Object o) { String s = o == null ? null : String.valueOf(o).trim(); return s == null || s.isEmpty() ? null : s; }

    static String norm(String s) {
        return s.toLowerCase(Locale.ROOT).replace('ё', 'е').replaceAll("[«»\"“”!?]", " ").replaceAll("\\s+", " ").trim();
    }

    static Map<String, Object> say(String kind, String title) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kind", kind); m.put("title", title);
        return m;
    }

    static String reason(String raw, String... after) {
        String low = raw.toLowerCase(Locale.ROOT);
        for (String a : after) {
            int i = low.indexOf(a);
            if (i >= 0) {
                String r = raw.substring(i + a.length()).replaceAll("^[\\s,.:—-]+", "").trim();
                if (!r.isEmpty()) return r.replaceAll("[.»\"]+$", "");
            }
        }
        int c = raw.indexOf(',');
        if (c >= 0) {
            String r = raw.substring(c + 1).replaceAll("^(\\s*(потому что|причина|так как)\\s*:?)", "").trim();
            if (!r.isEmpty()) return r.replaceAll("[.»\"]+$", "");
        }
        return null;
    }

    /** Слова команды, похожие на фамилию и имя: всё, что не служебное слово и не номер. */
    private List<String> nameWords(String t) {
        String rest = ROOM.matcher(t).replaceAll(" ");
        rest = BUILDING.matcher(rest).replaceAll(" ");
        int cut = rest.indexOf(',');
        if (cut >= 0) rest = rest.substring(0, cut);
        List<String> out = new ArrayList<>();
        for (String w : rest.replaceAll("[.:;]", " ").split(" ")) {
            if (w.length() < 3 || STOP.contains(w) || w.matches("\\d+")) continue;
            // Фамилия в речи склоняется («Иванова», «Иванову»): ищем по основе слова.
            out.add(w.length() > 5 ? w.substring(0, w.length() - 1) : w);
            if (out.size() == 2) break;
        }
        return out;
    }

    /** Кого имеет в виду комендант: табельный номер, фамилия или человек, открытый на экране. */
    Object findPerson(String t, String ctxPerson) {
        Matcher m = TAB.matcher(ROOM.matcher(t).replaceAll(" "));
        if (m.find() && (state.employees.existsById(m.group(1)))) return m.group(1);
        List<String> words = nameWords(t);
        if (!words.isEmpty()) {
            List<Map<String, Object>> found = rooms.people(words.get(0), false);
            if (words.size() > 1 && found.size() > 1) {
                String second = Norm.key(words.get(1));
                List<Map<String, Object>> narrow = new ArrayList<>();
                for (Map<String, Object> p : found) if (Norm.key(String.valueOf(p.get("fio"))).contains(second)) narrow.add(p);
                if (!narrow.isEmpty()) found = narrow;
            }
            if (found.size() == 1) return String.valueOf(found.get(0).get("id"));
            if (!found.isEmpty()) return found;
        }
        return ctxPerson;
    }

    private static String roomCode(Matcher m) {
        return (m.group(1).equals("п") ? "П" : "Л") + m.group(2) + "-" + m.group(3);
    }

    /**
     * Разбор команды. Ничего не меняет: для действий возвращает предпросмотр и описание действия,
     * которое выполняется отдельным запросом после подтверждения.
     */
    @Transactional(readOnly = true)
    /** Все темы, которые звучат в тексте: одна поломка может касаться двух служб. */
    static List<String> guessAll(String t) {
        List<String> out = new ArrayList<>();
        if (t.matches(".*(труб|теч|протек|кран|унитаз|душ|раковин|канализ|смесител|затоп|вода|воды).*")) out.add("PLUMBING");
        if (t.matches(".*(розет|ламп|электр|провод|выключател|искр|свет|замыка|ток).*")) out.add("ELECTRIC");
        if (t.matches(".*(батаре|отоплен|холодно|не греет|радиатор).*")) out.add("HEATING");
        if (t.matches(".*(телевиз|холодильник|чайник|стиральн|кондиционер|микроволн).*")) out.add("TECH");
        if (t.matches(".*(кроват|шкаф|стул|стол|двер|замок|окн|тумб|полк|матрас).*")) out.add("FURNITURE");
        return out;
    }

    /** По словам команды определяет вид поломки. Если слова не подсказали — «Другое», комендант поправит. */
    static String guessCategory(String t) {
        if (t.matches(".*(труб|теч|протек|кран|унитаз|душ|раковин|канализ|смесител|затоп).*")) return "PLUMBING";
        if (t.matches(".*(розет|ламп|электр|провод|выключател|искр|нет света|свет не|не горит).*")) return "ELECTRIC";
        if (t.matches(".*(батаре|отоплен|холодно|не греет|радиатор).*")) return "HEATING";
        if (t.matches(".*(телевиз|холодильник|чайник|стиральн|кондиционер|микроволн).*")) return "TECH";
        if (t.matches(".*(кроват|шкаф|стул|стол|двер|замок|окн|тумб|полк|матрас).*")) return "FURNITURE";
        return "OTHER";
    }

    public Map<String, Object> assistant(String text, String ctxRoom, String ctxPerson) { return assistant(text, ctxRoom, ctxPerson, false); }

    public Map<String, Object> assistant(String text, String ctxRoom, String ctxPerson, boolean hasPhoto) {
        if ((text == null || text.isBlank()) && hasPhoto) text = "прикрепи фото";
        if (text == null || text.isBlank()) return say("unknown", "Скажите или напишите команду");
        String raw = text.trim();
        String t = norm(raw);
        Matcher rm = ROOM.matcher(t);
        String room = null, bed = null;
        if (rm.find()) { room = roomCode(rm); if (rm.group(4) != null) bed = room + "-" + rm.group(4); }
        Matcher bm = BUILDING.matcher(ROOM.matcher(t).replaceAll(" "));
        String building = bm.find() ? (bm.group(1).equals("п") ? "П" : "Л") + bm.group(2) : null;

        // --- фото поломки: найти заявку по комнате и прикрепить к ней, а если заявки нет — завести новую
        boolean repairCmd = t.contains("ремонт") && (t.contains("закр") || t.contains("постав"));
        boolean aboutTicket = room != null && (t.contains("заявк") || t.contains("полом"));
        if (!repairCmd && (hasPhoto || t.contains("фото") || t.contains("снимок") || t.contains("прикреп") || aboutTicket)) {
            String code = room != null ? room : ctxRoom;
            if (code == null) return say("unknown", hasPhoto ? "К какой комнате относится фото? Назовите номер, например «прикрепи к П2-214»"
                    : "Не понял, о какой комнате речь. Назовите номер, например «покажи заявку по П2-214»");
            if (!state.rooms.existsById(code)) return say("unknown", "Комнаты " + code + " нет в справочнике");
            Ticket tk = state.tickets.findAllByOrderByIdDesc().stream()
                    .filter(x -> code.equals(x.roomCode) && !"DONE".equals(x.status)).findFirst().orElse(null);
            if (!hasPhoto) {
                if (tk == null) return say("text", "Открытых заявок по комнате " + code + " нет. Приложите фото кнопкой с камерой — заведу заявку");
                Map<String, Object> res = say("nav", "Заявка №" + tk.id + " по комнате " + code + ": " + CATEGORY.get(tk.category)
                        + (tk.photo == null ? ". Фото в ней нет: приложите его кнопкой с камерой и повторите команду" : ", фото есть"));
                res.put("go", "tickets"); res.put("focus", tk.id);
                return res;
            }
            Map<String, Object> a = new LinkedHashMap<>();
            Map<String, Object> res;
            if (tk != null) {
                res = say("attach", "Понял: прикрепить фото к заявке №" + tk.id + " («" + CATEGORY.get(tk.category) + "», комната " + code + ")."
                        + (tk.photo != null ? " Прежнее фото будет заменено." : ""));
                a.put("type", "attachPhoto"); a.put("ticket", tk.id);
                res.put("yes", "Прикрепить фото");
            } else {
                String cat = guessCategory(t);
                res = say("attach", "Открытой заявки по комнате " + code + " нет. Понял: завести заявку «" + CATEGORY.get(cat)
                        + "» и прикрепить фото. Рекомендуемая служба: " + SERVICE.get(cat) + ".");
                a.put("type", "newTicket"); a.put("room", code); a.put("category", cat); a.put("text", raw);
                res.put("yes", "Завести заявку с фото");
            }
            res.put("action", a);
            return res;
        }

        // --- почему человек не поселён или живёт именно здесь: ответ берётся из объяснений расселения
        if (t.contains("почему") || t.contains("зачем") || t.contains("по какой причине")) {
            Object who = findPerson(t, null);
            if (who == null) {
                Found f = findInLists(t);
                if (f != null) return why(state.employees.existsById(f.item().key) ? f.item().key : null, f);
                who = ctxPerson;
            }
            if (who == null) return say("unknown", "Не понял, о ком вопрос. Назовите фамилию или табельный номер, например «почему Асанов не поселён»");
            if (who instanceof List) {
                Map<String, Object> res = say("people", "Нашлось несколько человек. Уточните, о ком вопрос");
                res.put("people", who);
                return res;
            }
            return why((String) who, null);
        }

        // --- закрыть комнату на ремонт
        if (repairCmd) {
            String code = room != null ? room : ctxRoom;
            if (code == null) return say("unknown", "Не понял, какую комнату закрыть. Назовите номер, например «закрой комнату П2-214 на ремонт»");
            Room r = state.rooms.findById(code).orElse(null);
            if (r == null) return say("unknown", "Комнаты " + code + " нет в справочнике");
            if ("REPAIR".equals(r.status)) return say("text", "Комната " + code + " уже закрыта на ремонт");
            String why = reason(raw, "на ремонт", "ремонт");
            Map<String, Object> res = say("repair", "Понял: закрыть комнату " + code + " на ремонт." + (why != null ? " Причина: " + why + "." : ""));
            res.put("preview", rooms.repair(code, true, false, null));
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("type", "repair"); a.put("room", code); a.put("reason", why);
            res.put("action", a);
            res.put("yes", "Закрыть комнату и переселить");
            return res;
        }

        // --- переселить человека
        if (t.contains("пересел") || t.contains("перевед") || t.contains("пересад") || t.contains("перемест")) {
            Object who = findPerson(t, ctxPerson);
            if (who == null) return say("unknown", "Не понял, кого переселить. Назовите фамилию или табельный номер");
            if (who instanceof List) {
                Map<String, Object> res = say("people", "Нашлось несколько человек. Уточните, кого переселить");
                res.put("people", who);
                return res;
            }
            String id = (String) who;
            Map<String, Object> p = rooms.person(id);
            Stay st = (Stay) p.get("stay");
            Employee e = (Employee) p.get("employee");
            String fio = e != null ? e.fio : st != null ? st.fio : id;
            if (st == null) return say("text", fio + " сейчас не проживает, переселять некого");
            String why = reason(raw, "потому что", "причина", "так как");
            Item sug = rooms.suggest(id);
            String target = bed;
            if (target == null && room != null) {
                for (Map<String, Object> f : rooms.freeBeds(null)) if (room.equals(f.get("room"))) { target = String.valueOf(f.get("bed")); break; }
                if (target == null) return say("text", state.rooms.existsById(room) ? "В комнате " + room + " нет свободных мест" : "Комнаты " + room + " нет в справочнике");
            }
            Map<String, Object> res;
            if (target != null) {
                final String tb = target;
                Option o = sug.options.stream().filter(x -> tb.equals(x.bed)).findFirst().orElse(null);
                res = say("move", "Понял: переселить " + fio + " с места " + st.bedCode + " на место " + target + "." + (why != null ? " Причина: " + why + "." : ""));
                res.put("violations", o == null ? List.of() : o.violations);
                res.put("note", o == null ? "Система проверит пол, занятость и смену при переселении" : o.note);
                Map<String, Object> a = new LinkedHashMap<>();
                a.put("type", "move"); a.put("person", id); a.put("bed", target); a.put("reason", why);
                res.put("action", a);
                res.put("yes", "Переселить");
            } else {
                res = say("moveOptions", "Понял: переселить " + fio + " (сейчас " + st.bedCode + ")." + (why != null ? " Причина: " + why + "." : "") + " Выберите место");
                res.put("options", sug.options);
                res.put("person", id); res.put("reason", why);
            }
            res.put("fio", fio);
            return res;
        }

        // --- кто живёт в комнате
        if (room != null && (t.contains("кто") || t.contains("жив") || t.contains("покаж") || t.contains("комнат"))) {
            if (!state.rooms.existsById(room)) return say("unknown", "Комнаты " + room + " нет в справочнике");
            Map<String, Object> res = say("room", "Комната " + room);
            res.put("room", rooms.room(room));
            return res;
        }

        // --- свободные места
        if (t.contains("свобод")) {
            int free = 0;
            List<Map<String, Object>> rows = new ArrayList<>();
            for (Map<String, Object> b : rooms.buildings()) {
                if (building != null && !building.equals(b.get("code"))) continue;
                free += (Integer) b.get("free");
                rows.add(b);
            }
            if (rows.isEmpty()) return say("unknown", "Корпуса " + building + " нет в справочнике");
            Map<String, Object> res = say("free", (building != null ? "В корпусе " + building : "В двух лагерях") + " свободно мест: " + free);
            res.put("buildings", rows);
            return res;
        }

        // --- кто выезжает
        if (t.contains("выезжа") || t.contains("уезжа")) {
            LocalDate d = t.contains("завтра") ? state.today().plusDays(1) : state.today();
            List<Map<String, Object>> list = new ArrayList<>();
            for (Stay s : state.stays.findByActualOutIsNull()) {
                if (!d.equals(s.plannedOut)) continue;
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", s.personId); m.put("fio", s.fio); m.put("bed", s.bedCode); m.put("kind", s.kind);
                list.add(m);
            }
            list.sort(Comparator.comparing(m -> String.valueOf(m.get("bed"))));
            Map<String, Object> res = say("people", "По плану " + Norm.ruDate(d) + " выезжает: " + list.size() + " чел.");
            res.put("people", list);
            return res;
        }

        // --- заявки о поломках
        if (t.contains("заявк") || t.contains("полом")) {
            long open = state.tickets.findAll().stream().filter(x -> !"DONE".equals(x.status)).count();
            Map<String, Object> res = say("nav", "Открытых заявок о поломках: " + open);
            res.put("go", "tickets");
            return res;
        }

        // --- найти человека
        Object who = findPerson(t, null);
        if (who instanceof String) {
            Map<String, Object> res = say("person", "Нашёл");
            res.put("person", who);
            List<Map<String, Object>> one = rooms.people((String) who, false);
            res.put("people", one.size() > 8 ? one.subList(0, 8) : one);
            return res;
        }
        if (who instanceof List) {
            List<?> l = (List<?>) who;
            Map<String, Object> res = say("people", "Нашлось: " + l.size() + " чел.");
            res.put("people", l.size() > 12 ? l.subList(0, 12) : l);
            return res;
        }
        return say("unknown", "Не понял команду. Попробуйте: «найди Иванова», «кто живёт в П2-310», «сколько свободных мест в Л1», «закрой комнату П2-214 на ремонт»");
    }

    /** Выполнение действия помощника после подтверждения. Причина, названная комендантом, попадает в журнал. */
    @Transactional
    /** Человек из списка: применённого, где он остался без места, или загруженного, но ещё не применённого. */
    private record Found(Item item, LocalDate date, boolean preview) {}

    private List<Found> planItems() {
        List<Found> out = new ArrayList<>();
        for (Map<String, Object> u : settlement.unresolved()) out.add(new Found((Item) u.get("item"), (LocalDate) u.get("date"), false));
        for (SettlementService.RunView v : settlement.list()) {
            if (!"PREVIEW".equals(v.status)) continue;
            SettlementService.RunView full = settlement.get(v.id);
            if (full.plan != null) for (Item x : full.plan.items) out.add(new Found(x, full.date, true));
        }
        return out;
    }

    /** Ищет человека в списках по табельному номеру или фамилии: так находятся новички, которых ещё нет в справочнике. */
    private Found findInLists(String t) {
        List<String> words = nameWords(t);
        Found hit = null;
        for (Found f : planItems()) {
            String fio = f.item().fio == null ? "" : Norm.key(f.item().fio);
            boolean byTab = f.item().key != null && (" " + t + " ").contains(" " + f.item().key.toLowerCase(Locale.ROOT) + " ");
            boolean byName = !words.isEmpty() && words.stream().allMatch(w -> fio.contains(Norm.key(w)));
            if (!(byTab || byName)) continue;
            if (hit == null || (!"PLACED".equals(f.item().status) && "PLACED".equals(hit.item().status))) hit = f;
        }
        return hit;
    }

    /** Объяснение по человеку: где живёт и почему, либо почему остался без места и что можно сделать. */
    private Map<String, Object> why(String id, Found given) {
        List<String> lines = new ArrayList<>();
        Map<String, Object> res;
        Map<String, Object> p = id == null ? Map.of() : rooms.person(id);
        Stay st = (Stay) p.get("stay");
        Employee e = (Employee) p.get("employee");
        String fio = e != null ? e.fio : st != null ? st.fio : given != null ? given.item().fio : id;
        if (st != null) {
            res = say("why", fio + " живёт на месте " + st.bedCode + " с " + Norm.ruDate(st.dateIn));
            boolean initial = st.note == null || st.note.isBlank() || st.note.startsWith("Исходные данные");
            lines.add(initial ? "Причина не записана: это место из исходного заселения, до первого расселения в системе"
                    : "Почему это место: " + st.note);
            if (e != null) lines.add("По справочнику: " + (e.department != null ? e.department : "подразделение не указано")
                    + ", " + (e.camp != null ? e.camp : "лагерь не указан") + ", " + ("NIGHT".equals(e.shift) ? "ночная" : "дневная") + " смена");
        } else {
            Found f = given;
            if (f == null && id != null) for (Found x : planItems()) if (id.equals(x.item().key)) { f = x; break; }
            if (f == null) {
                res = say("why", fio + " сейчас не проживает в лагере");
                lines.add("Человек либо выехал, либо ещё не приезжал. Спорных решений по нему нет");
                Object own = p.get("ownBed");
                if (own instanceof Bed) lines.add("Закреплённое место: " + ((Bed) own).code + ". Оно будет занято, когда человек появится в списке на заезд");
            } else {
                Item it = f.item();
                String tail = f.preview() ? " (список загружен, но ещё не применён)" : "";
                if ("PLACED".equals(it.status)) {
                    res = say("why", fio + ": по списку на " + Norm.ruDate(f.date()) + " получит место " + it.bed + tail);
                    lines.add("Почему это место: " + it.reason);
                } else {
                    res = say("why", fio + " не поселён по списку на " + Norm.ruDate(f.date()) + tail);
                    lines.add(("NO_PLACE".equals(it.status) ? "Не хватило места: " : "Нужно решение коменданта: ") + it.reason);
                    lines.addAll(it.hints);
                    int n = 0;
                    for (Option o : it.options) {
                        lines.add("Вариант: место " + o.bed + (o.violations.isEmpty() ? " — правила не нарушаются" : " — отступление от правил: " + String.join("; ", o.violations)));
                        if (++n == 3) break;
                    }
                    if (it.options.isEmpty()) lines.add("Свободных мест для этого человека система не нашла");
                    res.put("go", "settlement");
                }
                for (String w : it.warnings) lines.add("Расхождение в данных: " + w);
            }
        }
        res.put("lines", lines);
        if (e != null || st != null) res.put("person", id);
        return res;
    }

    public Map<String, Object> assistantDo(Map<String, Object> a, String actor) {
        String type = str(a.get("type")), why = str(a.get("reason"));
        if ("repair".equals(type)) {
            Map<String, Object> r = rooms.repair(str(a.get("room")), true, true, actor);
            if (why != null) state.log(actor, "Причина закрытия комнаты", a.get("room") + ": " + why + " (сказано помощнику)");
            return r;
        }
        if ("move".equals(type)) {
            Map<String, Object> r = rooms.move(str(a.get("person")), str(a.get("bed")), actor);
            if (why != null) state.log(actor, "Причина переселения", a.get("person") + " → " + a.get("bed") + ": " + why + " (сказано помощнику)");
            return r;
        }
        if ("attachPhoto".equals(type) || "newTicket".equals(type)) {
            String photo = str(a.get("photo"));
            if (photo == null || !photo.startsWith("data:image/") || photo.length() >= 3_000_000) throw bad("Фото не приложено или слишком большое");
            Ticket t;
            if ("attachPhoto".equals(type)) {
                t = state.tickets.findById(Long.valueOf(String.valueOf(a.get("ticket")))).orElseThrow(() -> bad("Заявка не найдена"));
                t.photo = photo;
                state.tickets.save(t);
                state.log(actor, "Фото к заявке о поломке", "Заявка №" + t.id + ", комната " + t.roomCode + " (через помощника)");
            } else {
                Room room = state.rooms.findById(str(a.get("room"))).orElseThrow(() -> bad("Комната не найдена"));
                String cat = str(a.get("category"));
                t = new Ticket();
                t.fio = actor; t.roomCode = room.code; t.building = room.building; t.camp = room.camp;
                t.category = CATEGORY.containsKey(cat) ? cat : "OTHER";
                String text = str(a.get("text"));
                t.text = text == null ? null : text.length() > 900 ? text.substring(0, 900) : text;
                t.photo = photo; t.createdAt = Instant.now();
                state.tickets.save(t);
                state.log(actor, "Заявка о поломке", "Заявка №" + t.id + ", комната " + t.roomCode + ": " + CATEGORY.get(t.category) + " (через помощника, с фото)");
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("ticket", t.id); r.put("room", t.roomCode);
            return r;
        }
        throw bad("Неизвестное действие");
    }
}
