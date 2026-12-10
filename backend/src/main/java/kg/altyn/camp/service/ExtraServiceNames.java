package kg.altyn.camp.service;

import java.util.ArrayList;
import java.util.List;

/** Службы, которые устраняют поломки, и виды поломок каждой службы — для экрана входа. */
final class ExtraServiceNames {
    private ExtraServiceNames() {}

    static List<String> all() { return new ArrayList<>(ExtraService.SERVICE.values()); }

    static List<String> categories(String service) {
        List<String> out = new ArrayList<>();
        ExtraService.SERVICE.forEach((code, svc) -> { if (svc.equals(service)) out.add(ExtraService.CATEGORY.get(code).toLowerCase()); });
        return out;
    }
}
