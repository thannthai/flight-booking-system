package com.thanh.backend.payment.repository;

import com.thanh.backend.payment.entity.Payment;
import com.thanh.backend.payment.enums.PaymentStatus;
import com.thanh.backend.common.persistence.LockTimeoutSupport;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface PaymentRepository extends JpaRepository<Payment, Long>, LockTimeoutSupport<Payment, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Payment p WHERE p.id = :id")
    Optional<Payment> selectByIdForUpdate(@Param("id") Long id);

    /** Locks the payment row; bounded by a real {@code lock_timeout} like {@code BookingRepository.findByIdForUpdate}. */
    default Optional<Payment> findByIdForUpdate(Long id) {
        setLocalLockTimeout(LOCK_WAIT);
        return selectByIdForUpdate(id);
    }

    Optional<Payment> findByOrderCode(Long orderCode);

    Optional<Payment> findByBookingIdAndStatus(@Param("bookingId") Long bookingId, @Param("status") PaymentStatus status);

    Optional<Payment> findTopByBookingIdOrderByCreatedAtDesc(Long bookingId);

    /** Newest first; callers take the first row per booking. */
    List<Payment> findByBookingIdInOrderByCreatedAtDescIdDesc(Collection<Long> bookingIds);

    @Query(value = "SELECT nextval('payment_order_code_seq')", nativeQuery = true)
    Long getNextOrderCode();
}
