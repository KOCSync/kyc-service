package com.influencer.kyc.core.application.port.out;

import java.time.Instant;
import java.util.UUID;

public interface HostedKycProviderPort {
    record Created(String sessionId, String url, Instant expiresAt, String status) {
        public Created(String sessionId, String url, Instant expiresAt) {
            this(sessionId, url, expiresAt, "NOT_STARTED");
        }
    }
    Created create(UUID reservationId);
    Created recover(UUID reservationId);
}
