package kg.altyn.camp.service;

import kg.altyn.camp.domain.Entities.*;
import kg.altyn.camp.domain.Repos.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;

/**
 * Вход по логину и паролю. Роль определяет, какие экраны и запросы доступны.
 * Служебные учётные записи (комендант, руководитель, инструкторы) хранятся в таблице account.
 * Вахтовик входит по табельному номеру; пока он не сменил пароль, пароль равен табельному номеру.
 */
@Service
public class AuthService {
    public static final String DEFAULT_PASSWORD = "altyn2026";

    final AccountRepo accounts; final AuthSessionRepo sessions; final StateService state;
    private final SecureRandom random = new SecureRandom();

    @org.springframework.beans.factory.annotation.Autowired @org.springframework.context.annotation.Lazy FlowService flow;

    public AuthService(AccountRepo accounts, AuthSessionRepo sessions, StateService state) {
        this.accounts = accounts; this.sessions = sessions; this.state = state;
    }

    /**
     * У одного человека может быть несколько окон: вахтовик живёт в лагере и при этом работает в службе или ведёт занятия.
     * Окно службы появляется само — по подразделению из справочника. Инструктор привязывает свой табельный номер в профиле.
     */
    private void fillRoles(AuthSession s) {
        List<String> roles = new ArrayList<>();
        roles.add(s.role);
        // По совпадению ФИО не связываем: в лагере есть однофамильцы-тёзки (инструктор и машинист с одним ФИО — разные люди).
        // Окно жильца инструктор получает только после ручной привязки своего табельного номера.
        Employee e = s.personId == null ? null : state.employees.findById(s.personId).orElse(null);
        if (("instructor".equals(s.role) || "store".equals(s.role)) && e != null) roles.add("worker");
        // Окно службы — только у вахтовика: у инструктора работа другая, даже если однофамилец числится в службе.
        if (e != null && "worker".equals(s.role)) {
            s.service = flow.serviceOf(e);
            if (s.service != null) roles.add("service");
        }
        s.roles = String.join(",", roles);
    }

