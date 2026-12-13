package com.thanh.backend.common.exception;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GlobalExceptionHandlerTest {

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final GlobalExceptionHandler handler = new GlobalExceptionHandler(meters);

    @Test
    void countsApplicationErrorsPerCodeAndKeepsTheResponseContract() {
        var response = handler.handleAppException(new AppException(ErrorCode.SEAT_HELD));
        handler.handleAppException(new AppException(ErrorCode.SEAT_HELD));
        handler.handleAppException(new AppException(ErrorCode.FLIGHT_NOT_FOUND));

        assertEquals(409, response.getStatusCode().value());
        assertEquals("SEAT_HELD", response.getBody().getErrorCode());
        assertEquals(2.0, meters.counter("app.errors", "code", "SEAT_HELD").count());
        assertEquals(1.0, meters.counter("app.errors", "code", "FLIGHT_NOT_FOUND").count());
    }

    @Test
    void countsUnhandledExceptionsAsInternalError() {
        var response = handler.handleGeneralException(new IllegalStateException("boom"));

        assertEquals(500, response.getStatusCode().value());
        assertEquals(1.0, meters.counter("app.errors", "code", "INTERNAL_ERROR").count());
    }
}
