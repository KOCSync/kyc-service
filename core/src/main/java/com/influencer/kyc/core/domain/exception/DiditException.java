package com.influencer.kyc.core.domain.exception;

/**
 * Lỗi gọi Didit API (network / 4xx / 5xx) — adapter ném,
 * kèm HTTP status để api layer quyết định map lỗi.
 */
public class DiditException extends DomainException {

    private final Integer httpStatus;

    public DiditException(String message, Integer httpStatus) {
        super(message);
        this.httpStatus = httpStatus;
    }

    public DiditException(String message) {
        this(message, null);
    }

    public Integer getHttpStatus() {
        return httpStatus;
    }
}
