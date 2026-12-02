package com.influencer.kyc.core.application.port.out;

import java.time.Instant;
import java.util.UUID;

public interface HostedKycProviderPort {
    record Created(String sessionId, String url, Instant expiresAt) {}
    Created create(UUID reservationId);
}
