package com.thanh.backend.common.exception;

import io.lettuce.core.RedisCommandTimeoutException;
import io.lettuce.core.RedisConnectionException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.transaction.TransactionSystemException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RedisOutageTest {

    @Test
    void recognisesConnectionFailuresAndCommandTimeouts() {
        assertTrue(RedisOutage.isOutage(new RedisConnectionFailureException("refused")));
        assertTrue(RedisOutage.isOutage(new RedisConnectionException("cannot connect")));
        assertTrue(RedisOutage.isOutage(new RedisCommandTimeoutException("timed out")));
        // Spring Data translates a Lettuce timeout to QueryTimeoutException with the Lettuce exception as cause.
        assertTrue(RedisOutage.isOutage(new QueryTimeoutException("Redis command timed out",
                new RedisCommandTimeoutException("Command timed out after 1 second(s)"))));
    }

    @Test
    void recognisesAnOutageWrappedByOtherExceptions() {
        assertTrue(RedisOutage.isOutage(new TransactionSystemException("commit failed",
                new RedisConnectionFailureException("down"))));
    }

    @Test
    void doesNotTurnOtherFailuresIntoOutages() {
        assertFalse(RedisOutage.isOutage(new IllegalStateException("bug")));
        assertFalse(RedisOutage.isOutage(new NullPointerException()));
        // A database timeout or outage is not a Redis outage.
        assertFalse(RedisOutage.isOutage(new QueryTimeoutException("SQL timeout")));
        assertFalse(RedisOutage.isOutage(new DataAccessResourceFailureException("database down")));
        assertFalse(RedisOutage.isOutage(null));
    }

    @Test
    void survivesACyclicCauseChain() {
        RuntimeException a = new RuntimeException("a");
        RuntimeException b = new RuntimeException("b", a);
        a.initCause(b);
        assertFalse(RedisOutage.isOutage(a));
    }
}
