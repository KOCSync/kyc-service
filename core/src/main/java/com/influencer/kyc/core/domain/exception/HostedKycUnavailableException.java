package com.influencer.kyc.core.domain.exception;

/** Contains only a fixed, safe message; never keep the provider response/cause. */
public class HostedKycUnavailableException extends IllegalStateException {
    public HostedKycUnavailableException() {
        super("Chưa kết nối được phiên xác minh với Didit. Vui lòng thử khôi phục lại sau ít phút.");
    }
}
