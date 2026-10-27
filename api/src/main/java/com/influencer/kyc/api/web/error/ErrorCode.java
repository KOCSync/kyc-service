package com.influencer.kyc.api.web.error;

import org.springframework.http.HttpStatus;

/**
 * Mã lỗi HTTP của kyc-service — KYC_001: phiên đã terminal → 409.
 */
public enum ErrorCode {

    KOC_002("KOC_002", HttpStatus.FORBIDDEN, "Forbidden"),
    KYC_001("KYC_001", HttpStatus.CONFLICT, "Conflict"),
    REQ_001("REQ_001", HttpStatus.BAD_REQUEST, "Bad Request"),
    REQ_002("REQ_002", HttpStatus.BAD_REQUEST, "Bad Request"),
    REQ_003("REQ_003", HttpStatus.BAD_REQUEST, "Bad Request"),
    SYS_001("SYS_001", HttpStatus.INTERNAL_SERVER_ERROR, "Internal Server Error");

    private final String code;
    private final HttpStatus status;
    private final String error;

    ErrorCode(String code, HttpStatus status, String error) {
        this.code = code;
        this.status = status;
        this.error = error;
    }

    public String getCode() {
        return code;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getError() {
        return error;
    }
}
