package com.thanh.backend.common.persistence;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.NoRepositoryBean;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * Gives a repository a real PostgreSQL {@code lock_timeout} for the current transaction.
 *
 * <p>The {@code jakarta.persistence.lock.timeout} query hint is ignored by Hibernate's PostgreSQL dialect (it only
 * honours NOWAIT and SKIP LOCKED), so a {@code SELECT ... FOR UPDATE} on a row locked elsewhere waits
 * <em>indefinitely</em>: one stalled transaction then stalls every request, webhook and scheduler run that touches the
 * same booking. Call {@link #setLocalLockTimeout} at the start of a transaction, before its first lock; the setting
 * ends with the transaction. A wait that exceeds it fails with a lock-timeout exception (mapped to 503 by the API).
 */
@NoRepositoryBean
public interface LockTimeoutSupport<T, ID> extends Repository<T, ID> {

    /** How long a transaction may wait for a row lock held by another transaction. */
    String LOCK_WAIT = "3s";

    @Query(value = "SELECT set_config('lock_timeout', :timeout, true)", nativeQuery = true)
    String setLocalLockTimeout(@Param("timeout") String timeout);
}