    /** Инструктор привязывает свой табельный номер: после этого у него появляется и окно жильца. */
    public Map<String, Object> link(AuthSession s, String tab, String password) {
        if (!"instructor".equals(s.role) && !"store".equals(s.role)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Привязка нужна только инструктору и кладовщику");
        String t = tab == null ? "" : tab.trim();
        Employee e = state.employees.findById(t).orElse(null);
        if (e == null || password == null || !password.equals(e.tab)) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Неверный табельный номер или пароль");
        Account a = accounts.findById(s.login).orElseThrow();
        a.personId = t; accounts.save(a);
        s.personId = t; fillRoles(s); sessions.save(s);
        return view(s);
    }

    static String hash(String login, String password) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest((login + ":" + password).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private void ensure(String login, String role, String name) {
        Account a = accounts.findById(login).orElse(null);
        if (a == null) { a = new Account(); a.login = login; a.passHash = hash(login, DEFAULT_PASSWORD); }
        a.role = role; a.name = name;
        accounts.save(a);
    }

    /** Служебные учётные записи создаются при запуске. Инструкторы берутся из справочника спортивных объектов. */
    public void seed() {
        // Имена служебных учётных записей не должны совпадать с ФИО сотрудников из справочника:
        // иначе на экране входа два разных человека выглядят как один.
        Set<String> taken = new HashSet<>();
        for (Employee e : state.employees.findAll()) if (e.fio != null) taken.add(e.fio.trim().toLowerCase(Locale.ROOT));
        ensure("komendant", "commandant", freeName(taken, "Абдылдаев Руслан", "Жумабаев Тимур", "Сатыбалдиев Эрлан", "Комендант лагеря"));
        ensure("rukovoditel", "manager", freeName(taken, "Сыдыков Марат", "Турдалиев Азиз", "Молдокулов Данияр", "Руководитель"));
        ensure("sklad", "store", freeName(taken, "Токтогулов Бакыт", "Асанбеков Нурлан", "Кладовщик"));
        TreeSet<String> names = new TreeSet<>();
        for (SportObject o : state.sportObjects.findAll()) if (o.instructor != null && !o.instructor.isBlank()) names.add(o.instructor.trim());
        int n = 1;
        for (String name : names) ensure("instruktor" + n++, "instructor", name);
        for (Account a : accounts.findAll())
            if ("instructor".equals(a.role) && !names.contains(a.name)) accounts.delete(a);
        // Старые входы инструкторов могли быть связаны с тёзкой по ФИО: приводим к привязке из учётной записи.
        for (AuthSession x : sessions.findAll()) if ("instructor".equals(x.role)) {
            Account acc = accounts.findById(x.login).orElse(null);
            String pid = acc == null ? null : acc.personId;
            if (!java.util.Objects.equals(pid, x.personId)) { x.personId = pid; fillRoles(x); sessions.save(x); }
        }
    }

    private static String freeName(Set<String> taken, String... candidates) {
        for (String c : candidates) if (!taken.contains(c.toLowerCase(Locale.ROOT))) return c;
        return candidates[candidates.length - 1];
    }

    /** При сбросе данных привязки инструкторов к табельным номерам снимаются. */
    public void unlinkAll() {
        for (Account a : accounts.findAll()) if (a.personId != null) { a.personId = null; accounts.save(a); }
    }

    public Map<String, Object> login(String login, String password) {
        String l = login == null ? "" : login.trim().toLowerCase(Locale.ROOT);
        String p = password == null ? "" : password;
        ResponseStatusException no = new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Неверный логин или пароль");
        AuthSession s = new AuthSession();
        Account a = accounts.findById(l).orElse(null);
        if (a != null) {
            if (!a.passHash.equals(hash(l, p))) throw no;
            s.role = a.role; s.name = a.name; s.personId = a.personId;
        } else {
            Employee e = state.employees.findById(l).orElse(null);
            if (e == null || !p.equals(e.tab)) throw no;
            s.role = "worker"; s.name = e.fio; s.personId = e.tab;
        }
        byte[] raw = new byte[24];
        random.nextBytes(raw);
        s.token = HexFormat.of().formatHex(raw);
        s.login = l; s.createdAt = Instant.now();
        fillRoles(s);
        sessions.save(s);
        return view(s);
    }

    public static Map<String, Object> view(AuthSession s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("token", s.token); m.put("role", s.role); m.put("name", s.name); m.put("id", s.personId); m.put("login", s.login);
        m.put("roles", s.roles == null ? List.of(s.role) : List.of(s.roles.split(","))); m.put("service", s.service);
        return m;
    }

    public AuthSession session(String token) {
        return token == null || token.isBlank() ? null : sessions.findById(token).orElse(null);
    }

    public void logout(String token) { if (token != null) sessions.findById(token).ifPresent(sessions::delete); }

    /** Доступы для проверки: показываются на странице входа, чтобы систему можно было открыть без команды. */
    private final Set<String> shown = new LinkedHashSet<>();

    public List<Map<String, Object>> demo() {
        List<Map<String, Object>> out = new ArrayList<>();
        List<Account> all = new ArrayList<>(accounts.findAll());
        Map<String, Integer> order = Map.of("commandant", 0, "manager", 1, "store", 2, "instructor", 3);
        all.sort(Comparator.comparing((Account a) -> order.getOrDefault(a.role, 9)).thenComparing(a -> a.login));
        for (Account a : all) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("role", a.role); m.put("login", a.login); m.put("password", DEFAULT_PASSWORD); m.put("name", a.name);
            out.add(m);
        }
        // Примеры вахтовиков: обычный жилец и по одному работнику каждой службы, которая чинит поломки
        // (ремонтная служба, энергетика, хозслужба). У работника службы два окна: «Жильё» и «Заявки».
        // Первым идёт тот, кто выезжает позже всех: пример не должен исчезнуть после первого же применённого списка.
        Map<String, java.time.LocalDate> outOf = new HashMap<>();
        for (Stay x : state.stays.findByActualOutIsNull()) if ("EMPLOYEE".equals(x.kind) && x.personId != null) outOf.put(x.personId, x.plannedOut == null ? java.time.LocalDate.MAX : x.plannedOut);
        List<String> living = new ArrayList<>(outOf.keySet());
        living.sort(Comparator.comparing((String tab) -> outOf.get(tab)).reversed().thenComparing(Comparator.naturalOrder()));
        // Уже показанные примеры остаются, пока человек живёт: иначе после каждого списка на странице входа были бы новые люди.
        List<String> keep = new ArrayList<>();
        synchronized (shown) { for (String tab : shown) if (outOf.containsKey(tab)) keep.add(tab); }
        living.removeAll(keep); living.addAll(0, keep);
        String plain = null;
        Map<String, Employee> bySvc = new LinkedHashMap<>();
        for (String sv : new LinkedHashSet<>(ExtraServiceNames.all())) bySvc.put(sv, null);
        for (String tab : living) {
            Employee e = state.employees.findById(tab).orElse(null);
            if (e == null) continue;
            String sv = flow.serviceOf(e);
            if (sv == null) { if (plain == null) plain = tab; continue; }
            Employee cur = bySvc.get(sv);
            // Для показа удобнее дневная смена: заявки делают днём.
            if (cur == null || (!keep.contains(cur.tab) && !"DAY".equals(cur.shift) && "DAY".equals(e.shift))) bySvc.put(sv, e);
        }
        synchronized (shown) {
            shown.clear();
            if (plain != null) shown.add(plain);
            for (Employee e : bySvc.values()) if (e != null) shown.add(e.tab);
        }
        if (plain != null) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("role", "worker"); m.put("login", plain); m.put("password", plain);
            m.put("name", state.employees.findById(plain).map(e -> e.fio).orElse(plain));
            out.add(m);
        }
        for (Map.Entry<String, Employee> en : bySvc.entrySet()) {
            Employee e = en.getValue();
            if (e == null) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("role", "service"); m.put("login", e.tab); m.put("password", e.tab); m.put("name", e.fio);
            m.put("title", en.getKey());
            m.put("note", "чинит: " + String.join(", ", ExtraServiceNames.categories(en.getKey())));
            out.add(m);
        }
        return out;
    }
}
