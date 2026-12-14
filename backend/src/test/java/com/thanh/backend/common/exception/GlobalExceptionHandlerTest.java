package com.thanh.backend.common.exception;

import io.lettuce.core.RedisCommandTimeoutException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.http.HttpMethod;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class GlobalExceptionHandlerTest {

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final GlobalExceptionHandler handler = new GlobalExceptionHandler(meters);

    private double errors(String code) {
        return meters.counter("app.errors", "code", code).count();
    }

    @Test
    void countsApplicationErrorsPerCodeAndKeepsTheResponseContract() {
        var response = handler.handleAppException(new AppException(ErrorCode.SEAT_HELD));
        handler.handleAppException(new AppException(ErrorCode.SEAT_HELD));
        handler.handleAppException(new AppException(ErrorCode.FLIGHT_NOT_FOUND));

        assertEquals(409, response.getStatusCode().value());
        assertEquals("SEAT_HELD", response.getBody().getErrorCode());
        assertEquals(2.0, errors("SEAT_HELD"));
        assertEquals(1.0, errors("FLIGHT_NOT_FOUND"));
    }

    @Test
    void unhandledExceptionsAreStill500() {
        var response = handler.handleGeneralException(new IllegalStateException("boom"));

        assertEquals(500, response.getStatusCode().value());
        assertEquals("INTERNAL_ERROR", response.getBody().getErrorCode());
        assertEquals(1.0, errors("INTERNAL_ERROR"));
    }

    @Test
    void redisOutageIs503WithRetryAfterAndItsOwnCounter() {
        var response = handler.handleGeneralException(new RedisConnectionFailureException("refused"));

        assertEquals(503, response.getStatusCode().value());
        assertEquals("SERVICE_UNAVAILABLE", response.getBody().getErrorCode());
        assertEquals("5", response.getHeaders().getFirst("Retry-After"));
        assertEquals(1.0, errors("SERVICE_UNAVAILABLE"));
        assertEquals(0.0, errors("INTERNAL_ERROR"));
    }

    @Test
    void redisCommandTimeoutIs503() {
        var response = handler.handleGeneralException(new QueryTimeoutException("timed out",
                new RedisCommandTimeoutException("Command timed out")));

        assertEquals(503, response.getStatusCode().value());
    }

    @Test
    void aRowLockTimeoutIs503ResourceBusyWithRetryAfterNotAnInternalError() {
        var response = handler.handleGeneralException(
                new org.springframework.dao.CannotAcquireLockException("could not obtain lock on row in relation booking"));

        assertEquals(503, response.getStatusCode().value());
        assertEquals("RESOURCE_BUSY", response.getBody().getErrorCode());
        assertEquals("2", response.getHeaders().getFirst("Retry-After"));
        assertEquals(1.0, errors("RESOURCE_BUSY"));
        assertEquals(0.0, errors("INTERNAL_ERROR"));
    }

    @Test
    void aRowLockTimeoutWrappedByATransactionExceptionIsStill503() {
        var response = handler.handleGeneralException(new org.springframework.transaction.TransactionSystemException(
                "commit failed", new org.springframework.dao.PessimisticLockingFailureException("lock timeout")));

        assertEquals(503, response.getStatusCode().value());
        assertEquals("RESOURCE_BUSY", response.getBody().getErrorCode());
    }

    @Test
    void aDatabaseTimeoutIsNotMistakenForRedis() {
        var response = handler.handleGeneralException(new QueryTimeoutException("SQL timeout"));

        assertEquals(500, response.getStatusCode().value());
    }

    @Test
    void unknownUrlIs404NotAnInternalError() {
        var response = handler.handleGeneralException(new NoResourceFoundException(HttpMethod.GET, "/api/v1/flights/1/nope"));

        assertEquals(404, response.getStatusCode().value());
        assertEquals("NOT_FOUND", response.getBody().getErrorCode());
        assertEquals(1.0, errors("NOT_FOUND"));
        assertEquals(0.0, errors("INTERNAL_ERROR"));
    }

    @Test
    void wrongMethodAndMediaTypeAreClientErrors() {
        var method = handler.handleGeneralException(new HttpRequestMethodNotSupportedException("DELETE"));
        var media = handler.handleGeneralException(new HttpMediaTypeNotSupportedException("text/plain"));

        assertEquals(405, method.getStatusCode().value());
        assertEquals("METHOD_NOT_ALLOWED", method.getBody().getErrorCode());
        assertEquals(415, media.getStatusCode().value());
        assertEquals("UNSUPPORTED_MEDIA_TYPE", media.getBody().getErrorCode());
    }

    @Test
    void malformedPathVariableIs400() {
        var response = handler.handleTypeMismatch(
                new MethodArgumentTypeMismatchException("abc", Long.class, "id", null, null));

        assertEquals(400, response.getStatusCode().value());
        assertEquals("INVALID_INPUT", response.getBody().getErrorCode());
    }

    @Test
    void clientErrorResponsesDoNotEchoTheRequestedPath() {
        var response = handler.handleGeneralException(new NoResourceFoundException(HttpMethod.GET, "/secret/internal/path"));

        assertNull(response.getBody().getData());
        assertEquals("Resource not found", response.getBody().getMessage());
    }
}
