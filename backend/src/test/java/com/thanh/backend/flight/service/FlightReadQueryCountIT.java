package com.thanh.backend.flight.service;

import com.thanh.backend.AbstractIntegrationTest;
import com.thanh.backend.flight.enums.FlightStatus;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/** SQL statements per public read, so a lazy-loading regression (one query per association) fails a test. */
@TestPropertySource(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
class FlightReadQueryCountIT extends AbstractIntegrationTest {

    @Autowired FlightService flights;
    @Autowired EntityManagerFactory entityManagerFactory;

    long flightId;

    @BeforeEach
    void fixture() {
        jdbcTemplate.update("INSERT INTO airports(iata_code,name,city,country,timezone) VALUES ('QCA','Origin','Origin City','Vietnam','Asia/Ho_Chi_Minh'),('QCB','Dest','Dest City','Vietnam','Asia/Ho_Chi_Minh')");
        long airline = jdbcTemplate.queryForObject("INSERT INTO airlines(code,name) VALUES ('QC','Count Air') RETURNING id", Long.class);
        for (int i = 1; i <= 5; i++) {
            long aircraft = jdbcTemplate.queryForObject("INSERT INTO aircrafts(airline_code_id,model,total_seats,economy_seats,registration_no) VALUES (?,'QC-320',180,180,?) RETURNING id", Long.class, airline, "QC-REG-" + i);
            long id = jdbcTemplate.queryForObject("INSERT INTO flights(flight_no,airline_code_id,aircraft_id,origin_iata_id,dest_iata_id,departure_time,arrival_time,base_price,source) VALUES (?,?,?,(SELECT id FROM airports WHERE iata_code='QCA'),(SELECT id FROM airports WHERE iata_code='QCB'),now()+(?||' days')::interval,now()+(?||' days 2 hours')::interval,1000000,'MANUAL') RETURNING id", Long.class, "QC10" + i, airline, aircraft, i, i);
            if (i == 1) flightId = id;
        }
        jdbcTemplate.update("INSERT INTO flight_seats(flight_id,seat_no,cabin_class,status,price) SELECT ?, 'S'||g, 'ECONOMY', 'AVAILABLE', 1000000 FROM generate_series(1,180) g", flightId);
    }

    private long statements(Runnable read) {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        read.run();
        return statistics.getPrepareStatementCount();
    }

    @Test
    void seatMapNeedsTwoStatementsAndDoesNotGrowWithSeats() {
        long count = statements(() -> flights.getSeatsByFlightId(flightId));
        System.out.println("STATEMENTS seat-map=" + count);
        assertThat(count).as("flight with its associations + seats").isLessThanOrEqualTo(2);
    }

    @Test
    void flightDetailNeedsOneStatement() {
        long count = statements(() -> flights.getFlightById(flightId));
        System.out.println("STATEMENTS flight-detail=" + count);
        assertThat(count).isEqualTo(1);
    }

    @Test
    void searchDoesNotLoadAssociationsPerFlight() {
        long count = statements(() -> flights.searchFlights("QCA", "QCB", null, FlightStatus.SCHEDULED, PageRequest.of(0, 20), true));
        System.out.println("STATEMENTS search(5 flights)=" + count);
        // airport lookup + page + count; the number must not depend on how many flights come back
        assertThat(count).isLessThanOrEqualTo(3);
    }
}
