package kg.altyn.camp.web;

import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import kg.altyn.camp.domain.Entities.AuthSession;
import kg.altyn.camp.service.AuthService;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Проверка доступа на сервере: у каждой роли свой набор запросов.
 * Скрыть экран в интерфейсе недостаточно — запрос чужой роли сервер отклоняет сам.
 */
@Component
public class AuthFilter implements Filter {
    public static final String ATTR = "altyn.session";
    final AuthService auth;

    public AuthFilter(AuthService auth) { this.auth = auth; }

    @Override
    public void doFilter(ServletRequest rq, ServletResponse rs, FilterChain chain) throws IOException, ServletException {
        HttpServletRequest req = (HttpServletRequest) rq;
        HttpServletResponse res = (HttpServletResponse) rs;
        // Путь берётся таким, каким его увидит контроллер: уже раскодированным и без «;параметров».
        // Иначе «/%61pi/…» и «/api;x/…» прошли бы мимо проверки, а контроллер их бы выполнил.
        String path = req.getServletPath() + (req.getPathInfo() == null ? "" : req.getPathInfo());
        if (!path.startsWith("/api/") || path.equals("/api/login") || path.equals("/api/demo-accounts") || path.equals("/api/state") || path.startsWith("/api/open/")) {
            chain.doFilter(rq, rs);
            return;
        }
        String token = req.getHeader("X-Token");
        if (token == null) token = req.getParameter("token");
        AuthSession s = auth.session(token);
        if (s == null) { deny(res, 401, "Войдите в систему"); return; }
        if (!allowed(s, req.getMethod(), path.substring(4), req)) { deny(res, 403, "Для вашей роли это действие недоступно"); return; }
        req.setAttribute(ATTR, s);
        final String actor = URLEncoder.encode(s.name == null ? s.login : s.name, StandardCharsets.UTF_8).replace("+", "%20");
        // Имя для журнала правок берётся из сеанса, а не из того, что прислал браузер.
        chain.doFilter(new HttpServletRequestWrapper(req) {
            @Override public String getHeader(String name) { return "X-Actor".equalsIgnoreCase(name) ? actor : super.getHeader(name); }
            @Override public java.util.Enumeration<String> getHeaders(String name) {
                return "X-Actor".equalsIgnoreCase(name) ? java.util.Collections.enumeration(java.util.List.of(actor)) : super.getHeaders(name);
            }
            @Override public java.util.Enumeration<String> getHeaderNames() {
                java.util.Set<String> names = new java.util.LinkedHashSet<>(java.util.Collections.list(super.getHeaderNames()));
                names.add("X-Actor");
                return java.util.Collections.enumeration(names);
            }
        }, rs);
    }

    static boolean allowed(AuthSession s, String method, String p, HttpServletRequest req) {
        if (p.equals("/logout") || p.equals("/me") || p.equals("/me/link")) return true;
        for (String role : (s.roles == null ? String.valueOf(s.role) : s.roles).split(","))
            if (allowedFor(role, s, method, p, req)) return true;
        return false;
    }

    private static boolean allowedFor(String role, AuthSession s, String method, String p, HttpServletRequest req) {
        boolean get = "GET".equals(method);
        switch (role) {
            case "commandant":
                return true;
            case "manager":
                // Руководитель только смотрит. Помощнику может задать вопрос, но выполнить действие не может.
                return get || p.equals("/assistant");
            case "store":
                // Кладовщик только проверяет номер разрешения и отмечает выдачу.
                // Склад: одобряет заказы жильцов, выдаёт, ведёт остатки.
                return get ? p.equals("/permits") || p.matches("/permits/[^/]+") || p.equals("/supply/desk")
                        : p.matches("/permits/[^/]+/use") || p.matches("/supply/orders/\\d+/(decide|issue)") || p.equals("/supply/stock") || p.equals("/supply/items");
            case "instructor":
                if (p.equals("/sport/instructor")) return s.name != null && s.name.equals(req.getParameter("name"));
                return p.equals("/sport/session") || p.equals("/sport/attendance") || p.equals("/sport/walkin") || (get && p.equals("/sport/candidates"));
            case "service":
                // Работник службы видит и закрывает только заявки, переданные его службе (служба проверяется в запросе).
                return (get && p.equals("/service/tickets")) || (!get && p.matches("/tickets/\\d+/(take|untake|service-done)"));
            case "worker":
                String own = s.personId;
                if (own == null) return false;
                if (get && p.equals("/people/" + own)) return true;
                if (get && (p.equals("/sport/schedule") || p.equals("/sport/my") || p.equals("/tickets") || p.equals("/requests/my") || p.equals("/worker/home") || p.equals("/supply"))) return own.equals(req.getParameter("person"));
                // Чьи это запись, заявка и просьба, проверяется в самих запросах: человек действует только за себя.
                if (!get && (p.equals("/supply/orders") || p.equals("/supply/wishes") || p.matches("/supply/orders/\\d+/cancel"))) return true;
                return !get && (p.equals("/sport/book") || p.equals("/sport/cancel") || p.equals("/tickets") || p.equals("/requests")
                        || p.equals("/sport/wait") || p.equals("/sport/unwait") || p.matches("/tickets/\\d+/remind")
                        || p.equals("/worker/note") || p.equals("/worker/note/seen") || p.equals("/worker/arrived") || p.equals("/worker/leaving") || p.equals("/worker/understand")
                        || p.matches("/tickets/\\d+/(confirm|edit|cancel)") || p.matches("/requests/\\d+/(cancel|edit|say)"));
            default:
                return false;
        }
    }

    private static void deny(HttpServletResponse res, int code, String msg) throws IOException {
        res.setStatus(code);
        res.setContentType("application/json;charset=UTF-8");
        res.getWriter().write("{\"status\":" + code + ",\"message\":\"" + msg + "\"}");
    }
}
