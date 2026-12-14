package com.thanh.backend.common.exception;

import com.thanh.backend.common.response.ApiResponse;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.validation.FieldError;
import org.springframework.web.ErrorResponse;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@Slf4j
@RestControllerAdvice
@RequiredArgsConstructor
public class GlobalExceptionHandler {

    private final MeterRegistry meters;

    /** Per-code error counter; the tag set is bounded by {@link ErrorCode} plus the fixed codes below. */
    private void count(String code) {
        meters.counter("app.errors", "code", code).increment();
    }

    @ExceptionHandler(AppException.class)
    public ResponseEntity<ApiResponse<Void>> handleAppException(AppException ex) {
        ErrorCode errorCode = ex.getErrorCode();
        count(errorCode.name());
        ApiResponse<Void> response = ApiResponse.error(errorCode.name(), errorCode.getMessage());
        return ResponseEntity
                .status(errorCode.getHttpStatus())
                .body(response);
    }

    /**
     * Spring Security throw BadCredentialsException khi AuthenticationManager
     * xác thực thất bại (sai email hoặc password).
     * Phải bắt riêng — không để rơi vào handler Exception chung (500).
     */
    @ExceptionHandler(BadCredentialsException.class)
    public ResponseEntity<ApiResponse<Void>> handleBadCredentials(BadCredentialsException ex) {
        ErrorCode errorCode = ErrorCode.INVALID_CREDENTIALS;
        count(errorCode.name());
        ApiResponse<Void> response = ApiResponse.error(errorCode.name(), errorCode.getMessage());
        return ResponseEntity
                .status(errorCode.getHttpStatus())
                .body(response);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidationException(MethodArgumentNotValidException ex) {
        count("INVALID_INPUT");
        FieldError fieldError = ex.getBindingResult().getFieldError();
        String errorMessage = fieldError != null ? fieldError.getDefaultMessage() : "Invalid input data";

        ApiResponse<Void> response = ApiResponse.error("INVALID_INPUT", errorMessage);
        return ResponseEntity
                .status(HttpStatus.BAD_REQUEST)
                .body(response);
    }

    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleHttpMessageNotReadable(org.springframework.http.converter.HttpMessageNotReadableException ex) {
        count("INVALID_INPUT");
        log.error("JSON parse or payload read error: ", ex);
        ApiResponse<Void> response = ApiResponse.error("INVALID_INPUT", "Invalid request body format, date, or enum value");
        return ResponseEntity
                .status(HttpStatus.BAD_REQUEST)
                .body(response);
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleDataIntegrityViolation(DataIntegrityViolationException ex) {
        log.error("Data integrity violation occurred: ", ex);

        ErrorCode errorCode = ErrorCode.DATA_INTEGRITY_VIOLATION;
        count(errorCode.name());
        ApiResponse<Void> response = ApiResponse.error(errorCode.name(), errorCode.getMessage());
        return ResponseEntity
                .status(errorCode.getHttpStatus())
                .body(response);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        count("INVALID_INPUT");
        return ResponseEntity.badRequest().body(ApiResponse.error("INVALID_INPUT", "Invalid request parameter"));
    }

    /**
     * Catch-all. Three cases, in order: Redis unreachable (503, retry shortly), a framework client error such as an
     * unknown URL or wrong method (its own 4xx status, not a stack trace and a 500), anything else (500).
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleGeneralException(Exception ex) {
        if (RedisOutage.isOutage(ex)) {
            RedisOutage.logThrottled(log, "request handling", ex);
            return serviceUnavailable();
        }

        if (isLockTimeout(ex)) {
            // A row lock held by another transaction was not released within lock_timeout. Transient and safe to
            // retry: the whole request rolled back. For the payOS webhook a non-2xx makes the provider resend.
            log.warn("Row lock wait timed out, answering 503: {}", ex.getClass().getSimpleName());
            ErrorCode busy = ErrorCode.RESOURCE_BUSY;
            count(busy.name());
            return ResponseEntity.status(busy.getHttpStatus()).header(HttpHeaders.RETRY_AFTER, "2")
                    .body(ApiResponse.error(busy.name(), busy.getMessage()));
        }

        if (ex instanceof ErrorResponse framework && framework.getStatusCode().is4xxClientError()) {
            HttpStatusCode status = framework.getStatusCode();
            String code = clientErrorCode(status);
            count(code);
            return ResponseEntity.status(status).body(ApiResponse.error(code, clientErrorMessage(status)));
        }

        log.error("Unhandled exception occurred: ", ex);

        ErrorCode errorCode = ErrorCode.INTERNAL_ERROR;
        count(errorCode.name());
        ApiResponse<Void> response = ApiResponse.error(errorCode.name(), errorCode.getMessage());
        return ResponseEntity
                .status(errorCode.getHttpStatus())
                .body(response);
    }

    private static boolean isLockTimeout(Throwable error) {
        Throwable current = error;
        for (int depth = 0; current != null && depth < 10; depth++) {
            if (current instanceof org.springframework.dao.PessimisticLockingFailureException
                    || current instanceof jakarta.persistence.PessimisticLockException
                    || current instanceof jakarta.persistence.LockTimeoutException) {
                return true;
            }
            if (current.getCause() == current) {
                return false;
            }
            current = current.getCause();
        }
        return false;
    }

    private ResponseEntity<ApiResponse<Void>> serviceUnavailable() {
        ErrorCode errorCode = ErrorCode.SERVICE_UNAVAILABLE;
        count(errorCode.name());
        return ResponseEntity.status(errorCode.getHttpStatus())
                .header(HttpHeaders.RETRY_AFTER, "5")
                .body(ApiResponse.error(errorCode.name(), errorCode.getMessage()));
    }

    // The tag set stays small and fixed: never the path or the exception message.
    private static String clientErrorCode(HttpStatusCode status) {
        return switch (status.value()) {
            case 400 -> "INVALID_INPUT";
            case 404 -> "NOT_FOUND";
            case 405 -> "METHOD_NOT_ALLOWED";
            case 406 -> "NOT_ACCEPTABLE";
            case 415 -> "UNSUPPORTED_MEDIA_TYPE";
            default -> "CLIENT_ERROR";
        };
    }

    private static String clientErrorMessage(HttpStatusCode status) {
        return switch (status.value()) {
            case 400 -> "Invalid request";
            case 404 -> "Resource not found";
            case 405 -> "HTTP method not supported for this resource";
            case 406 -> "Requested response format is not supported";
            case 415 -> "Request content type is not supported";
            default -> "Request could not be processed";
        };
    }
}
