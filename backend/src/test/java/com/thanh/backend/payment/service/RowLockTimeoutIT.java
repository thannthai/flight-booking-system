package com.thanh.backend.payment.service;

import com.thanh.backend.AbstractIntegrationTest;
import com.thanh.backend.auth.entity.User;
import com.thanh.backend.auth.repository.UserRepository;
import com.thanh.backend.booking.service.BookingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.PessimisticLockingFailureException;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A row lock held by another transaction must cost a request a short, bounded wait and then a retryable failure.
 * The JPA lock.timeout hint does nothing on PostgreSQL, so before LockTimeoutSupport these calls waited forever.
 */
class RowLockTimeoutIT extends AbstractIntegrationTest {

    @Autowired BookingService bookings;
    @Autowired PaymentService payments;
    @Autowired UserRepository users;
    @Autowired DataSource dataSource;

    User user;
    long bookingId;
    long paymentId;

    @BeforeEach
    void fixture() {
        long uid = jdbcTemplate.queryForObject(
                "INSERT INTO users(email,password_hash,full_name,phone,role) VALUES ('lock@example.invalid','x','Lock','0900000500','ROLE_USER') RETURNING id", Long.class);
        user = users.findById(uid).orElseThrow();
        bookingId = jdbcTemplate.queryForObject("""
                INSERT INTO booking(pnr,user_id,trip_type,base_amount,tax_amount,discount_amount,total_amount,status,payment_deadline)
                VALUES ('LOCK01',?,'ONE_WAY',1,0,0,1,'PENDING', now() + interval '10 minutes') RETURNING id
                """, Long.class, uid);
        paymentId = jdbcTemplate.queryForObject(
                "INSERT INTO payments(booking_id,provider,amount,status) VALUES (?,'PAYOS',1,'PENDING') RETURNING id", Long.class, bookingId);
    }

    /** Holds a row lock in a second connection while {@code action} runs, then releases it. */
    private long whileRowIsLocked(String table, long id, Runnable action) throws Exception {
        try (Connection other = dataSource.getConnection()) {
            other.setAutoCommit(false);
            try (Statement statement = other.createStatement()) {
                statement.execute("SELECT id FROM " + table + " WHERE id = " + id + " FOR UPDATE");
                long start = System.nanoTime();
                action.run();
                return (System.nanoTime() - start) / 1_000_000;
            } finally {
                other.rollback();
            }
        }
    }

    private String status(String table, long id) {
        return jdbcTemplate.queryForObject("SELECT status FROM " + table + " WHERE id = ?", String.class, id);
    }

    @Test
    void cancellingABookingWhoseRowIsLockedFailsAfterTheLockTimeoutAndChangesNothing() throws Exception {
        long millis = whileRowIsLocked("booking", bookingId, () ->
                assertThatThrownBy(() -> bookings.cancelBooking(user, bookingId)).isInstanceOf(PessimisticLockingFailureException.class));

        assertThat(millis).as("waited about the 3 s lock timeout, neither forever nor not at all").isBetween(2_000L, 12_000L);
        assertThat(status("booking", bookingId)).isEqualTo("PENDING");
        assertThat(status("payments", paymentId)).isEqualTo("PENDING");

        bookings.cancelBooking(user, bookingId); // the same call works once the lock is gone
        assertThat(status("booking", bookingId)).isEqualTo("CANCELLED");
    }

    @Test
    void aLockedPaymentRollsTheWholeCancellationBack() throws Exception {
        long millis = whileRowIsLocked("payments", paymentId, () ->
                assertThatThrownBy(() -> bookings.cancelBooking(user, bookingId)).isInstanceOf(PessimisticLockingFailureException.class));

        assertThat(millis).isBetween(2_000L, 12_000L);
        // the booking lock was taken first and must have been rolled back with everything else
        assertThat(status("booking", bookingId)).isEqualTo("PENDING");
        assertThat(status("payments", paymentId)).isEqualTo("PENDING");
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM booking WHERE id = ? AND cancelled_at IS NOT NULL", Integer.class, bookingId)).isZero();
    }

    @Test
    void creatingAPaymentLinkForALockedBookingFailsBeforeAnyProviderCall() throws Exception {
        long millis = whileRowIsLocked("booking", bookingId, () ->
                assertThatThrownBy(() -> payments.createPaymentLink(bookingId, user.getId())).isInstanceOf(PessimisticLockingFailureException.class));

        assertThat(millis).isBetween(2_000L, 12_000L);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM payments WHERE booking_id = ? AND payment_url IS NOT NULL", Integer.class, bookingId)).isZero();
    }
}
