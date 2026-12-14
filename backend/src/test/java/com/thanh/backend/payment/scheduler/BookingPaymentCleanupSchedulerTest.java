package com.thanh.backend.payment.scheduler;

import com.thanh.backend.auth.entity.User;
import com.thanh.backend.booking.entity.Booking;
import com.thanh.backend.booking.entity.Ticket;
import com.thanh.backend.booking.enums.BookingStatus;
import com.thanh.backend.booking.enums.TicketStatus;
import com.thanh.backend.booking.repository.BookingRepository;
import com.thanh.backend.booking.repository.TicketRepository;
import com.thanh.backend.flight.entity.FlightSeat;
import com.thanh.backend.flight.enums.SeatStatus;
import com.thanh.backend.flight.repository.FlightSeatRepository;
import com.thanh.backend.payment.entity.Payment;
import com.thanh.backend.payment.enums.PaymentStatus;
import com.thanh.backend.payment.repository.PaymentRepository;
import com.thanh.backend.payment.service.PayOSGatewayService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class BookingPaymentCleanupSchedulerTest {

    @Mock
    private BookingRepository bookingRepository;
    @Mock
    private PaymentRepository paymentRepository;
    @Mock
    private TicketRepository ticketRepository;
    @Mock
    private FlightSeatRepository flightSeatRepository;
    @Mock
    private PayOSGatewayService payOSGatewayService;
    @Mock
    private TransactionTemplate transactionTemplate;

    private BookingPaymentCleanupScheduler scheduler;

    private User testUser;
    private Booking testBooking;
    private Payment testPayment;
    private FlightSeat testSeat;
    private Ticket testTicket;

    @BeforeEach
    void setUp() {
        scheduler = new BookingPaymentCleanupScheduler(
                bookingRepository,
                paymentRepository,
                ticketRepository,
                flightSeatRepository,
                payOSGatewayService,
                transactionTemplate
        );

        testUser = User.builder().email("user@example.com").build();
        ReflectionTestUtils.setField(testUser, "id", 100L);

        testBooking = Booking.builder()
                .pnr("XYZ999")
                .user(testUser)
                .totalAmount(new BigDecimal("2000000"))
                .status(BookingStatus.PENDING)
                .paymentDeadline(OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(2)) // Expired
                .build();
        ReflectionTestUtils.setField(testBooking, "id", 1L);

        testPayment = Payment.builder().provider("PAYOS")
                .booking(testBooking)
                .orderCode(1000000002L)
                .status(PaymentStatus.PENDING)
                .build();
        ReflectionTestUtils.setField(testPayment, "id", 20L);

        testSeat = FlightSeat.builder()
                .status(SeatStatus.BOOKED)
                .heldUntil(OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(5))
                .heldByUser(testUser)
                .build();
        ReflectionTestUtils.setField(testSeat, "id", 88L);

        testTicket = Ticket.builder()
                .booking(testBooking)
                .flightSeat(testSeat)
                .status(TicketStatus.PENDING)
                .build();
        ReflectionTestUtils.setField(testTicket, "id", 60L);

        lenient().doAnswer(invocation -> {
            TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(new SimpleTransactionStatus());
        }).when(transactionTemplate).execute(any());
    }

    @Test
    @DisplayName("Scheduler cleans up expired booking and releases seats")
    void cleanupExpiredBookings_Success() {
        when(bookingRepository.findExpiredPendingBookingKeys(any(OffsetDateTime.class), any(OffsetDateTime.class),
                any(Long.class), any(Pageable.class))).thenReturn(List.of(key(1L, 0)), List.of());
        when(bookingRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(testBooking));
        when(paymentRepository.findByBookingIdAndStatus(1L, PaymentStatus.PENDING)).thenReturn(Optional.of(testPayment));
        when(paymentRepository.findByIdForUpdate(20L)).thenReturn(Optional.of(testPayment));
        when(ticketRepository.findByBookingId(1L)).thenReturn(List.of(testTicket));

        scheduler.cleanupExpiredBookings();

        assertEquals(BookingStatus.CANCELLED, testBooking.getStatus());
        assertEquals("Payment timeout (deadline exceeded)", testBooking.getCancelReason());
        assertEquals(PaymentStatus.EXPIRED, testPayment.getStatus());
        assertEquals(TicketStatus.CANCELLED, testTicket.getStatus());

        // Seats are released only through the conditional, booking-scoped update.
        verify(flightSeatRepository).releaseBookedSeatForCancellation(88L, 1L);
        verify(flightSeatRepository, never()).save(any(FlightSeat.class));
        verify(payOSGatewayService).cancelPaymentLinkAsync(eq(1000000002L), eq("Booking payment timeout"));
    }

    // ---- paging, failure isolation, caps and the time budget ----

    private static BookingRepository.ExpiredBookingKey key(long id, int minuteOffset) {
        OffsetDateTime deadline = OffsetDateTime.of(2026, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC).plusMinutes(minuteOffset);
        return new BookingRepository.ExpiredBookingKey() {
            @Override public Long getId() { return id; }
            @Override public OffsetDateTime getPaymentDeadline() { return deadline; }
        };
    }

    /** A repository that behaves like the real keyset query over bookings 1..count (all expired and pending). */
    private List<Booking> stubExpiredBookings(int count) {
        List<Booking> bookings = new java.util.ArrayList<>();
        for (long id = 1; id <= count; id++) {
            Booking booking = Booking.builder().pnr("P" + id).user(testUser).totalAmount(BigDecimal.TEN)
                    .status(BookingStatus.PENDING)
                    .paymentDeadline(OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(10)).build();
            ReflectionTestUtils.setField(booking, "id", id);
            bookings.add(booking);
            when(bookingRepository.findByIdForUpdate(id)).thenReturn(Optional.of(booking));
        }
        when(bookingRepository.findExpiredPendingBookingKeys(any(), any(), any(), any())).thenAnswer(invocation -> {
            Long afterId = invocation.getArgument(2);
            Pageable page = invocation.getArgument(3);
            return bookings.stream()
                    .filter(b -> b.getStatus() == BookingStatus.PENDING && b.getId() > afterId)
                    .limit(page.getPageSize())
                    .map(b -> key(b.getId(), 0))
                    .toList();
        });
        return bookings;
    }

    @Test
    @DisplayName("One run drains more bookings than a single batch")
    void drainsAcrossSeveralBatches() {
        ReflectionTestUtils.setField(scheduler, "batchSize", 2);
        List<Booking> bookings = stubExpiredBookings(5);

        scheduler.cleanupExpiredBookings();

        assertEquals(5, bookings.stream().filter(b -> b.getStatus() == BookingStatus.CANCELLED).count());
    }

    @Test
    @DisplayName("A booking that fails neither stops the run nor repeats, and the ones behind it still expire")
    void aFailingBookingDoesNotStarveOrLoop() {
        ReflectionTestUtils.setField(scheduler, "batchSize", 2);
        List<Booking> bookings = stubExpiredBookings(6);
        // Bookings 1 and 2 fill the whole first page and fail every time.
        when(bookingRepository.findByIdForUpdate(1L)).thenThrow(new IllegalStateException("lock timeout"));
        when(bookingRepository.findByIdForUpdate(2L)).thenThrow(new IllegalStateException("lock timeout"));

        scheduler.cleanupExpiredBookings();

        assertEquals(BookingStatus.PENDING, bookings.get(0).getStatus());
        assertEquals(BookingStatus.PENDING, bookings.get(1).getStatus());
        assertEquals(4, bookings.stream().filter(b -> b.getStatus() == BookingStatus.CANCELLED).count());
        verify(bookingRepository, times(1)).findByIdForUpdate(1L); // attempted once per run, not retried in a loop
    }

    @Test
    @DisplayName("max-per-run caps the work of one run")
    void respectsTheCapPerRun() {
        ReflectionTestUtils.setField(scheduler, "batchSize", 2);
        ReflectionTestUtils.setField(scheduler, "maxPerRun", 3);
        List<Booking> bookings = stubExpiredBookings(10);

        scheduler.cleanupExpiredBookings();

        assertEquals(3, bookings.stream().filter(b -> b.getStatus() == BookingStatus.CANCELLED).count());
    }

    @Test
    @DisplayName("The time budget is checked per booking, so a slow page cannot overrun it")
    void stopsWhenTheTimeBudgetIsUsed() {
        ReflectionTestUtils.setField(scheduler, "batchSize", 50);
        ReflectionTestUtils.setField(scheduler, "timeBudgetSeconds", 0);
        List<Booking> bookings = stubExpiredBookings(5);

        scheduler.cleanupExpiredBookings();

        // The first booking is always attempted (so a run makes progress); the budget stops everything after it,
        // even though they were all in the same page.
        assertEquals(1, bookings.stream().filter(b -> b.getStatus() == BookingStatus.CANCELLED).count());
    }
}
