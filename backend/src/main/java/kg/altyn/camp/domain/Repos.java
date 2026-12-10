package kg.altyn.camp.domain;

import jakarta.persistence.LockModeType;
import kg.altyn.camp.domain.Entities.*;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public final class Repos {
    private Repos() {}

    public interface RoomRepo extends JpaRepository<Room, String> {}

    public interface BedRepo extends JpaRepository<Bed, String> {
        List<Bed> findByRoomCode(String roomCode);
    }

    public interface EmployeeRepo extends JpaRepository<Employee, String> {}

    public interface GuestBookingRepo extends JpaRepository<GuestBooking, String> {}

    public interface StayRepo extends JpaRepository<Stay, Long> {
        List<Stay> findByActualOutIsNull();
        @Query("select s from Stay s where s.dateIn = :d")
        List<Stay> arrivedOn(LocalDate d);
        List<Stay> findByPersonIdOrderByDateInDesc(String personId);
        List<Stay> findByBedCodeOrderByDateInDesc(String bedCode);
        List<Stay> findByRoomCodeAndActualOutIsNull(String roomCode);
        Optional<Stay> findFirstByPersonIdAndActualOutIsNull(String personId);
        @Query("select distinct s.personId from Stay s where s.kind = 'GUEST'")
        List<String> guestIdsWithStay();
    }

    public interface RunRepo extends JpaRepository<SettlementRun, Long> {
        List<SettlementRun> findAllByOrderByRunDateDescIdDesc();
        List<SettlementRun> findByRunDateAndStatus(LocalDate runDate, String status);
        long countByStatus(String status);
    }

    public interface AuditRepo extends JpaRepository<AuditLog, Long> {
        List<AuditLog> findTop200ByOrderByIdDesc();
    }

    public interface NotificationRepo extends JpaRepository<Notification, Long> {
        List<Notification> findTop20ByPersonIdOrderByIdDesc(String personId);
    }

    public interface SportObjectRepo extends JpaRepository<SportObject, Long> {}

    public interface SportSlotRepo extends JpaRepository<SportSlot, Long> {}

    public interface SportSessionRepo extends JpaRepository<SportSession, Long> {
        Optional<SportSession> findBySlotIdAndSessionDate(Long slotId, LocalDate sessionDate);
        List<SportSession> findBySessionDateBetween(LocalDate from, LocalDate to);
        /** Блокирует строку занятия на время записи: одновременные записи выстраиваются в очередь. */
        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("select s from SportSession s where s.id = :id")
        Optional<SportSession> lockById(Long id);
    }

    public interface SportBookingRepo extends JpaRepository<SportBooking, Long> {
        List<SportBooking> findBySessionIdAndStatus(Long sessionId, String status);
        List<SportBooking> findByPersonIdAndStatus(String personId, String status);
        List<SportBooking> findBySessionIdInAndStatus(List<Long> sessionIds, String status);
        long countBySessionIdAndStatus(Long sessionId, String status);
    }

    public interface TicketRepo extends JpaRepository<Ticket, Long> {
        List<Ticket> findAllByOrderByIdDesc();
        List<Ticket> findByPersonIdOrderByIdDesc(String personId);
        long countByStatus(String status);
    }

    public interface MoveRequestRepo extends JpaRepository<MoveRequest, Long> {
        List<MoveRequest> findByPersonIdOrderByIdDesc(String personId);
        List<MoveRequest> findAllByOrderByIdDesc();
        long countByStatus(String status);
    }

    public interface AccountRepo extends JpaRepository<Account, String> {}

    public interface PartnerNoteRepo extends JpaRepository<PartnerNote, Long> {
        List<PartnerNote> findByToIdOrderByIdDesc(String toId);
        List<PartnerNote> findByFromIdOrderByIdDesc(String fromId);
    }

    public interface SportWaitRepo extends JpaRepository<SportWait, Long> {
        List<SportWait> findBySlotIdAndSessionDateOrderByIdAsc(Long slotId, LocalDate sessionDate);
        List<SportWait> findByPersonId(String personId);
        List<SportWait> findBySessionDateBetween(LocalDate from, LocalDate to);
    }

    public interface AuthSessionRepo extends JpaRepository<AuthSession, String> {}

    public interface SettingRepo extends JpaRepository<AppSetting, String> {}

    public interface SupplyItemRepo extends JpaRepository<SupplyItem, Long> {}

    public interface SupplyOrderRepo extends JpaRepository<SupplyOrder, Long> {
        List<SupplyOrder> findByPersonIdOrderByIdDesc(String personId);
        List<SupplyOrder> findByStatusOrderByIdAsc(String status);
        List<SupplyOrder> findTop30ByStatusInOrderByIdDesc(List<String> status);
    }

    public interface SupplyWishRepo extends JpaRepository<SupplyWish, Long> {
        List<SupplyWish> findByPersonId(String personId);
        List<SupplyWish> findByItemId(Long itemId);
    }

    public interface SheetLinkRepo extends JpaRepository<SheetLink, String> {}

    public interface SyncNoteRepo extends JpaRepository<SyncNote, Long> {
        List<SyncNote> findByDoneAtIsNullOrderByIdDesc();
        Optional<SyncNote> findFirstByPersonIdAndKindAndDoneAtIsNull(String personId, String kind);
    }
}
