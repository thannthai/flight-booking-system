package com.thanh.backend.notification.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.List;

@Repository
@RequiredArgsConstructor
public class NotificationDeliveryStore {
    private final JdbcTemplate db;

    public record Delivery(long id, int attempt, String recipient, String text, String html, boolean exhausted) {}

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public List<Delivery> claim(int limit, int maxAttempts, Duration lease) {
        return db.query("""
                UPDATE notifications
                SET status = CASE WHEN attempts < ? THEN 'SENDING' ELSE 'FAILED' END,
                    locked_until = CASE WHEN attempts < ? THEN statement_timestamp() + ? * interval '1 millisecond' END,
                    attempts = CASE WHEN attempts < ? THEN attempts + 1 ELSE attempts END,
                    error_message = CASE WHEN attempts >= ? THEN 'ATTEMPTS_EXHAUSTED' ELSE error_message END,
                    next_attempt_at = NULL, updated_at = statement_timestamp()
                WHERE id IN (
                    SELECT id FROM notifications
                    WHERE type = 'TICKET_ISSUED' AND status IN ('PENDING', 'SENDING')
                      AND COALESCE(locked_until, next_attempt_at) <= statement_timestamp()
                    ORDER BY COALESCE(locked_until, next_attempt_at), id
                    LIMIT ? FOR UPDATE SKIP LOCKED
                )
                RETURNING id, attempts, recipient_email, text_body, html_body, status
                """, (rs, row) -> new Delivery(rs.getLong("id"), rs.getInt("attempts"), rs.getString("recipient_email"),
                rs.getString("text_body"), rs.getString("html_body"), rs.getString("status").equals("FAILED")),
                maxAttempts, maxAttempts, lease.toMillis(), maxAttempts, maxAttempts, limit);
    }

    public boolean renew(Delivery delivery, Duration lease) {
        return db.update("""
                UPDATE notifications SET locked_until = statement_timestamp() + ? * interval '1 millisecond',
                                         updated_at = statement_timestamp()
                WHERE id = ? AND attempts = ? AND status = 'SENDING' AND locked_until > statement_timestamp()
                """, lease.toMillis(), delivery.id(), delivery.attempt()) == 1;
    }

    public boolean sent(Delivery delivery) {
        return db.update("""
                UPDATE notifications SET status = 'SENT', locked_until = NULL, sent_at = statement_timestamp(),
                                         error_message = NULL, updated_at = statement_timestamp()
                WHERE id = ? AND attempts = ? AND status = 'SENDING'
                """, delivery.id(), delivery.attempt()) == 1;
    }

    public boolean failed(Delivery delivery, boolean retry, Duration backoff) {
        return db.update("""
                UPDATE notifications SET status = ?, locked_until = NULL, error_message = 'SMTP_FAILURE',
                                         next_attempt_at = CASE WHEN ? THEN statement_timestamp() + ? * interval '1 millisecond' END,
                                         updated_at = statement_timestamp()
                WHERE id = ? AND attempts = ? AND status = 'SENDING'
                """, retry ? "PENDING" : "FAILED", retry, backoff.toMillis(), delivery.id(), delivery.attempt()) == 1;
    }
}
