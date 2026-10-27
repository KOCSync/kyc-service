package com.influencer.kyc.api.web.error;

/**
 * Exception mang mã lỗi HTTP — GlobalExceptionHandler tự ghi message vào response.
 */
public class ApiException extends RuntimeException {

    private final ErrorCode errorCode;

    public ApiException(ErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }
}
