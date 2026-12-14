package com.thanh.backend.payment.scheduler;

import com.thanh.backend.AbstractIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

/** The expiry scheduler against real PostgreSQL: one run must clear more than one batch and survive a locked row. */
class BookingExpiryDrainIT extends AbstractIntegrationTest {

    @Autowired BookingPaymentCleanupScheduler scheduler;
    @Autowired DataSource dataSource;

    long userId;

    @BeforeEach
    void users() {
        userId = jdbcTemplate.queryForObject(
                "INSERT INTO users(email,password_hash,full_name,phone,role) VALUES ('drain@example.invalid','x','Drain','0900000300','ROLE_USER') RETURNING id",
                Long.class);
    }

    /** {@code count} PENDING bookings whose deadline passed {@code minutesAgo} minutes ago (negative = in the future). */
    void pendingBookings(String prefix, int count, int minutesAgo) {
        jdbcTemplate.update("""
                INSERT INTO booking(pnr,user_id,trip_type,base_amount,tax_amount,discount_amount,total_amount,status,payment_deadline)
                SELECT ?||g, ?, 'ONE_WAY', 1, 0, 0, 1, 'PENDING', now() - make_interval(mins => ?) - make_interval(secs => g)
                FROM generate_series(1, ?) g
                """, prefix, userId, minutesAgo, count);
    }

    int count(String status, String prefix) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM booking WHERE status = ? AND pnr LIKE ?", Integer.class, status, prefix + "%");
    }

    @Test
    void oneRunClearsMoreExpiredBookingsThanFitInOneBatch() {
        pendingBookings("EXP", 230, 10);      // past the deadline and the 90 s grace period
        pendingBookings("LIVE", 5, -10);      // deadline still ahead: must not be touched
        pendingBookings("GRACE", 5, 0);       // deadline just passed, still inside the grace period

        scheduler.cleanupExpiredBookings();

        assertThat(count("CANCELLED", "EXP")).isEqualTo(230);
        assertThat(count("PENDING", "EXP")).isZero();
        assertThat(count("PENDING", "LIVE")).isEqualTo(5);
        assertThat(count("PENDING", "GRACE")).isEqualTo(5);
    }

    @Test
    void aBookingLockedByAnotherTransactionIsSkippedAndTheRestStillExpire() throws Exception {
        pendingBookings("LCK", 130, 10);
        long lockedId = jdbcTemplate.queryForObject("SELECT id FROM booking WHERE pnr = 'LCK1'", Long.class);

        try (Connection other = dataSource.getConnection()) {
            other.setAutoCommit(false);
            try (Statement lock = other.createStatement()) {
                lock.execute("SELECT id FROM booking WHERE id = " + lockedId + " FOR UPDATE");

                long start = System.nanoTime();
                scheduler.cleanupExpiredBookings();   // waits out the 3 s lock timeout for that one booking
                long seconds = (System.nanoTime() - start) / 1_000_000_000L;

                assertThat(seconds).as("a locked booking costs one lock timeout, not a retry loop").isLessThan(20);
                assertThat(count("CANCELLED", "LCK")).isEqualTo(129);
                assertThat(jdbcTemplate.queryForObject("SELECT status FROM booking WHERE id = ?", String.class, lockedId))
                        .isEqualTo("PENDING");
            } finally {
                other.rollback();
            }
        }

        scheduler.cleanupExpiredBookings();           // the next tick picks it up once the lock is gone
        assertThat(count("CANCELLED", "LCK")).isEqualTo(130);
    }
}
