package kg.altyn.camp.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import kg.altyn.camp.domain.Entities.AppSetting;
import kg.altyn.camp.domain.Entities.SettlementRun;
import kg.altyn.camp.domain.Entities.SheetLink;
import kg.altyn.camp.domain.Repos.SheetLinkRepo;
import kg.altyn.camp.engine.Model.ParsedList;
import kg.altyn.camp.engine.Model.Row;
import kg.altyn.camp.excel.ShiftListParser;
import org.apache.poi.ss.usermodel.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * Связь с Excel в обе стороны, без интернета.
 * Туда: отдел кадров правит список во внешней таблице (Excel в общей папке или Google Таблица) — приложение замечает изменение
 * и само вносит разницу в базу. Таблица остаётся снаружи: приложение её только читает и ничего в неё не пишет.
 * Выселение из-за правки в таблице не делается никогда — такие случаи уходят коменданту вопросом.
 * Обратно: Excel по постоянной ссылке забирает актуальное «кто где живёт».
 */
@Service
public class SyncService {
    final StateService state; final SettlementService settlement; final ObjectMapper json;
    @Value("${app.lists-dir:}") String listsDir;
    @Value("${app.export-key:}") String exportKey;
    @Value("${spring.datasource.url}") String dbUrl;
    @Value("${spring.datasource.password:}") String dbPass;

    /** Что приложение знает о файле: содержимое на момент, когда его видели в последний раз. */
    private static class Seen { long stamp; String raw; String hash; ParsedList list; }
    /** Последнее автоматическое внесение правок по каждому списку: когда и что именно. */
    private final Map<String, Map<String, Object>> synced = new ConcurrentHashMap<>();
    /** Почему правки по списку не внесены автоматически. */
    private final Map<String, String> blocked = new ConcurrentHashMap<>();
    /** Версия списка, которую уже пробовали внести и не смогли: повторять каждые несколько секунд незачем. */
    private final Map<String, String> failed = new ConcurrentHashMap<>();
    /** Больше стольких правок разом — это уже не правка, а другой список: такое вносит только комендант. */
    static final int AUTO_LIMIT = 30;
    private volatile String lastSig; private volatile Instant lastFull;
    private final Map<String, Seen> now = new ConcurrentHashMap<>();
    /** Версия файла, которую комендант уже видел (для списков, по которым расселения ещё не было). */
    private final Map<String, Seen> base = new ConcurrentHashMap<>();
    private final Map<String, Instant> changedAt = new ConcurrentHashMap<>();

    final SheetLinkRepo sheets;
    /** Адрес Google Таблиц. Меняется только для проверки без интернета. */
    @Value("${app.google-base:https://docs.google.com}") String googleBase;
    /** Идентификатор приложения Google (не секрет): с ним браузер коменданта сам создаёт таблицу на его Диске. */
    @Value("${app.google-client-id:}") String googleClientId;

    /** Последняя скачанная версия Google Таблицы и то, чем закончилась последняя попытка. */
    private static class Remote { byte[] bytes; Instant fetchedAt; Instant triedAt; String error; }
    private final Map<String, Remote> remote = new ConcurrentHashMap<>();
    private final java.net.http.HttpClient http = java.net.http.HttpClient.newBuilder()
            .followRedirects(java.net.http.HttpClient.Redirect.NORMAL).connectTimeout(java.time.Duration.ofSeconds(4)).build();
    private static final java.util.regex.Pattern SHEET_ID = java.util.regex.Pattern.compile("/spreadsheets/d/([A-Za-z0-9_-]{20,})");

    public SyncService(StateService state, SettlementService settlement, ObjectMapper json, SheetLinkRepo sheets) {
        this.state = state; this.settlement = settlement; this.json = json; this.sheets = sheets;
    }

    // ================================================================ Google Таблицы

    /** Скачанный файл и его название в Google. */
    private record Download(byte[] bytes, String title) {}

