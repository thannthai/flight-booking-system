package com.thanh.backend.notification.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.HtmlUtils;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.DateTimeException;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

@Service
@RequiredArgsConstructor
public class TicketEmailOutbox {
    private static final DateTimeFormatter FLIGHT_TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm XXX");

    private final JdbcTemplate db;

    // Read the ticket snapshot while payment owns the booking lock. Sending needs only the outbox row.
    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(long bookingId, long userId, String recipient, String pnr, BigDecimal total) {
        if (recipient == null || recipient.isBlank()) {
            insert(bookingId, userId, "", "FAILED", "RECIPIENT_MISSING", null, null);
            return;
        }
        var lines = db.query("""
                SELECT f.flight_no, a.iata_code AS origin, a.timezone AS origin_zone,
                       z.iata_code AS destination, z.timezone AS destination_zone,
                       f.departure_time, f.arrival_time, p.full_name, s.seat_no
                FROM tickets t
                JOIN booking_legs leg ON leg.id = t.booking_leg_id
                JOIN flights f ON f.id = leg.flight_id
                JOIN airports a ON a.id = f.origin_iata_id
                JOIN airports z ON z.id = f.dest_iata_id
                JOIN passengers p ON p.id = t.passenger_id
                LEFT JOIN flight_seats s ON s.id = t.flight_seat_id
                WHERE t.booking_id = ?
                ORDER BY leg.leg_order, t.id
                """, (rs, row) -> """
                %s · %s → %s
                Khởi hành: %s
                Đến: %s
                Hành khách: %s · Ghế: %s
                """.formatted(rs.getString("flight_no"), rs.getString("origin"), rs.getString("destination"),
                localTime(rs.getObject("departure_time", OffsetDateTime.class), rs.getString("origin_zone")),
                localTime(rs.getObject("arrival_time", OffsetDateTime.class), rs.getString("destination_zone")),
                rs.getString("full_name"), rs.getString("seat_no") == null ? "Không có ghế riêng" : rs.getString("seat_no")),
                bookingId);

        String amount = NumberFormat.getNumberInstance(Locale.forLanguageTag("vi-VN")).format(total);
        String text = """
                Vé điện tử Skyway
                Mã đặt chỗ (PNR): %s
                Tổng tiền: %s VND

                %s
                Giờ khởi hành và giờ đến theo múi giờ của từng sân bay.
                """.formatted(pnr, amount, String.join("\n", lines));
        String html = "<html lang=\"vi\"><body><pre style=\"white-space:pre-wrap;font-family:sans-serif\">"
                + HtmlUtils.htmlEscape(text) + "</pre></body></html>";
        insert(bookingId, userId, recipient, "PENDING", null, text, html);
    }

    private void insert(long bookingId, long userId, String recipient, String status, String error, String text, String html) {
        db.update("""
                INSERT INTO notifications (booking_id, user_id, type, recipient_email, status,
                                           error_message, text_body, html_body, next_attempt_at)
                VALUES (?, ?, 'TICKET_ISSUED', ?, ?, ?, ?, ?, CASE WHEN ? = 'PENDING' THEN statement_timestamp() END)
                ON CONFLICT (booking_id, type) WHERE type = 'TICKET_ISSUED' DO NOTHING
                """, bookingId, userId, recipient, status, error, text, html, status);
    }

    private static String localTime(OffsetDateTime time, String zone) {
        try {
            return FLIGHT_TIME.format(time.atZoneSameInstant(ZoneId.of(zone)));
        } catch (DateTimeException exception) {
            // Preserve the stored offset for legacy airport data with an invalid time-zone ID.
            return FLIGHT_TIME.format(time);
        }
    }
}
