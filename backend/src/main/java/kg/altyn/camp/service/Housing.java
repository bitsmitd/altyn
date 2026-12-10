package kg.altyn.camp.service;

import java.util.concurrent.locks.ReentrantLock;

/** Одна очередь на все действия с жильём: и запросы коменданта, и автоматическое внесение правок из таблиц идут по одному. */
public final class Housing {
    public static final ReentrantLock LOCK = new ReentrantLock(true);
    private Housing() {}
}
