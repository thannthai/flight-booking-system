package com.thanh.backend.booking.repository;

import com.thanh.backend.booking.entity.Booking;
import com.thanh.backend.common.persistence.LockTimeoutSupport;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface BookingRepository extends JpaRepository<Booking, Long>, LockTimeoutSupport<Booking, Long> {

    Optional<Booking> findByPnr(String pnr);

    boolean existsByPnr(String pnr);

    /** True when any leg of the booking is on a flight that can no longer be sold or paid for. */
    @Query("""
            SELECT COUNT(l) > 0 FROM BookingLeg l
            WHERE l.booking.id = :bookingId
              AND l.flight.status NOT IN (com.thanh.backend.flight.enums.FlightStatus.SCHEDULED,
                                          com.thanh.backend.flight.enums.FlightStatus.DELAYED)
            """)
    boolean hasLegOnNonBookableFlight(@Param("bookingId") Long bookingId);

    @Query("SELECT b FROM Booking b WHERE b.user.id = :userId ORDER BY b.createdAt DESC")
    Page<Booking> findByUserId(@Param("userId") Long userId, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT b FROM Booking b WHERE b.id = :id")
    Optional<Booking> selectByIdForUpdate(@Param("id") Long id);

    /**
     * Locks the booking row. Must run inside a transaction: it first sets a real {@code lock_timeout} (the JPA lock
     * timeout hint does nothing on PostgreSQL, see {@link LockTimeoutSupport}), so a row locked elsewhere fails after
     * {@value LockTimeoutSupport#LOCK_WAIT} instead of waiting forever.
     */
    default Optional<Booking> findByIdForUpdate(Long id) {
        setLocalLockTimeout(LOCK_WAIT);
        return selectByIdForUpdate(id);
    }

    /** One expired, still-pending booking: its id and the deadline it is ordered by. */
    interface ExpiredBookingKey {
        Long getId();

        OffsetDateTime getPaymentDeadline();
    }

    /**
     * Expired PENDING bookings after the given position, ordered by {@code (payment_deadline, id)}. Paging by
     * position instead of "first N" means a booking that keeps failing cannot hide the ones behind it.
     */
    @Query("""
            SELECT b.id AS id, b.paymentDeadline AS paymentDeadline FROM Booking b
            WHERE b.status = 'PENDING' AND b.paymentDeadline <= :cutoffTime
              AND (b.paymentDeadline > :afterDeadline OR (b.paymentDeadline = :afterDeadline AND b.id > :afterId))
            ORDER BY b.paymentDeadline ASC, b.id ASC
            """)
    List<ExpiredBookingKey> findExpiredPendingBookingKeys(@Param("cutoffTime") OffsetDateTime cutoffTime,
                                                          @Param("afterDeadline") OffsetDateTime afterDeadline,
                                                          @Param("afterId") Long afterId,
                                                          Pageable pageable);
}
