package kg.altyn.camp.domain;

import jakarta.persistence.*;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;

/**
 * Все таблицы системы. Поля открытые: сущности служат простыми записями,
 * логика расселения и спорта живёт в сервисах и в движке правил.
 */
public final class Entities {
    private Entities() {}

    /** Комната. status: WORKING — работает, REPAIR — на ремонте. */
    @Entity(name = "Room") @Table(name = "room")
    public static class Room {
        @Id public String code;
        public String building;
        public String camp;
        public int floor;
        public int capacity;
        public boolean femaleFloor;
        public String status = "WORKING";
    }

    /** Койко-место. За местом закреплены два сменщика: ownerA и ownerB (табельные номера). */
    @Entity(name = "Bed") @Table(name = "bed", indexes = @Index(columnList = "roomCode"))
    public static class Bed {
        @Id public String code;
        public String roomCode;
        public String building;
        public String camp;
        public String ownerA;
        public String ownerB;
    }

    /** Сотрудник из справочника. shift: DAY или NIGHT, sex: M или F. */
    @Entity(name = "Employee") @Table(name = "employee")
    public static class Employee {
        @Id public String tab;
        public String fio;
        public String sex;
        public String department;
        public String position;
        public String category;
        public String camp;
        public String shift;
        public String crew;
        public String partnerTab;
        /** true — добавлен из списка на вахту, в исходном справочнике его не было. */
        public boolean addedFromList;
        /** Дата, когда комендант завёл человека вручную (не из списка и не из справочника). */
        public LocalDate addedAt;
    }

    /** Бронь гостя. */
    @Entity(name = "GuestBooking") @Table(name = "guest_booking")
    public static class GuestBooking {
        @Id public String id;
        public String fio;
        public String sex;
        public String org;
        public String purpose;
        public LocalDate dateIn;
        public LocalDate dateOut;
    }

    /**
     * Проживание: кто, на каком месте, с какой по какую дату.
     * actualOut == null — человек живёт сейчас. Закрытые записи составляют историю проживания.
     */
    @Entity(name = "Stay") @Table(name = "stay", indexes = {@Index(columnList = "personId"), @Index(columnList = "bedCode"), @Index(columnList = "actualOut")})
    public static class Stay {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        public String bedCode;
        public String roomCode;
        public String building;
        public String camp;
        /** EMPLOYEE или GUEST */
        public String kind;
        public String personId;
        public String fio;
        public LocalDate dateIn;
        public LocalDate plannedOut;
        public LocalDate actualOut;
        @Column(length = 1000) public String note;
        /** Бельё выдано при заезде (отмечает комендант). */
        public Boolean linen;
        /** Жилец сам подтвердил с телефона: заселился. */
        public Instant arrivedAt;
        /** Жилец перед выездом отметил: бельё сдал, вещи убрал. */
        public Instant leftAt;
        public String leftNote;
    }

    /** Записка сменщику: тот, кто уезжает, оставляет её тому, кто заедет на это же место. */
    @Entity(name = "PartnerNote") @Table(name = "partner_note")
    public static class PartnerNote {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        public String fromId;
        public String fromFio;
        public String toId;
        public String bedCode;
        @Column(length = 400) public String text;
        public Instant createdAt;
        public Instant seenAt;
    }

    /** Очередь на занятие, где мест нет. Когда кто-то отменяет запись, первый в очереди записывается сам. */
    @Entity(name = "SportWait") @Table(name = "sport_wait")
    public static class SportWait {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        public Long slotId;
        public LocalDate sessionDate;
        public String personId;
        public String fio;
        public Instant createdAt;
    }

