package com.thanh.backend.common.exception;

import com.thanh.backend.common.response.ApiResponse;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.validation.FieldError;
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

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleGeneralException(Exception ex) {
        log.error("Unhandled exception occurred: ", ex);

        ErrorCode errorCode = ErrorCode.INTERNAL_ERROR;
        count(errorCode.name());
        ApiResponse<Void> response = ApiResponse.error(errorCode.name(), errorCode.getMessage());
        return ResponseEntity
                .status(errorCode.getHttpStatus())
                .body(response);
    }
}
