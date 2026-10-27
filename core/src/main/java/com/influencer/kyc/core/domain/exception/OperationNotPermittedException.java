package com.influencer.kyc.core.domain.exception;

/** Thao tac bi tu choi vi thieu quyen / khong dung chu so huu (KOC_002, HTTP 403). */
public class OperationNotPermittedException extends DomainException {

    public OperationNotPermittedException(String message) {
        super(message);
    }
}
