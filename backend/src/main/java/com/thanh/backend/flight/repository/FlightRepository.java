package com.thanh.backend.flight.repository;

import com.thanh.backend.flight.entity.Flight;
import com.thanh.backend.flight.enums.FlightStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.Optional;

@Repository
public interface FlightRepository extends JpaRepository<Flight, Long> {

    Optional<Flight> findByFlightNo(String flightNo);

    /**
     * The flight with everything its public responses show (airline, aircraft and the aircraft's airline, origin and
     * destination) in one statement, instead of one lazy load per association.
     */
    @Query("""
            SELECT f FROM Flight f
            JOIN FETCH f.airline
            JOIN FETCH f.aircraft ac
            JOIN FETCH ac.airline
            JOIN FETCH f.origin
            JOIN FETCH f.dest
            WHERE f.id = :id
            """)
    Optional<Flight> findDetailedById(@Param("id") Long id);

    boolean existsByFlightNo(String flightNo);

    boolean existsByAircraftId(Long aircraftId);

    boolean existsByAirlineId(Long airlineId);

    /**
     * True when any booking, including a cancelled one, still references the flight. Written as JPQL on the
     * entity name so the flight module takes no compile-time dependency on the booking module.
     */
    @Query("SELECT COUNT(l) > 0 FROM BookingLeg l WHERE l.flight.id = :flightId")
    boolean hasBookingLegs(@Param("flightId") Long flightId);

    boolean existsByOriginIdOrDestId(Long originId, Long destId);

    @Query(value = """
            SELECT f FROM Flight f
            JOIN FETCH f.airline
            JOIN FETCH f.aircraft ac
            JOIN FETCH ac.airline
            JOIN FETCH f.origin
            JOIN FETCH f.dest
            WHERE (:origin IS NULL OR FUNCTION('unaccent', LOWER(f.origin.iataCode)) = FUNCTION('unaccent', LOWER(cast(:origin as string))) OR FUNCTION('unaccent', LOWER(f.origin.city)) = FUNCTION('unaccent', LOWER(cast(:origin as string))))
              AND (:destination IS NULL OR FUNCTION('unaccent', LOWER(f.dest.iataCode)) = FUNCTION('unaccent', LOWER(cast(:destination as string))) OR FUNCTION('unaccent', LOWER(f.dest.city)) = FUNCTION('unaccent', LOWER(cast(:destination as string))))
              AND (cast(:startOfDay as java.time.OffsetDateTime) IS NULL OR f.departureTime >= :startOfDay)
              AND (cast(:endOfDay as java.time.OffsetDateTime) IS NULL OR f.departureTime <= :endOfDay)
              AND (:status IS NULL OR f.status = :status)
              AND (:upcomingOnly = false OR f.departureTime > cast(function('clock_timestamp') as OffsetDateTime))
            """,
            countQuery = """
            SELECT COUNT(f) FROM Flight f
            WHERE (:origin IS NULL OR FUNCTION('unaccent', LOWER(f.origin.iataCode)) = FUNCTION('unaccent', LOWER(cast(:origin as string))) OR FUNCTION('unaccent', LOWER(f.origin.city)) = FUNCTION('unaccent', LOWER(cast(:origin as string))))
              AND (:destination IS NULL OR FUNCTION('unaccent', LOWER(f.dest.iataCode)) = FUNCTION('unaccent', LOWER(cast(:destination as string))) OR FUNCTION('unaccent', LOWER(f.dest.city)) = FUNCTION('unaccent', LOWER(cast(:destination as string))))
              AND (cast(:startOfDay as java.time.OffsetDateTime) IS NULL OR f.departureTime >= :startOfDay)
              AND (cast(:endOfDay as java.time.OffsetDateTime) IS NULL OR f.departureTime <= :endOfDay)
              AND (:status IS NULL OR f.status = :status)
              AND (:upcomingOnly = false OR f.departureTime > cast(function('clock_timestamp') as OffsetDateTime))
            """)
    Page<Flight> searchFlights(
            @Param("origin") String origin,
            @Param("destination") String destination,
            @Param("startOfDay") OffsetDateTime startOfDay,
            @Param("endOfDay") OffsetDateTime endOfDay,
            @Param("status") FlightStatus status,
            @Param("upcomingOnly") boolean upcomingOnly,
            Pageable pageable
    );
}