    /**
     * Заявка о поломке. category: PLUMBING, ELECTRIC, HEATING, TECH, FURNITURE, OTHER.
     * status: NEW — у коменданта, ASSIGNED — передана в службу, DONE — устранена.
     */
    @Entity(name = "Ticket") @Table(name = "ticket", indexes = @Index(columnList = "personId"))
    public static class Ticket {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        public String personId;
        public String fio;
        public String roomCode;
        public String building;
        public String camp;
        public String category;
        @Column(length = 1000) public String text;
        @Column(columnDefinition = "text") public String photo;
        /** Голосовое сообщение жильца (запись с телефона). */
        @Column(columnDefinition = "text") public String audio;
        /** Расшифровка голосового локальной моделью. sttState: DONE, FAILED, OFF. */
        @Column(columnDefinition = "text") public String transcript;
        public String sttState;
        /** Когда автор последний раз менял заявку, и вся история: кто, когда, что сделал (JSON). */
        public Instant editedAt;
        @Column(columnDefinition = "text") public String history;
        /** Что онлайн-модель увидела на фото (подсказка коменданту). photoState: DONE, FAILED, OFF. */
        @Column(length = 500) public String photoNote;
        public String photoCategory;
        public Boolean photoUrgent;
        public String photoState;
        /** Что модель советует сделать в первую очередь (одно предложение). */
        @Column(length = 400) public String photoAdvice;
        /** Жилец напомнил о заявке; комендант напомнил службе. */
        public Instant remindedAt;
        public Integer reminds;
        public Instant nudgedAt;
        /** Работник службы, который взял заявку. */
        public String workerId;
        public String workerName;
        public Instant takenAt;
        public boolean unlivable;
        public String status = "NEW";
        public String service;
        public String assignedBy;
        public Instant createdAt;
        public Instant assignedAt;
        public Instant doneAt;
        /** Ответ жильца после ремонта: true — всё в порядке, false — поломка осталась. */
        public Boolean confirmed;
    }

    /** Расселение на дату: загруженный список, решения коменданта и итог. status: PREVIEW или APPLIED. */
    @Entity(name = "SettlementRun") @Table(name = "settlement_run")
    public static class SettlementRun {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        public LocalDate runDate;
        public String fileName;
        public String fileHash;
        /** RULES или AI */
        public String mode = "RULES";
        public String status = "PREVIEW";
        public Instant createdAt;
        public Instant appliedAt;
        @Column(columnDefinition = "text") public String parsedJson;
        @Column(columnDefinition = "text") public String overridesJson;
        @Column(columnDefinition = "text") public String planJson;
        @Column(columnDefinition = "text") public String aiNote;
        /** Правила, которые комендант отключил для этого расселения, через запятую: SHIFT, BUILDING, DEPARTMENT. */
        public String relaxed;
        /** Откуда взят список: FOLDER — файл из общей папки, GOOGLE — Google Таблица. Только такие списки сверяются с источником автоматически. */
        public String source;
    }

    /** Журнал правок. */
    @Entity(name = "AuditLog") @Table(name = "audit_log")
    public static class AuditLog {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        public Instant ts;
        public String actor;
        public String action;
        @Column(columnDefinition = "text") public String details;
    }

    /** Сообщение жильцу (например, о переселении). */
    @Entity(name = "Notification") @Table(name = "notification", indexes = @Index(columnList = "personId"))
    public static class Notification {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        public String personId;
        public Instant ts;
        @Column(length = 1000) public String text;
        public boolean readFlag;
    }

    /** Спортивный объект или секция. */
    @Entity(name = "SportObject") @Table(name = "sport_object")
    public static class SportObject {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        public String name;
        public String camp;
        public int capacity;
        public String instructor;
    }

    /** Строка недельного расписания. dayOfWeek: 1 — понедельник, 7 — воскресенье. */
    @Entity(name = "SportSlot") @Table(name = "sport_slot")
    public static class SportSlot {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        public Long objectId;
        public int dayOfWeek;
        public LocalTime startTime;
        public LocalTime endTime;
        public String type;
    }

    /** Занятие на конкретную дату. Строка служит замком при проверке лимита мест. */
    @Entity(name = "SportSession") @Table(name = "sport_session", uniqueConstraints = @UniqueConstraint(columnNames = {"slotId", "sessionDate"}))
    public static class SportSession {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        public Long slotId;
        public LocalDate sessionDate;
    }

    /** Запись на занятие. status: BOOKED или CANCELLED. */
    @Entity(name = "SportBooking") @Table(name = "sport_booking", indexes = {@Index(columnList = "sessionId"), @Index(columnList = "personId")})
    public static class SportBooking {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        public Long sessionId;
        public String personId;
        public String fio;
        public String status = "BOOKED";
        public Boolean attended;
        public boolean walkIn;
        public Instant createdAt;
    }

