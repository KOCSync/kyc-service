package com.influencer.kyc.api.web.error;

import com.influencer.kyc.core.domain.exception.DiditException;
import com.influencer.kyc.core.domain.exception.HostedKycUnavailableException;
import com.influencer.kyc.core.domain.exception.KycAlreadyCompletedException;
import com.influencer.kyc.core.domain.exception.KycSessionExpiredException;
import com.influencer.kyc.core.domain.exception.OperationNotPermittedException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Ánh xạ exception -> body lỗi thống nhất:
 * {timestamp, code, status, error, message[, errors]} + enum ErrorCode.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private static final Map<Class<?>, ErrorCode> STATUS_BY_EXCEPTION = new LinkedHashMap<>();

    static {
        STATUS_BY_EXCEPTION.put(OperationNotPermittedException.class, ErrorCode.KOC_002);
        STATUS_BY_EXCEPTION.put(KycAlreadyCompletedException.class, ErrorCode.KYC_001);
        STATUS_BY_EXCEPTION.put(KycSessionExpiredException.class, ErrorCode.KYC_001);
        STATUS_BY_EXCEPTION.put(DiditException.class, ErrorCode.SYS_001);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleValidation(MethodArgumentNotValidException ex) {
        Map<String, String> errors = new LinkedHashMap<>();
        for (FieldError fieldError : ex.getBindingResult().getFieldErrors()) {
            errors.putIfAbsent(fieldError.getField(), fieldError.getDefaultMessage());
        }
        return build(ErrorCode.REQ_001, "Validation failed", errors);
    }

    @ExceptionHandler({HttpMessageNotReadableException.class,
            MissingServletRequestParameterException.class,
            MissingServletRequestPartException.class,
            MissingRequestHeaderException.class,
            MultipartException.class,
            MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ErrorResponse> handleMalformed(Exception ex, HttpServletRequest request) {
        return build(ErrorCode.REQ_002, "Malformed request: " + request.getRequestURI(), null);
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ErrorResponse> handleAccessDenied(AccessDeniedException ex) {
        return build(ErrorCode.KOC_002, "Access Denied", null);
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ErrorResponse> handleHttpStatus(ResponseStatusException ex) {
        String message = ex.getReason() == null ? "Request could not be processed" : ex.getReason();
        return httpStatus(ex.getStatusCode(), message);
    }

    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    public ResponseEntity<ErrorResponse> handleNotFound(Exception ex, HttpServletRequest request) {
        return httpStatus(HttpStatus.NOT_FOUND, "No endpoint: " + request.getRequestURI());
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ErrorResponse> handleMethodNotAllowed(HttpRequestMethodNotSupportedException ex) {
        var response = httpStatus(HttpStatus.METHOD_NOT_ALLOWED, "Method " + ex.getMethod() + " not supported");
        if (ex.getSupportedHttpMethods() == null) return response;
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .allow(ex.getSupportedHttpMethods().toArray(HttpMethod[]::new)).body(response.getBody());
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ErrorResponse> handleMediaType(HttpMediaTypeNotSupportedException ex) {
        return httpStatus(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported content type");
    }

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ErrorResponse> handleApi(ApiException ex) {
        return build(ex.getErrorCode(), ex.getMessage(), null);
    }

    @ExceptionHandler(HostedKycUnavailableException.class)
    public ResponseEntity<ErrorResponse> handleHostedUnavailable(HostedKycUnavailableException ex) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(new ErrorResponse(
                LocalDateTime.now(), "KYC_HTTP_502", 502, "Bad Gateway", ex.getMessage(), null));
    }

    @ExceptionHandler(Throwable.class)
    public ResponseEntity<ErrorResponse> handleAny(Throwable ex, HttpServletRequest request) {
        ErrorCode errorCode = STATUS_BY_EXCEPTION.entrySet().stream()
                .filter(entry -> entry.getKey().isAssignableFrom(ex.getClass()))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(null);

        if (errorCode != null) {
            return build(errorCode, ex.getMessage(), null);
        }

        // Lỗi không xác định: log chi tiết, trả SYS_001 + message generic.
        log.error("Unhandled exception on {} {}", request.getMethod(), request.getRequestURI(), ex);
        return build(ErrorCode.SYS_001, "Internal server error", null);
    }

    /** Cùng format với {@link #handleHttpStatus}: code = KYC_HTTP_{status}. */
    private static ResponseEntity<ErrorResponse> httpStatus(HttpStatusCode code, String message) {
        int status = code.value();
        return ResponseEntity.status(code).body(new ErrorResponse(
                LocalDateTime.now(), "KYC_HTTP_" + status, status,
                HttpStatus.valueOf(status).getReasonPhrase(), message, null));
    }

    private ResponseEntity<ErrorResponse> build(ErrorCode errorCode, String message,
                                                Map<String, String> errors) {
        ErrorResponse body = errors == null
                ? ErrorResponse.of(LocalDateTime.now(), errorCode, message)
                : ErrorResponse.of(LocalDateTime.now(), errorCode, message, errors);
        return ResponseEntity.status(HttpStatus.valueOf(errorCode.getStatus().value())).body(body);
    }
}
