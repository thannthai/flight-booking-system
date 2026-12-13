package com.thanh.backend.common.exception;

import io.lettuce.core.RedisCommandTimeoutException;
import io.lettuce.core.RedisConnectionException;
import org.slf4j.Logger;
import org.springframework.data.redis.RedisConnectionFailureException;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Recognises "Redis cannot be reached in time" so callers can answer 503 (retry shortly) instead of a misleading
 * 401/500. Deliberately narrow: only connection failures and command timeouts, never an arbitrary RuntimeException
 * or a database timeout, so real bugs are not turned into 503s.
 */
public final class RedisOutage {

    private static final int MAX_CAUSE_DEPTH = 10;
    private static final long LOG_INTERVAL_MS = 10_000;
    private static final AtomicLong LAST_LOG = new AtomicLong();

    private RedisOutage() {
    }

    public static boolean isOutage(Throwable error) {
        Throwable current = error;
        for (int depth = 0; current != null && depth < MAX_CAUSE_DEPTH; depth++) {
            if (current instanceof RedisConnectionFailureException
                    || current instanceof RedisConnectionException
                    || current instanceof RedisCommandTimeoutException) {
                return true;
            }
            if (current.getCause() == current) {
                return false;
            }
            current = current.getCause();
        }
        return false;
    }

    /**
     * One line per interval, no stack trace and no key or argument values (the blacklist key contains the token id).
     * During an outage every request fails, so unthrottled logging would flood the log.
     */
    public static void logThrottled(Logger log, String where, Throwable error) {
        long now = System.currentTimeMillis();
        long last = LAST_LOG.get();
        if (now - last >= LOG_INTERVAL_MS && LAST_LOG.compareAndSet(last, now)) {
            log.warn("Redis unavailable ({}): {}; answering 503 (logged at most once per {} s)",
                    where, error.getClass().getSimpleName(), LOG_INTERVAL_MS / 1000);
        }
    }
}