    /** Просьба жильца о переселении. status: NEW, APPROVED, REJECTED, CANCELLED. */
    @Entity(name = "MoveRequest") @Table(name = "move_request")
    public static class MoveRequest {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        public String personId;
        public String fio;
        public String fromBed;
        /** Вид просьбы: MOVE переселение, LINEN бельё, CLEAN уборка, STAY сроки проживания, OTHER другое. Пусто у старых записей = MOVE. */
        public String kind;
        public String reason;
        @Column(length = 600) public String text;
        public String wish;
        /** Голосовое к просьбе и его расшифровка локальной моделью. */
        @Column(columnDefinition = "text") public String audio;
        @Column(columnDefinition = "text") public String transcript;
        public Instant editedAt;
        public String status = "NEW";
        @Column(length = 600) public String answer;
        public String toBed;
        public Instant createdAt;
        public Instant decidedAt;
        public String decidedBy;
        /** Переписка по просьбе: комендант уточняет, жилец отвечает. JSON-список {from, name, text, ts}. */
        @Column(columnDefinition = "text") public String thread;
        /** Номер разрешения, которое жилец показывает на складе. */
        public String permit;
        /** Когда и кто на складе выдал по разрешению: второй раз по тому же номеру не выдают. */
        public Instant permitUsedAt;
        public String permitUsedBy;
    }

    /** Учётная запись коменданта, руководителя или инструктора. role: commandant, manager, instructor. */
    @Entity(name = "Account") @Table(name = "account")
    public static class Account {
        @Id public String login;
        public String passHash;
        public String role;
        public String name;
        public String personId;
    }

    /** Открытый сеанс: по ключу сервер узнаёт, кто делает запрос и какая у него роль. */
    @Entity(name = "AuthSession") @Table(name = "auth_session")
    public static class AuthSession {
        @Id public String token;
        public String login;
        public String role;
        public String name;
        public String personId;
        /** Все окна, доступные человеку, через запятую: worker, instructor, service. */
        public String roles;
        /** Служба, заявки которой видит работник (для окна service). */
        public String service;
        public Instant createdAt;
    }

    /** Подключённая Google Таблица со списком на вахту. Приложение само забирает её и показывает изменения. */
    @Entity(name = "SheetLink") @Table(name = "sheet_link")
    public static class SheetLink {
        /** Идентификатор таблицы из ссылки Google. */
        @Id public String id;
        public String name;
        @Column(length = 1000) public String url;
        public String addedBy;
        public Instant addedAt;
    }

    /** Вопрос коменданту, который появился из-за правки во внешней таблице: приложение само такое не решает. */
    @Entity(name = "SyncNote") @Table(name = "sync_note")
    public static class SyncNote {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        public String personId;
        public String fio;
        /** REMOVED_ARRIVAL, ADDED_DEPARTURE, REMOVED_DEPARTURE, CHECK_PLACE */
        public String kind;
        @Column(length = 1000) public String text;
        public String source;
        public Instant createdAt;
        public Instant doneAt;
        public String doneBy;
    }

    /** Вещь на складе: остаток и признак набора при заезде. */
    @Entity(name = "SupplyItem") @Table(name = "supply_item")
    public static class SupplyItem {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        public String name;
        public int stock;
        /** Набор при заезде: один на проживание, одобрение кладовщика не нужно. */
        public boolean kit;
    }

    /** Заказ вещи со склада. status: NEW ждёт кладовщика, APPROVED одобрен и отложен, ISSUED выдан, REJECTED отказ, CANCELLED отменён жильцом. */
    @Entity(name = "SupplyOrder") @Table(name = "supply_order")
    public static class SupplyOrder {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        public String personId;
        public String fio;
        public String bed;
        public Long itemId;
        public String itemName;
        /** Проживание, во время которого сделан заказ: набор при заезде положен один на проживание. */
        public Long stayId;
        public String status = "NEW";
        @Column(length = 400) public String answer;
        public Instant createdAt;
        public Instant decidedAt;
        public String decidedBy;
        public Instant issuedAt;
    }

    /** Пожелание «привезите на склад»: вещь из списка, которой сейчас нет, или своя строка. */
    @Entity(name = "SupplyWish") @Table(name = "supply_wish")
    public static class SupplyWish {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        public String personId;
        public Long itemId;
        public String name;
        public Instant createdAt;
    }

    /** Настройки (например, текущая дата системы). */
    @Entity(name = "AppSetting") @Table(name = "app_setting")
    public static class AppSetting {
        @Id @Column(name = "skey") public String key;
        @Column(name = "svalue", length = 2000) public String value;
    }
}
