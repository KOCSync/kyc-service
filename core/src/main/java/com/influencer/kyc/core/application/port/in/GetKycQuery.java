package com.influencer.kyc.core.application.port.in;

import java.util.UUID;

/** Đọc trạng thái KYC tổng hợp cho facade koc-service. */
public interface GetKycQuery {

    KycStatusView getStatus(UUID kocId);
}