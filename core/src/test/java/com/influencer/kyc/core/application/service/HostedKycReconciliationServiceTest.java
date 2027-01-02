package com.influencer.kyc.core.application.service;

import com.influencer.kyc.core.application.port.out.HostedKycPort;
import com.influencer.kyc.core.application.port.out.HostedKycProviderPort;
import com.influencer.kyc.core.application.service.HostedKycReconciliationService.FailureReason;
import com.influencer.kyc.core.domain.exception.HostedKycUnavailableException;
import com.influencer.kyc.core.domain.util.DocumentHash;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HostedKycReconciliationServiceTest {
    private static final Instant NOW = Instant.parse("2027-01-02T20:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String HMAC = "synthetic-hmac-key-for-tests";
    private static final Duration STUCK = Duration.ofHours(24);

    private FakeSessions sessions;
    private FakeProvider provider;

    @BeforeEach
    void setUp() {
        sessions = new FakeSessions();
        provider = new FakeProvider();
    }

    private HostedKycReconciliationService service(String environment) {
        return new HostedKycReconciliationService(sessions, provider, environment, HMAC, CLOCK);
    }

    private String stuck(String status) {
        String sessionId = UUID.randomUUID().toString();
        sessions.rows.put(sessionId, new HostedKycPort.Session(UUID.randomUUID(), UUID.randomUUID(), "sandbox",
                sessionId, null, status, NOW.plusSeconds(3600)));
        return sessionId;
    }

    @Test
    void approvedRemoteUpdatesStuckSessionUsingSharedMapper() {
        String id = stuck("IN_REVIEW");
        provider.remote.put(id, " APPROVED ");
        var summary = service("sandbox").reconcile(STUCK, 50);
        assertThat(summary.scanned()).isEqualTo(1);
        assertThat(summary.updated()).isEqualTo(1);
        assertThat(summary.failures()).isEmpty();
        assertThat(sessions.updates).containsExactly(id + "|APPROVED|" + NOW + "|null");
        assertThat(sessions.reconciled).containsExactly(id);
        assertThat(sessions.lastStuckBefore).isEqualTo(NOW.minus(STUCK));
        assertThat(sessions.lastLimit).isEqualTo(50);
    }

    @Test
    void sameStatusIsUnchangedAndNotRewritten() {
        String id = stuck("IN_PROGRESS");
        provider.remote.put(id, "in progress");
        var summary = service("sandbox").reconcile(STUCK, 10);
        assertThat(summary.unchanged()).isEqualTo(1);
        assertThat(summary.updated()).isZero();
        assertThat(sessions.updates).isEmpty();
        assertThat(sessions.reconciled).containsExactly(id);
    }

    @Test
    void awaitingWebhookFromRecoveryGetsFinalDecision() {
        String id = stuck("AWAITING_WEBHOOK");
        provider.remote.put(id, "Declined");
        var summary = service("sandbox").reconcile(STUCK, 10);
        assertThat(summary.updated()).isEqualTo(1);
        assertThat(sessions.updates).containsExactly(id + "|DECLINED|" + NOW + "|null");
    }

    @Test
    void expiredRemoteMovesActiveLinkToExpired() {
        String id = stuck("NOT_STARTED");
        provider.remote.put(id, "Kyc  Expired");
        service("sandbox").reconcile(STUCK, 10);
        assertThat(sessions.updates).containsExactly(id + "|KYC_EXPIRED|" + NOW + "|null");
    }

    @ParameterizedTest
    @ValueSource(strings = {"Pending", "Approvedd", "", "   "})
    void unknownOrBlankRemoteStatusIsReportedAndNothingChanges(String raw) {
        String id = stuck("IN_REVIEW");
        provider.remote.put(id, raw);
        var summary = service("sandbox").reconcile(STUCK, 10);
        assertThat(summary.failures()).singleElement().satisfies(f -> {
            assertThat(f.sessionId()).isEqualTo(id);
            assertThat(f.localStatus()).isEqualTo("IN_REVIEW");
            assertThat(f.reason()).isEqualTo(FailureReason.UNKNOWN_STATUS);
        });
        assertThat(sessions.updates).isEmpty();
        assertThat(sessions.reconciled).containsExactly(id);
    }

    @Test
    void nullRemoteStatusIsUnknown() {
        String id = stuck("IN_REVIEW");
        provider.remote.put(id, null);
        assertThat(service("sandbox").reconcile(STUCK, 10).failures())
                .extracting(HostedKycReconciliationService.Failure::reason).containsExactly(FailureReason.UNKNOWN_STATUS);
    }

    @Test
    void providerFailureIsReportedAndOtherSessionsStillProcessed() {
        String broken = stuck("IN_REVIEW");
        String ok = stuck("IN_REVIEW");
        provider.failing.add(broken);
        provider.remote.put(ok, "Approved");
        var summary = service("sandbox").reconcile(STUCK, 10);
        assertThat(summary.scanned()).isEqualTo(2);
        assertThat(summary.updated()).isEqualTo(1);
        assertThat(summary.failures()).extracting(HostedKycReconciliationService.Failure::reason)
                .containsExactly(FailureReason.PROVIDER_UNAVAILABLE);
        assertThat(sessions.reconciled).containsExactlyInAnyOrder(broken, ok);
    }

    @Test
    void liveApprovalStoresDocumentHash() {
        String id = stuck("IN_REVIEW");
        provider.remote.put(id, "Approved");
        provider.documentNumber = "012345678901";
        service("live").reconcile(STUCK, 10);
        assertThat(sessions.updates).containsExactly(id + "|APPROVED|" + NOW + "|" + DocumentHash.of("012345678901", HMAC));
    }

    @Test
    void liveApprovalWithoutDocumentNumberIsNotApproved() {
        String id = stuck("IN_REVIEW");
        provider.remote.put(id, "Approved");
        provider.documentNumber = null;
        var summary = service("live").reconcile(STUCK, 10);
        assertThat(summary.failures()).extracting(HostedKycReconciliationService.Failure::reason)
                .containsExactly(FailureReason.MISSING_DOCUMENT_NUMBER);
        assertThat(sessions.updates).isEmpty();
    }

    @Test
    void liveDeclineDoesNotNeedDocumentNumber() {
        String id = stuck("IN_REVIEW");
        provider.remote.put(id, "Declined");
        provider.documentNumber = null;
        assertThat(service("live").reconcile(STUCK, 10).updated()).isEqualTo(1);
    }

    @Test
    void sessionMissingOnUpdateIsReported() {
        String id = stuck("IN_REVIEW");
        provider.remote.put(id, "Approved");
        sessions.updateResult = false;
        assertThat(service("sandbox").reconcile(STUCK, 10).failures())
                .extracting(HostedKycReconciliationService.Failure::reason).containsExactly(FailureReason.SESSION_NOT_FOUND);
    }

    @Test
    void databaseErrorOnOneSessionIsReportedAndRunContinues() {
        String broken = stuck("IN_REVIEW");
        String ok = stuck("IN_REVIEW");
        provider.remote.put(broken, "Approved");
        provider.remote.put(ok, "Declined");
        sessions.throwOnUpdateFor = broken;
        var summary = service("sandbox").reconcile(STUCK, 10);
        assertThat(summary.updated()).isEqualTo(1);
        assertThat(summary.failures()).extracting(HostedKycReconciliationService.Failure::reason)
                .containsExactly(FailureReason.INTERNAL_ERROR);
        assertThat(sessions.reconciled).containsExactlyInAnyOrder(broken, ok);
    }

    @Test
    void nothingStuckIsANoOp() {
        var summary = service("sandbox").reconcile(STUCK, 10);
        assertThat(summary.scanned()).isZero();
        assertThat(provider.calls).isZero();
    }

    @Test
    void batchSizeLimitsSessionsPerRun() {
        for (int i = 0; i < 5; i++) provider.remote.put(stuck("IN_REVIEW"), "In Review");
        var summary = service("sandbox").reconcile(STUCK, 3);
        assertThat(summary.scanned()).isEqualTo(3);
        assertThat(provider.calls).isEqualTo(3);
    }

    @Test
    void rerunWithinThresholdIsIdempotent() {
        String id = stuck("IN_REVIEW");
        provider.remote.put(id, "In Review");
        var service = service("sandbox");
        service.reconcile(STUCK, 10);
        var second = service.reconcile(STUCK, 10);
        assertThat(second.scanned()).isZero();
        assertThat(provider.calls).isEqualTo(1);
    }

    @Test
    void invalidArgumentsAreRejected() {
        var service = service("sandbox");
        assertThatThrownBy(() -> service.reconcile(Duration.ZERO, 10)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.reconcile(Duration.ofHours(-1), 10)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.reconcile(STUCK, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.reconcile(STUCK, 501)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HostedKycReconciliationService(sessions, provider, "prod", HMAC, CLOCK))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** Giả lập findStuck: bỏ phiên đã đối soát sau mốc kẹt (như SQL thật). */
    private static final class FakeSessions implements HostedKycPort {
        final Map<String, Session> rows = new LinkedHashMap<>();
        final Map<String, Instant> reconciledAt = new HashMap<>();
        final List<String> updates = new ArrayList<>();
        final List<String> reconciled = new ArrayList<>();
        boolean updateResult = true;
        String throwOnUpdateFor;
        Instant lastStuckBefore;
        int lastLimit;

        @Override public List<Session> findStuck(String environment, Instant stuckBefore, int limit) {
            lastStuckBefore = stuckBefore;
            lastLimit = limit;
            return rows.values().stream()
                    .filter(s -> reconciledAt.get(s.sessionId()) == null || reconciledAt.get(s.sessionId()).isBefore(stuckBefore))
                    .limit(limit).toList();
        }
        @Override public void markReconciled(String sessionId, String environment, Instant at) {
            reconciled.add(sessionId);
            reconciledAt.put(sessionId, at);
        }
        @Override public boolean update(String sessionId, String environment, String status, Instant eventTime, String documentHash) {
            if (sessionId.equals(throwOnUpdateFor)) throw new IllegalStateException("db down (test)");
            updates.add(sessionId + "|" + status + "|" + eventTime + "|" + documentHash);
            return updateResult;
        }
        @Override public Optional<Session> find(UUID kocId, String environment) { throw new UnsupportedOperationException(); }
        @Override public boolean reserve(UUID kocId, UUID reservationId, String environment, Instant now) { throw new UnsupportedOperationException(); }
        @Override public boolean renew(UUID kocId, UUID p, UUID r, String environment, Instant now) { throw new UnsupportedOperationException(); }
        @Override public boolean claimRecovery(UUID reservationId, String environment, Instant now) { throw new UnsupportedOperationException(); }
        @Override public void attach(UUID reservationId, String sessionId, String url, Instant expiresAt) { throw new UnsupportedOperationException(); }
        @Override public void attachRecovered(UUID reservationId, HostedKycProviderPort.Created recovered) { throw new UnsupportedOperationException(); }
    }

    private static final class FakeProvider implements HostedKycProviderPort {
        final Map<String, String> remote = new HashMap<>();
        final List<String> failing = new ArrayList<>();
        String documentNumber;
        int calls;

        @Override public RemoteDecision fetchDecision(String sessionId, UUID reservationId) {
            calls++;
            if (failing.contains(sessionId)) throw new HostedKycUnavailableException();
            return new RemoteDecision(sessionId, remote.get(sessionId), documentNumber);
        }
        @Override public Created create(UUID reservationId) { throw new UnsupportedOperationException(); }
        @Override public Created recover(UUID reservationId) { throw new UnsupportedOperationException(); }
    }
}
