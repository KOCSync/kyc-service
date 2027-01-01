package com.influencer.kyc.core.application.service;

import com.influencer.kyc.core.application.port.out.HostedKycPort;
import com.influencer.kyc.core.application.port.out.HostedKycProviderPort;
import com.influencer.kyc.core.domain.exception.KycSessionExpiredException;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

public class HostedKycService {
    private final HostedKycPort sessions;
    private final HostedKycProviderPort provider;
    private final String environment;
    private final Clock clock;
    private final boolean allowSandboxApproval;

    public HostedKycService(HostedKycPort sessions, HostedKycProviderPort provider,
                            String environment, Clock clock) {
        this(sessions, provider, environment, clock, false);
    }

    public HostedKycService(HostedKycPort sessions, HostedKycProviderPort provider,
                            String environment, Clock clock, boolean allowSandboxApproval) {
        if (!"sandbox".equals(environment) && !"live".equals(environment)) {
            throw new IllegalArgumentException("Invalid KYC environment");
        }
        this.sessions = sessions;
        this.provider = provider;
        this.environment = environment;
        this.clock = clock;
        this.allowSandboxApproval = allowSandboxApproval;
    }

    public Optional<HostedKycPort.Session> get(UUID kocId) {
        return sessions.find(kocId, environment);
    }

    /** Demo eligibility is reversible; persisted provider status and environment stay untouched. */
    public String effectiveStatus(HostedKycPort.Session session) {
        if (allowSandboxApproval && "sandbox".equals(session.environment())
                && session.sessionId() != null && "APPROVED".equals(session.status())) {
            return "APPROVED";
        }
        return session.effectiveStatus();
    }

    public HostedKycPort.Session start(UUID kocId) {
        var existing = get(kocId);
        if (existing.isPresent() && existing.get().sessionId() == null) {
            var pending = existing.get();
            if (sessions.claimRecovery(pending.reservationId(), environment, clock.instant())) {
                // Reconcile and, only after a successful empty lookup, retry the SAME vendor_data.
                // Never rotate/delete an ambiguous reservation or grant an approval here.
                var recovered = provider.recover(pending.reservationId());
                sessions.attachRecovered(pending.reservationId(), recovered);
                return get(kocId).orElseThrow();
            }
            return get(kocId).orElseThrow();
        }
        if (existing.isPresent() && !existing.get().canRenew(clock.instant())) {
            return requireReady(existing.get());
        }
        UUID reservation = UUID.randomUUID();
        boolean reserved = existing.isPresent()
                ? sessions.renew(kocId, existing.get().reservationId(), reservation, environment, clock.instant())
                : sessions.reserve(kocId, reservation, environment, clock.instant());
        if (reserved) {
            // Keep the reservation if the provider response is lost, preventing duplicate sessions.
            var created = provider.create(reservation);
            sessions.attach(reservation, created.sessionId(), created.url(), created.expiresAt());
        }
        return requireReady(get(kocId).orElseThrow());
    }

    private HostedKycPort.Session requireReady(HostedKycPort.Session session) {
        if (session.sessionId() == null) {
            return session;
        }
        if (session.canRenew(clock.instant())) {
            throw new KycSessionExpiredException("Phiên KYC đã hết hạn. Vui lòng liên hệ hỗ trợ.");
        }
        return session;
    }
}
