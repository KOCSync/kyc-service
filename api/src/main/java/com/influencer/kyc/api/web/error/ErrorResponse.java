package com.influencer.kyc.api.web.error;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * Body lỗi thống nhất — contract:
 * {timestamp, code, status, error, message[, errors]}.
 */
public record ErrorResponse(
        LocalDateTime timestamp,
        String code,
        int status,
        String error,
        String message,
        Map<String, String> errors) {

    public static ErrorResponse of(LocalDateTime timestamp, ErrorCode errorCode, String message) {
        return new ErrorResponse(timestamp, errorCode.getCode(), errorCode.getStatus().value(),
                errorCode.getError(), message, null);
    }

    public static ErrorResponse of(LocalDateTime timestamp, ErrorCode errorCode, String message,
                                   Map<String, String> errors) {
        return new ErrorResponse(timestamp, errorCode.getCode(), errorCode.getStatus().value(),
                errorCode.getError(), message, errors);
    }
}