    /**
     * Забирает таблицу из Google как книгу Excel. Адрес собирается только из идентификатора таблицы,
     * поэтому приложение не обращается ни к каким другим адресам, что бы ни вставили в поле ссылки.
     */
    private Download download(String id) {
        java.net.http.HttpResponse<byte[]> r;
        try {
            r = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(googleBase + "/spreadsheets/d/" + id + "/export?format=xlsx"))
                    .timeout(java.time.Duration.ofSeconds(10)).GET().build(), java.net.http.HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Нет связи с Google");
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Нет связи с Google: серверу приложения нужен интернет");
        }
        byte[] b = r.body();
        boolean excel = b != null && b.length > 4 && b[0] == 'P' && b[1] == 'K';
        if (r.statusCode() == 404) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Google не нашёл такую таблицу: проверьте ссылку");
        if (r.statusCode() != 200 || !excel)
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Google не отдаёт таблицу. Откройте в ней «Настройки доступа» и выберите «Все, у кого есть ссылка»");
        String title = null;
        String cd = r.headers().firstValue("content-disposition").orElse("");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("filename\\*=UTF-8''([^;]+)").matcher(cd);
        if (m.find()) { try { title = java.net.URLDecoder.decode(m.group(1), StandardCharsets.UTF_8); } catch (Exception ignored) { } }
        if (title == null) { m = java.util.regex.Pattern.compile("filename=\"([^\"]+)\"").matcher(cd); if (m.find()) title = m.group(1); }
        return new Download(b, title);
    }

    private static String message(Exception e) {
        return e instanceof ResponseStatusException r && r.getReason() != null ? r.getReason() : "Таблицу не удалось прочитать";
    }

    /** Запоминает скачанную версию. Если содержимое изменилось — отмечает время и пишет в журнал, что именно поменялось. */
    private void accept(SheetLink l, byte[] bytes) {
        Remote rm = remote.computeIfAbsent(l.id, k -> new Remote());
        rm.bytes = bytes; rm.fetchedAt = Instant.now(); rm.error = null;
        // Google отдаёт одну и ту же таблицу каждый раз с другими байтами, поэтому версии сравниваются по содержимому.
        Seen old = now.get(l.name);
        Seen n = new Seen(); n.stamp = bytes.length; n.raw = sha(bytes);
        if (old != null && n.raw.equals(old.raw)) return;
        n.list = ShiftListParser.parse(new ByteArrayInputStream(bytes), l.name);
        n.hash = content(n.list);
        if (old != null && old.hash.equals(n.hash)) return;
        now.put(l.name, n);
        if (old != null) {
            changedAt.put(l.name, Instant.now());
            Map<String, Object> d = diff(old.list, n.list);
            @SuppressWarnings("unchecked") List<String> lines = (List<String>) d.get("lines");
            state.log("Google Таблицы", "Список изменён в Google Таблице", l.name + ": добавлено " + d.get("added") + ", убрано " + d.get("removed")
                    + ", изменено " + d.get("changed") + (lines.isEmpty() ? "" : ". " + String.join("; ", lines.subList(0, Math.min(3, lines.size())))));
        }
    }

    /** Раз в несколько секунд забирает подключённые таблицы. Вызывается перед показом папки, вне транзакции с базой. */
    public void refreshGoogle() {
        List<SheetLink> all = sheets.findAll();
        if (all.isEmpty()) return;
        java.time.LocalDate today = state.today();
        for (SheetLink l : all) {
            Remote rm = remote.computeIfAbsent(l.id, k -> new Remote());
            // Ближайшие списки забираются каждые несколько секунд, далёкие — раз в минуту: так Google не получает лишних запросов.
            Seen sn = now.get(l.name);
            java.time.LocalDate d = sn == null ? null : sn.list.date;
            boolean near = d == null || Math.abs(java.time.temporal.ChronoUnit.DAYS.between(today, d)) <= 5;
            synchronized (rm) {
                if (rm.triedAt != null && rm.triedAt.isAfter(Instant.now().minusSeconds(near ? 6 : 60))) continue;
                rm.triedAt = Instant.now();
                try { accept(l, download(l.id).bytes()); } catch (Exception e) { rm.error = message(e); }
            }
        }
    }

    /** Комендант подключает таблицу по ссылке. Таблица сразу скачивается: так проверяются и доступ, и формат. */
    public Map<String, Object> addSheet(String url, String actor) {
        java.util.regex.Matcher m = SHEET_ID.matcher(url == null ? "" : url);
        if (!m.find()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Это не ссылка на Google Таблицу. Она выглядит так: https://docs.google.com/spreadsheets/d/…");
        String id = m.group(1);
        if (sheets.existsById(id)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Эта таблица уже подключена");
        Download d = download(id);
        String title = d.title() == null || d.title().isBlank() ? "Таблица " + id.substring(0, 6) : d.title().replaceAll("(?i)\\.xlsx$", "").trim();
        String name = "Google · " + title.replaceAll("[\\\\/\\p{Cntrl}]", " ") + ".xlsx";
        if (name.length() > 120) name = name.substring(0, 115) + ".xlsx";
        ParsedList pl = ShiftListParser.parse(new ByteArrayInputStream(d.bytes()), name);
        if (pl.arrivals.isEmpty() && pl.departures.isEmpty())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "В таблице не найден список: нужны листы «Заезд» и «Выезд» со столбцом «Таб. №», как в файле отдела кадров");
        for (SheetLink o : sheets.findAll()) if (o.name.equals(name)) name = name.replace(".xlsx", " (" + id.substring(0, 4) + ").xlsx");
        SheetLink l = new SheetLink();
        l.id = id; l.name = name; l.url = "https://docs.google.com/spreadsheets/d/" + id + "/edit"; l.addedBy = actor; l.addedAt = Instant.now();
        sheets.save(l);
        accept(l, d.bytes());
        base.put(l.name, now.get(l.name));
        state.log(actor, "Подключена Google Таблица", name + ": заезд " + pl.arrivals.size() + ", выезд " + pl.departures.size());
        return folder();
    }

    /** Файл списка из папки — чтобы браузер коменданта отправил его в Google Таблицы. */
    public byte[] fileBytes(String name) {
        Path p = dir().resolve(name == null ? "" : name).normalize();
        if (!p.startsWith(dir()) || !Files.isRegularFile(p)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Файл не найден в папке списков");
        try { return Files.readAllBytes(p); } catch (Exception e) { throw new ResponseStatusException(HttpStatus.CONFLICT, "Файл не читается: закройте его в Excel и повторите"); }
    }

    /** Полный сброс: приложение забывает, какие версии списков уже видело, и по желанию отключает все Google Таблицы. */
    public int forget(boolean dropSheets) {
        int n = 0;
        if (dropSheets) { n = (int) sheets.count(); sheets.deleteAll(); remote.clear(); }
        now.clear(); base.clear(); changedAt.clear(); synced.clear(); blocked.clear(); failed.clear(); lastSig = null;
        settlement.clearNotes();
        return n;
    }

    public Map<String, Object> removeSheet(String id, String actor) {
        sheets.findById(id == null ? "" : id).ifPresent(l -> {
            sheets.delete(l); remote.remove(l.id); now.remove(l.name); base.remove(l.name); changedAt.remove(l.name);
            synced.remove(l.name); blocked.remove(l.name); failed.remove(l.name);
            state.log(actor, "Отключена Google Таблица", l.name);
        });
        return folder();
    }

    Path dir() { return listsDir == null || listsDir.isBlank() ? state.dataPath().resolve("Списки_на_вахту_Excel") : Path.of(listsDir); }

    private static String sha(byte[] b) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b)); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    /** Ключ постоянной ссылки для Excel. Задаётся EXPORT_KEY, иначе выводится из настроек базы и не меняется между запусками. */
    public String key() {
        if (exportKey != null && !exportKey.isBlank()) return exportKey.trim();
        return sha((dbUrl + "|" + dbPass + "|altyn-excel").getBytes(StandardCharsets.UTF_8)).substring(0, 20);
    }

    public void checkKey(String k) {
        if (k == null || !MessageDigest.isEqual(k.getBytes(StandardCharsets.UTF_8), key().getBytes(StandardCharsets.UTF_8)))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Неверный ключ ссылки");
    }

    private Seen read(Path p) throws Exception {
        String name = p.getFileName().toString();
        long stamp = Files.getLastModifiedTime(p).toMillis() * 31 + Files.size(p);
        Seen s = now.get(name);
        if (s != null && s.stamp == stamp) return s;
        byte[] bytes = Files.readAllBytes(p);
        Seen n = new Seen(); n.stamp = stamp; n.raw = sha(bytes);
        if (s != null && n.raw.equals(s.raw)) { n.list = s.list; n.hash = s.hash; }
        else {
            n.list = ShiftListParser.parse(new ByteArrayInputStream(bytes), name);
            n.hash = content(n.list);
            if (s != null && !n.hash.equals(s.hash)) changedAt.put(name, Instant.now());
        }
        now.put(name, n);
        return n;
    }

    /** Отпечаток содержимого списка: одинаков для одинаковых строк, как бы ни был сохранён файл. */
    private static String content(ParsedList l) {
        StringBuilder sb = new StringBuilder(String.valueOf(l.date));
        for (List<Row> rows : List.of(l.arrivals, l.departures)) {
            sb.append("\n#");
            for (Row r : rows) sb.append('\n').append(r.tab).append('|').append(r.fio).append('|').append(r.sex).append('|').append(r.department).append('|')
                    .append(r.position).append('|').append(r.shift).append('|').append(r.campRaw).append('|').append(r.dateIn).append('|').append(r.dateOut).append('|').append(r.note);
        }
        return sha(sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static String who(Row r) { return (r.fio == null ? "?" : r.fio) + (r.tab != null ? " (" + r.tab + ")" : ""); }
    private static String keyOf(Row r) { return r.tab != null && !r.tab.isBlank() ? r.tab : String.valueOf(r.fio); }
    private static String shift(String s) { return "DAY".equals(s) ? "дневная" : "NIGHT".equals(s) ? "ночная" : String.valueOf(s); }

    private static void diffRows(List<Row> was, List<Row> is, String what, List<String> out, int[] count) {
        Map<String, Row> a = new LinkedHashMap<>(), b = new LinkedHashMap<>();
        for (Row r : was) a.put(keyOf(r), r);
        for (Row r : is) b.put(keyOf(r), r);
        for (Row r : b.values()) {
            Row o = a.get(keyOf(r));
            if (o == null) { count[0]++; out.add("Добавлен в " + what + ": " + who(r)); continue; }
            List<String> ch = new ArrayList<>();
            if (!Objects.equals(o.shift, r.shift)) ch.add("смена " + shift(o.shift) + " → " + shift(r.shift));
            if (!Objects.equals(o.department, r.department)) ch.add("подразделение " + o.department + " → " + r.department);
            if (!Objects.equals(o.position, r.position)) ch.add("должность " + o.position + " → " + r.position);
            if (!Objects.equals(o.sex, r.sex)) ch.add("пол " + o.sex + " → " + r.sex);
            if (!Objects.equals(o.camp, r.camp)) ch.add("лагерь " + o.camp + " → " + r.camp);
            if (!Objects.equals(o.dateIn, r.dateIn)) ch.add("заезд " + o.dateIn + " → " + r.dateIn);
            if (!Objects.equals(o.dateOut, r.dateOut)) ch.add("выезд " + o.dateOut + " → " + r.dateOut);
            if (!Objects.equals(o.fio, r.fio)) ch.add("ФИО " + o.fio + " → " + r.fio);
            if (!ch.isEmpty()) { count[2]++; out.add("Изменён в списке " + what + ": " + who(r) + " — " + String.join(", ", ch)); }
        }
        for (Row r : a.values()) if (!b.containsKey(keyOf(r))) { count[1]++; out.add("Убран из " + what + ": " + who(r)); }
    }

    private static Map<String, Object> diff(ParsedList was, ParsedList is) {
        List<String> lines = new ArrayList<>(); int[] c = new int[3];
        diffRows(was.arrivals, is.arrivals, "заезда", lines, c);
        diffRows(was.departures, is.departures, "выезда", lines, c);
        boolean dated = is.date != null && !is.date.equals(was.date);
        if (dated) lines.add(0, "Дата списка: " + was.date + " → " + is.date);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("added", c[0]); m.put("removed", c[1]); m.put("changed", c[2]);
        m.put("same", lines.isEmpty()); m.put("dated", dated);
        m.put("total", lines.size());
        m.put("lines", lines.size() > 12 ? lines.subList(0, 12) : lines);
        return m;
    }

    /** Состояние папки: какие списки новые, какие изменились после просмотра или расселения и чем именно. */
    @Transactional(readOnly = true)
    public Map<String, Object> folder() {
        Map<String, Object> out = new LinkedHashMap<>();
        Path d = dir();
        out.put("path", "data/" + d.getFileName());
        out.put("key", key());
        List<Map<String, Object>> files = new ArrayList<>();
        int attention = 0;
        boolean auto = autoOn();
        Map<java.time.LocalDate, String> sheetByDate = new HashMap<>();
        for (SheetLink l : sheets.findAll()) { Seen sn = now.get(l.name); if (sn != null && sn.list.date != null) sheetByDate.putIfAbsent(sn.list.date, l.name); }
        Ctx ctx = new Ctx(runs(), sheetByDate, auto);
        out.put("auto", auto);
        out.put("today", state.today());
        if (Files.isDirectory(d)) {
            for (Path p : files()) {
                String name = p.getFileName().toString();
                Map<String, Object> f = new LinkedHashMap<>();
                f.put("name", name);
                try {
                    if (describe(f, name, read(p), Files.getLastModifiedTime(p).toInstant(), ctx, false)) attention++;
                } catch (Exception e) {
                    f.put("status", "ERROR"); f.put("error", "Файл не читается: возможно, он открыт в Excel или сохранён не полностью");
                }
                files.add(f);
            }
        } else out.put("missing", true);
        // Подключённые Google Таблицы показываются рядом с файлами папки и ведут себя так же.
        List<Map<String, Object>> links = new ArrayList<>();
        for (SheetLink l : sheets.findAll()) {
            Remote rm = remote.get(l.id);
            Seen sn = now.get(l.name);
            Map<String, Object> g = new LinkedHashMap<>();
            g.put("id", l.id); g.put("name", l.name); g.put("url", l.url);
            g.put("fetchedAt", rm == null ? null : rm.fetchedAt); g.put("error", rm == null ? null : rm.error);
            links.add(g);
            if (sn == null) continue;
            Map<String, Object> f = new LinkedHashMap<>();
            f.put("name", l.name); f.put("google", true); f.put("url", l.url);
            try {
                if (describe(f, l.name, sn, rm == null ? null : rm.fetchedAt, ctx, true)) attention++;
            } catch (Exception e) { f.put("status", "ERROR"); f.put("error", "Таблицу не удалось разобрать"); }
            g.put("status", f.get("status")); g.put("date", f.get("date")); g.put("arrivals", f.get("arrivals")); g.put("departures", f.get("departures"));
            files.add(f);
        }
        out.put("sheets", links);
        out.put("googleClientId", googleClientId == null ? "" : googleClientId.trim());
        out.put("files", files); out.put("attention", attention); out.put("checkedAt", Instant.now());
        return out;
    }

    /** Описание одного списка: дата, сколько людей, состояние и что изменилось. Возвращает true, если список требует внимания. */
    /** Что известно о расселениях на момент показа папки. */
    private record Runs(Map<String, SettlementRun> last, Map<java.time.LocalDate, SettlementRun> applied) {}
    private record Ctx(Runs runs, Map<java.time.LocalDate, String> sheetByDate, boolean auto) {}

    private boolean describe(Map<String, Object> f, String name, Seen s, Instant modified, Ctx c, boolean google) throws Exception {
        boolean auto = c.auto();
        base.putIfAbsent(name, s);
        f.put("date", s.list.date); f.put("arrivals", s.list.arrivals.size()); f.put("departures", s.list.departures.size());
        f.put("modified", modified);
        f.put("past", s.list.date != null && s.list.date.isBefore(state.today()));
        SettlementRun r = c.runs().last().get(name);
        // Один список на дату ведётся в одном месте. Если на дату подключена Google Таблица — она и есть источник,
        // а файл из папки на ту же дату считается её копией и в работу не берётся.
        if ((r == null || !"APPLIED".equals(r.status)) && s.list.date != null) {
            String sheet = c.sheetByDate().get(s.list.date);
            SettlementRun ap = c.runs().applied().get(s.list.date);
            if (!google && sheet != null) {
                f.put("status", "REPLACED"); f.put("via", sheet);
                return false;
            }
            if (ap != null && !name.equals(ap.fileName)) {
                String b = blocked.get(name);
                if (google && b != null) { f.put("status", "ERROR"); f.put("error", b); return true; }
                f.put("status", "APPLIED"); f.put("applied", true); f.put("runId", ap.id); f.put("via", ap.fileName);
                if (synced.get(name) != null) f.put("synced", synced.get(name));
                return false;
            }
        }
        ParsedList was = null;
        if (r != null) {
            f.put("runId", r.id); f.put("applied", "APPLIED".equals(r.status));
            if (!s.hash.equals(r.fileHash)) was = json.readValue(r.parsedJson, ParsedList.class);
        } else if (!s.hash.equals(base.get(name).hash)) was = base.get(name).list;
        Map<String, Object> sy = synced.get(name);
        if (sy != null) f.put("synced", sy);
        Map<String, Object> d = was == null ? null : diff(was, s.list);
        if (d == null || Boolean.TRUE.equals(d.get("same"))) {
            f.put("status", r == null ? "WAIT" : "APPLIED".equals(r.status) ? "APPLIED" : "DRAFT");
            return false;
        }
        f.put("status", "CHANGED"); f.put("diff", d); f.put("changedAt", changedAt.get(name));
        // Правки вносятся сами только по спискам, взятым из папки или из Google: тогда источник и база — один и тот же список.
        f.put("auto", auto && r != null && r.source != null);
        if (blocked.get(name) != null) f.put("blocked", blocked.get(name));
        return true;
    }

    private Runs runs() {
        Map<String, SettlementRun> last = new HashMap<>();
        Map<java.time.LocalDate, SettlementRun> applied = new HashMap<>();
        for (SettlementRun r : state.runs.findAllByOrderByRunDateDescIdDesc()) {
            if ("APPLIED".equals(r.status) && r.runDate != null) applied.putIfAbsent(r.runDate, r);
            // Применённое расселение главнее черновиков того же файла: именно оно записано в базе.
            SettlementRun o = last.get(r.fileName);
            boolean ra = "APPLIED".equals(r.status), oa = o != null && "APPLIED".equals(o.status);
            if (o == null || (ra && !oa) || (ra == oa && o.id < r.id)) last.put(r.fileName, r);
        }
        return new Runs(last, applied);
    }

    /**
     * Все списки, которые сейчас видит система: файлы папки и подключённые Google Таблицы, по одному на дату.
     * Таблица главнее файла на ту же дату. По ним считается прогноз.
     */
    public List<ParsedList> lists() {
        Map<java.time.LocalDate, ParsedList> by = new TreeMap<>();
        for (Path p : files()) {
            try { Seen s = read(p); if (s.list.date != null) by.put(s.list.date, s.list); } catch (Exception ignored) { }
        }
        for (SheetLink l : sheets.findAll()) { Seen sn = now.get(l.name); if (sn != null && sn.list.date != null) by.put(sn.list.date, sn.list); }
        return new ArrayList<>(by.values());
    }

    /**
     * Чем приложение отличается от таблицы отдела кадров из-за действий коменданта: новые жильцы, которых в таблице нет,
     * и даты выезда, которые комендант изменил. Правка коменданта главнее, поэтому её предлагается записать в таблицу.
     * Сервер в таблицу не пишет (у него нет на это прав): комендант записывает одной кнопкой из браузера под своей учётной записью Google
     * или копирует строки в Excel.
     */
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public Map<String, Object> missing() {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> rows = new ArrayList<>(), changes = new ArrayList<>();
        out.put("rows", rows); out.put("changes", changes);
        out.put("googleClientId", googleClientId == null ? "" : googleClientId.trim());
        Map<String, SheetLink> links = new HashMap<>();
        for (SheetLink l : sheets.findAll()) if (l.name != null) links.put(l.name, l);
        List<kg.altyn.camp.domain.Entities.Stay> living = new ArrayList<>();
        for (kg.altyn.camp.domain.Entities.Stay s : state.stays.findByActualOutIsNull()) if ("EMPLOYEE".equals(s.kind) && s.dateIn != null) living.add(s);
        // Переселение закрывает одно проживание и открывает другое тем же днём: день приезда — начало всей цепочки.
        Map<String, List<kg.altyn.camp.domain.Entities.Stay>> past = new HashMap<>();
        for (kg.altyn.camp.domain.Entities.Stay s : state.stays.findAll()) if (s.actualOut != null && s.personId != null) past.computeIfAbsent(s.personId, k -> new ArrayList<>()).add(s);
        Map<Long, java.time.LocalDate> cameOn = new HashMap<>();
        for (kg.altyn.camp.domain.Entities.Stay s : living) {
            java.time.LocalDate d = s.dateIn;
            List<kg.altyn.camp.domain.Entities.Stay> chain = past.getOrDefault(s.personId, List.of());
            for (int guard = 0; guard < 20; guard++) {
                java.time.LocalDate cur = d, prev = null;
                for (kg.altyn.camp.domain.Entities.Stay p : chain) if (cur.equals(p.actualOut) && p.dateIn != null && p.dateIn.isBefore(cur)) prev = p.dateIn;
                if (prev == null) break;
                d = prev;
            }
            cameOn.put(s.id, d);
        }
        SettlementRun latest = null; ParsedList latestList = null;
        Set<String> known = new HashSet<>();
        java.time.LocalDate first = null;
        Set<String> seenDates = new HashSet<>();
        for (SettlementRun r : state.runs.findAllByOrderByRunDateDescIdDesc()) {
            if (!"APPLIED".equals(r.status) || r.parsedJson == null || r.runDate == null || !seenDates.add(r.runDate.toString())) continue;
            ParsedList list;
            try { list = json.readValue(r.parsedJson, ParsedList.class); } catch (Exception e) { continue; }
            // Расселение «только гости» строк не содержит: по нему нельзя судить, кого знают кадры.
            if (list.arrivals.isEmpty() && list.departures.isEmpty()) continue;
            if (latest == null) { latest = r; latestList = list; }
            first = r.runDate;
            for (Row x : list.arrivals) if (x.tab != null) known.add(x.tab);
            for (Row x : list.departures) if (x.tab != null) known.add(x.tab);
            // --- даты выезда: в таблице одна, в приложении другая
            Map<String, Row> byTab = new HashMap<>();
            for (Row x : list.arrivals) if (x.tab != null) byTab.put(x.tab, x);
            for (kg.altyn.camp.domain.Entities.Stay s : living) {
                Row x = byTab.get(s.personId);
                if (x == null || x.dateOut == null || s.plannedOut == null || !r.runDate.equals(cameOn.get(s.id)) || x.dateOut.equals(s.plannedOut)) continue;
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("tab", s.personId); m.put("fio", s.fio); m.put("bed", s.bedCode);
                m.put("was", kg.altyn.camp.engine.Norm.ruDate(x.dateOut)); m.put("now", kg.altyn.camp.engine.Norm.ruDate(s.plannedOut));
                where(m, r, list, links);
                changes.add(m);
            }
        }
        if (latest == null) return out;
        // --- новые жильцы: заселены после последнего списка, а в нём их нет
        // Кадры знают всех, кто был хоть в одном применённом списке; заехавшие до первого списка — исходные данные.
        for (kg.altyn.camp.domain.Entities.Stay s : living) {
            if (cameOn.get(s.id).isBefore(first) || known.contains(s.personId)) continue;
            kg.altyn.camp.domain.Entities.Employee e = state.employees.findById(s.personId).orElse(null);
            if (e == null) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("tab", e.tab); m.put("fio", e.fio); m.put("sex", "F".equals(e.sex) ? "Ж" : "М");
            m.put("department", e.department); m.put("position", e.position);
            m.put("shift", "NIGHT".equals(e.shift) ? "Ночная" : "Дневная"); m.put("camp", e.camp);
            m.put("dateIn", kg.altyn.camp.engine.Norm.ruDate(s.dateIn)); m.put("dateOut", s.plannedOut == null ? "" : kg.altyn.camp.engine.Norm.ruDate(s.plannedOut));
            m.put("bed", s.bedCode); m.put("note", "Добавлен комендантом в приложении");
            where(m, latest, latestList, links);
            rows.add(m);
        }
        rows.sort(Comparator.comparing(m -> String.valueOf(m.get("tab"))));
        changes.sort(Comparator.comparing(m -> String.valueOf(m.get("tab"))));
        out.put("list", latest.fileName); out.put("date", latest.runDate);
        return out;
    }

    /** В какой таблице и на каком листе лежит строка. */
    private static void where(Map<String, Object> m, SettlementRun r, ParsedList list, Map<String, SheetLink> links) {
        m.put("list", r.fileName); m.put("listDate", r.runDate);
        m.put("sheet", list.arrivalsSheet == null ? "Заезд" : list.arrivalsSheet);
        SheetLink l = "GOOGLE".equals(r.source) ? links.get(r.fileName) : null;
        m.put("google", l != null);
        if (l != null) { m.put("sheetId", l.id); m.put("url", l.url); }
    }

    private List<Path> files() {
        Path d = dir();
        if (!Files.isDirectory(d)) return List.of();
        try (Stream<Path> st = Files.list(d)) {
            return st.filter(p -> { String n = p.getFileName().toString().toLowerCase(Locale.ROOT); return (n.endsWith(".xlsx") || n.endsWith(".xls")) && !n.startsWith("~$"); }).sorted().toList();
        } catch (Exception e) { return List.of(); }
    }

    // ================================================================ автоматическое внесение правок

    public boolean autoOn() { return state.settings.findById("autosync").map(v -> !"off".equals(v.value)).orElse(true); }

    public Map<String, Object> setAuto(boolean on, String actor) {
        AppSetting v = new AppSetting();
        v.key = "autosync"; v.value = on ? "on" : "off";
        state.settings.save(v);
        if (on) { failed.clear(); blocked.clear(); }
        lastSig = null;
        state.log(actor, on ? "Включено автоматическое внесение правок из таблиц" : "Выключено автоматическое внесение правок из таблиц",
                on ? "Правки в списках из папки и из Google Таблиц вносятся в базу сами" : "Правки в таблицах только показываются, в базу их вносит комендант");
        return folder();
    }

    /** Фоновая сверка: раз в несколько секунд, без участия человека. Ошибка одной сверки не мешает следующей. */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 5000, initialDelay = 10000)
    public void tick() {
        try {
            Housing.LOCK.lock();
            try { settlement.sweepNotes(); } finally { Housing.LOCK.unlock(); }
        } catch (Exception ignored) { }
        try { autoSync(); } catch (Exception ignored) { }
    }

    /** Сверяет внешние таблицы с тем, что записано в базе, и вносит разницу. Возвращает число списков, по которым что-то внесено. */
    public int autoSync() {
        if (!autoOn()) return 0;
        refreshGoogle();
        Map<String, Seen> cur = new LinkedHashMap<>();
        for (Path p : files()) { try { cur.put(p.getFileName().toString(), read(p)); } catch (Exception ignored) { } }
        for (SheetLink l : sheets.findAll()) { Seen sn = now.get(l.name); if (sn != null) cur.put(l.name, sn); }
        if (cur.isEmpty()) return 0;
        // Пока таблицы не менялись, базу незачем опрашивать каждые несколько секунд: полная сверка — раз в минуту.
        // В отпечаток входит и число расселений: применили список — сверка нужна сразу, а не через минуту.
        StringBuilder sig = new StringBuilder().append(state.runs.count()).append('/').append(state.runs.countByStatus("APPLIED")).append(';');
        for (Map.Entry<String, Seen> en : cur.entrySet()) sig.append(en.getKey()).append('=').append(en.getValue().hash).append(';');
        if (sig.toString().equals(lastSig) && lastFull != null && lastFull.isAfter(Instant.now().minusSeconds(60))) return 0;
        Runs known = runs();
        Map<String, SettlementRun> last = known.last();
        Set<String> gnames = new HashSet<>(); Set<java.time.LocalDate> gdates = new HashSet<>();
        for (SheetLink l : sheets.findAll()) { gnames.add(l.name); Seen sn = now.get(l.name); if (sn != null && sn.list.date != null) gdates.add(sn.list.date); }
        int n = 0;
        for (Map.Entry<String, Seen> en : cur.entrySet()) {
            String name = en.getKey(); Seen s = en.getValue();
            SettlementRun r = last.get(name);
            boolean google = gnames.contains(name);
            // Файл из папки, на дату которого подключена Google Таблица, в работу не берётся: источник — таблица.
            if (!google && s.list.date != null && gdates.contains(s.list.date) && (r == null || !"APPLIED".equals(r.status))) continue;
            SettlementRun ap = s.list.date == null ? null : known.applied().get(s.list.date);
            if (google && ap != null && !name.equals(ap.fileName) && (r == null || !"APPLIED".equals(r.status))) {
                // На эту дату расселение уже применено по файлу из папки: таблица становится его источником.
                if (s.hash.equals(failed.get(name))) continue;
                try {
                    Map<String, Object> d = diff(json.readValue(ap.parsedJson, ParsedList.class), s.list);
                    int total = (Integer) d.get("added") + (Integer) d.get("removed") + (Integer) d.get("changed");
                    String stop = "GOOGLE".equals(ap.source) ? "На " + kg.altyn.camp.engine.Norm.ruDate(ap.runDate) + " уже ведётся другая Google Таблица: «" + ap.fileName + "». Эта таблица не используется"
                            : total > AUTO_LIMIT ? "На " + kg.altyn.camp.engine.Norm.ruDate(ap.runDate) + " уже применён список «" + ap.fileName + "», а эта таблица отличается от него слишком сильно (" + total + " правок). Автоматически не внесено" : null;
                    if (stop != null) { blocked.put(name, stop); failed.put(name, s.hash); continue; }
                    SettlementService.SyncResult res;
                    Housing.LOCK.lock();
                    try { res = settlement.adopt(ap.id, name, s.list, s.hash); } finally { Housing.LOCK.unlock(); }
                    base.put(name, s); blocked.remove(name); failed.remove(name);
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("at", Instant.now()); m.put("done", res.done); m.put("asked", res.asked);
                    synced.put(name, m);
                    n++;
                } catch (Exception e) {
                    failed.put(name, s.hash);
                    blocked.put(name, "Таблицу не удалось связать с применённым расселением" + (e instanceof ResponseStatusException x && x.getReason() != null ? ": " + x.getReason() : ""));
                }
                continue;
            }
            if (r == null || s.hash.equals(r.fileHash)) { blocked.remove(name); failed.remove(name); continue; }
            if (s.hash.equals(failed.get(name))) continue;
            try {
                ParsedList was = json.readValue(r.parsedJson, ParsedList.class);
                Map<String, Object> d = diff(was, s.list);
                if (Boolean.TRUE.equals(d.get("same"))) {
                    // Содержимое то же, что в базе: дальше этот список сверяется с источником.
                    Housing.LOCK.lock();
                    try { settlement.markSource(r.id, r.source != null ? r.source : "FOLDER", s.hash); } finally { Housing.LOCK.unlock(); }
                    continue;
                }
                if (r.source == null) continue;
                int total = (Integer) d.get("added") + (Integer) d.get("removed") + (Integer) d.get("changed");
                String stop = null;
                if (s.list.arrivals.isEmpty() && s.list.departures.isEmpty()) stop = "В новой версии не найдено ни одной строки с людьми: возможно, удалён лист или строка заголовков";
                else if (Boolean.TRUE.equals(d.get("dated"))) stop = "В таблице изменилась дата списка";
                else if (total > AUTO_LIMIT) stop = "Правок слишком много (" + total + "): это похоже на другой список";
                if (stop != null) { blocked.put(name, stop + ". Автоматически не внесено"); failed.put(name, s.hash); continue; }
                SettlementService.SyncResult res;
                Housing.LOCK.lock();
                try {
                    res = "APPLIED".equals(r.status) ? settlement.syncApplied(r.id, s.list, s.hash, name) : settlement.syncDraft(r.id, s.list, s.hash, name);
                } finally { Housing.LOCK.unlock(); }
                base.put(name, s); blocked.remove(name); failed.remove(name);
                if (res.done.isEmpty() && res.asked.isEmpty()) continue;
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("at", Instant.now()); m.put("done", res.done); m.put("asked", res.asked);
                synced.put(name, m);
                n++;
            } catch (Exception e) {
                failed.put(name, s.hash);
                blocked.put(name, "Правки не удалось внести автоматически" + (e instanceof ResponseStatusException x && x.getReason() != null ? ": " + x.getReason() : "") + ". Внесите их вручную");
            }
        }
        lastSig = sig.toString(); lastFull = Instant.now();
        return n;
    }

    /** Комендант посмотрел изменения списка, по которому ещё не расселял: запоминаем эту версию как известную. */
    public Map<String, Object> seen(String name) {
        if (name == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Не указано имя списка");
        Seen s = now.get(name);
        if (s != null) base.put(name, s);
        return folder();
    }

    /** Взять список из папки в расселение: дальше обычный просмотр и «Применить». Старый неприменённый черновик этого файла заменяется. */
    @Transactional
    public SettlementService.RunView take(String name, String actor) {
        byte[] bytes = null;
        for (SheetLink l : sheets.findAll()) if (l.name.equals(name)) {
            Remote rm = remote.get(l.id);
            if (rm == null || rm.bytes == null) throw new ResponseStatusException(HttpStatus.CONFLICT, "Таблица ещё не получена из Google: проверьте интернет и доступ по ссылке");
            bytes = rm.bytes;
        }
        if (bytes == null) {
            Path p = dir().resolve(name == null ? "" : name).normalize();
            if (!p.startsWith(dir()) || !Files.isRegularFile(p)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Файл не найден в папке списков");
            try { bytes = Files.readAllBytes(p); } catch (Exception e) { throw new ResponseStatusException(HttpStatus.CONFLICT, "Файл не читается: закройте его в Excel и повторите"); }
        }
        for (SettlementRun r : state.runs.findAllByOrderByRunDateDescIdDesc())
            if (name.equals(r.fileName) && !"APPLIED".equals(r.status)) state.runs.delete(r);
        boolean google = false;
        for (SheetLink l : sheets.findAll()) if (l.name.equals(name)) google = true;
        Seen s = now.get(name);
        if (s != null && s.list.date != null)
            for (SettlementRun a : state.runs.findByRunDateAndStatus(s.list.date, "APPLIED"))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Расселение на " + kg.altyn.camp.engine.Norm.ruDate(s.list.date)
                        + " уже применено по списку «" + a.fileName + "». Повторно расселять не нужно: правки из таблицы вносятся в базу сами");
        if (s != null) base.put(name, s);
        synced.remove(name); blocked.remove(name); failed.remove(name); lastSig = null;
        SettlementService.RunView v = settlement.upload(bytes, name, null, "RULES", actor);
        settlement.markSource(v.id, google ? "GOOGLE" : "FOLDER", s != null ? s.hash : content(ShiftListParser.parse(new ByteArrayInputStream(bytes), name)));
        return v;
    }

    /** Книга Excel как CSV: так её читает «Данные → Из Интернета» в любой версии Excel. */
    public static byte[] csv(byte[] xlsx) throws Exception {
        StringBuilder sb = new StringBuilder("﻿");
        DataFormatter fmt = new DataFormatter(Locale.forLanguageTag("ru"));
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(xlsx))) {
            Sheet sh = wb.getSheetAt(0);
            int cols = sh.getRow(0) == null ? 0 : sh.getRow(0).getLastCellNum();
            for (org.apache.poi.ss.usermodel.Row r : sh) {
                for (int i = 0; i < cols; i++) {
                    String v = r.getCell(i) == null ? "" : fmt.formatCellValue(r.getCell(i));
                    if (i > 0) sb.append(';');
                    sb.append('"').append(v.replace("\"", "\"\"")).append('"');
                }
                sb.append("\r\n");
            }
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }
}
