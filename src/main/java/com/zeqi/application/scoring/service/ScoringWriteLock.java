package com.zeqi.application.scoring.service;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Locale;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * 评分、公司缓存与 AI 队列共用的单机 SQLite 写锁与 SQLITE_BUSY 整事务退避重试工具。
 */
public final class ScoringWriteLock {

    public static final ReentrantLock LOCK = new ReentrantLock();
    private static final int MAX_RETRY_ATTEMPTS = 5;

    private ScoringWriteLock() {}

    public static <T> T executeInWriteTransaction(
            PlatformTransactionManager transactionManager,
            Runnable writeLockPrimer,
            Supplier<T> action
    ) {
        LOCK.lock();
        try {
            for (int attempt = 1; ; attempt++) {
                try {
                    if (transactionManager == null) {
                        return action.get();
                    }
                    TransactionTemplate template = new TransactionTemplate(transactionManager);
                    return template.execute(status -> {
                        if (writeLockPrimer != null) {
                            writeLockPrimer.run();
                        }
                        return action.get();
                    });
                } catch (RuntimeException e) {
                    if (!isSqliteBusyException(e) || attempt >= MAX_RETRY_ATTEMPTS) {
                        throw e;
                    }
                    try {
                        Thread.sleep(50L * attempt * attempt);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw e;
                    }
                }
            }
        } finally {
            LOCK.unlock();
        }
    }

    public static boolean isSqliteBusyException(Throwable t) {
        Throwable cur = t;
        int depth = 0;
        while (cur != null && depth < 12) {
            String msg = cur.getMessage();
            if (msg != null) {
                String upper = msg.toUpperCase(Locale.ROOT);
                if (upper.contains("SQLITE_BUSY")
                        || upper.contains("DATABASE IS LOCKED")
                        || upper.contains("DATABASE TABLE IS LOCKED")) {
                    return true;
                }
            }
            cur = cur.getCause();
            depth++;
        }
        return false;
    }
}
