package com.influencer.kyc.core.domain.exception;

/**
 * Base exception của domain — core không phụ thuộc Spring,
 * api layer tự map sang HTTP status + mã lỗi (ErrorCode).
 */
public class DomainException extends RuntimeException {

    public DomainException(String message) {
        super(message);
    }
}
