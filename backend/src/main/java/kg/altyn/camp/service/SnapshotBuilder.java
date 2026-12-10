package kg.altyn.camp.service;

import kg.altyn.camp.domain.Entities.*;
import kg.altyn.camp.engine.Model;
import kg.altyn.camp.engine.Model.*;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Переводит записи базы в состояние, с которым работает движок расселения. */
public final class SnapshotBuilder {
    private SnapshotBuilder() {}

    public static Snapshot build(Collection<Room> rooms, Collection<Bed> beds, Collection<Stay> activeStays,
                                 Collection<Employee> employees, Collection<GuestBooking> bookings,
                                 Collection<String> guestsSeen, List<String> guestBuildings, int rotationDays) {
        Snapshot s = new Snapshot();
        s.rotationDays = rotationDays;
        s.guestBuildings.addAll(guestBuildings);
        for (Room r : rooms) {
            RoomS x = new RoomS();
            x.code = r.code; x.building = r.building; x.camp = r.camp; x.floor = r.floor; x.capacity = r.capacity;
            x.femaleFloor = r.femaleFloor; x.repair = "REPAIR".equals(r.status);
            s.rooms.put(x.code, x);
        }
        for (Bed b : beds) {
            if (!s.rooms.containsKey(b.roomCode)) continue;
            BedS x = new BedS();
            x.code = b.code; x.room = b.roomCode; x.ownerA = b.ownerA; x.ownerB = b.ownerB;
            s.beds.add(x);
        }
        for (Employee e : employees) {
            Emp x = new Emp();
            x.tab = e.tab; x.fio = e.fio; x.sex = e.sex; x.department = e.department; x.position = e.position;
            x.category = e.category; x.camp = e.camp; x.shift = e.shift; x.partner = e.partnerTab;
            s.employees.put(x.tab, x);
        }
        Map<String, GuestBooking> bookingById = new HashMap<>();
        for (GuestBooking g : bookings) {
            bookingById.put(g.id, g);
            Booking x = new Booking();
            x.id = g.id; x.fio = g.fio; x.sex = g.sex; x.org = g.org; x.dateIn = g.dateIn; x.dateOut = g.dateOut;
            s.bookings.add(x);
        }
        for (Stay st : activeStays) {
            Occ o = new Occ();
            o.bed = st.bedCode; o.personId = st.personId; o.fio = st.fio; o.kind = st.kind; o.plannedOut = st.plannedOut;
            if ("GUEST".equals(st.kind)) {
                GuestBooking g = bookingById.get(st.personId);
                o.sex = g != null ? g.sex : null;
            } else {
                Emp e = s.employees.get(st.personId);
                if (e != null) { o.sex = e.sex; o.shift = e.shift; }
            }
            s.occupants.add(o);
        }
        s.guestsSeen.addAll(guestsSeen);
        return s;
    }

    public static Snapshot fromSource(kg.altyn.camp.seed.SourceData d, List<String> guestBuildings) {
        return build(d.rooms, d.beds, d.stays, d.employees, d.bookings,
                d.stays.stream().filter(x -> "GUEST".equals(x.kind)).map(x -> x.personId).toList(), guestBuildings, 15);
    }
}
