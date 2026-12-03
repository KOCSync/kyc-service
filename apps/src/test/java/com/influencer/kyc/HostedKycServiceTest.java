package com.influencer.kyc;

import com.influencer.kyc.core.application.port.out.HostedKycPort;
import com.influencer.kyc.core.application.port.out.HostedKycProviderPort;
import com.influencer.kyc.core.application.service.HostedKycService;
import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class HostedKycServiceTest {
    private final UUID kocId = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-12-02T01:00:00Z");
    private final HostedKycPort sessions = mock(HostedKycPort.class);
    private final HostedKycProviderPort provider = mock(HostedKycProviderPort.class);
    private final HostedKycService service = new HostedKycService(sessions, provider, "sandbox",
            Clock.fixed(now, ZoneOffset.UTC));

    @Test
    void demoApprovalIsOptInAndPreservesProviderEvidence() {
        var approved = new HostedKycPort.Session(kocId, UUID.randomUUID(), "sandbox",
                "session", null, "APPROVED", now);
        var demo = new HostedKycService(sessions, provider, "sandbox", Clock.fixed(now, ZoneOffset.UTC), true);
        assertThat(service.effectiveStatus(approved)).isEqualTo("SANDBOX_APPROVED");
        assertThat(demo.effectiveStatus(approved)).isEqualTo("APPROVED");
        assertThat(approved.environment()).isEqualTo("sandbox");
        assertThat(approved.effectiveStatus()).isEqualTo("SANDBOX_APPROVED");
        verifyNoInteractions(sessions, provider);
    }

    @Test
    void demoCannotApprovePendingFailedOrUnboundSessions() {
        var demo = new HostedKycService(sessions, provider, "sandbox", Clock.fixed(now, ZoneOffset.UTC), true);
        for (String status : new String[]{"NOT_STARTED", "CREATING", "IN_PROGRESS", "AWAITING_WEBHOOK",
                "IN_REVIEW", "DECLINED", "EXPIRED", "ABANDONED"}) {
            var session = new HostedKycPort.Session(kocId, UUID.randomUUID(), "sandbox",
                    "session", null, status, now);
            assertThat(demo.effectiveStatus(session)).isEqualTo("SANDBOX_" + status);
        }
        var unbound = new HostedKycPort.Session(kocId, UUID.randomUUID(), "sandbox", null, null, "APPROVED", now);
        assertThat(demo.effectiveStatus(unbound)).isEqualTo("SANDBOX_APPROVED");
    }

    @Test
    void demoDoesNotChangeLiveDecisions() {
        var demo = new HostedKycService(sessions, provider, "live", Clock.fixed(now, ZoneOffset.UTC), true);
        for (String status : new String[]{"APPROVED", "DECLINED", "IN_PROGRESS"}) {
            var session = new HostedKycPort.Session(kocId, UUID.randomUUID(), "live", "session", null, status, now);
            assertThat(demo.effectiveStatus(session)).isEqualTo(status);
        }
    }

    @Test
    void repeatedRequestReusesTheSameSessionWithoutCallingProvider() {
        var existing = new HostedKycPort.Session(kocId, UUID.randomUUID(), "sandbox",
                "session", "https://verify.didit.me/session/test", "IN_PROGRESS", now.plusSeconds(60));
        when(sessions.find(kocId, "sandbox")).thenReturn(Optional.of(existing));
        assertThat(service.start(kocId)).isSameAs(existing);
        verifyNoInteractions(provider);
    }

    @Test
    void lostProviderResponseKeepsReservationAndDoesNotAttachAnApproval() {
        when(sessions.find(kocId, "sandbox")).thenReturn(Optional.empty());
        when(sessions.reserve(eq(kocId), any(), eq("sandbox"), eq(now))).thenReturn(true);
        when(provider.create(any())).thenThrow(new IllegalStateException("timeout"));
        assertThatThrownBy(() -> service.start(kocId)).isInstanceOf(IllegalStateException.class);
        verify(sessions, never()).attach(any(), any(), any(), any());
    }

    @Test
    void concurrentStartCannotCreateASecondRemoteSession() {
        var creating = new HostedKycPort.Session(kocId, UUID.randomUUID(), "sandbox",
                null, null, "CREATING", null);
        when(sessions.find(kocId, "sandbox")).thenReturn(Optional.empty(), Optional.of(creating));
        assertThat(service.start(kocId)).isSameAs(creating);
        verifyNoInteractions(provider);
    }

    @Test
    void approvedResultSurvivesAnExpiredResumeLink() {
        var approved = new HostedKycPort.Session(kocId, UUID.randomUUID(), "sandbox",
                "session", null, "APPROVED", now.minusSeconds(86400));
        when(sessions.find(kocId, "sandbox")).thenReturn(Optional.of(approved));
        assertThat(service.start(kocId)).isSameAs(approved);
        assertThat(approved.effectiveStatus()).isEqualTo("SANDBOX_APPROVED");
        verifyNoInteractions(provider);
        verify(sessions, never()).renew(any(), any(), any(), any(), any());
    }

    @Test
    void expiredUnfinishedSessionCreatesOneReplacementForTheSameKoc() {
        var expired = new HostedKycPort.Session(kocId, UUID.randomUUID(), "sandbox",
                "old", "https://verify.didit.me/session/old", "IN_PROGRESS", now.minusSeconds(1));
        var replacement = new HostedKycPort.Session(kocId, UUID.randomUUID(), "sandbox",
                "new", "https://verify.didit.me/session/new", "NOT_STARTED", now.plusSeconds(2419200));
        when(sessions.find(kocId, "sandbox")).thenReturn(Optional.of(expired), Optional.of(replacement));
        when(sessions.renew(eq(kocId), eq(expired.reservationId()), any(), eq("sandbox"), eq(now)))
                .thenReturn(true);
        when(provider.create(any())).thenReturn(new HostedKycProviderPort.Created(
                replacement.sessionId(), replacement.url(), replacement.expiresAt()));
        assertThat(service.start(kocId)).isSameAs(replacement);
        verify(provider, times(1)).create(any());
        verify(sessions).attach(any(), eq("new"), eq(replacement.url()), eq(replacement.expiresAt()));
    }

    @Test
    void losingConcurrentRenewalDoesNotCallProvider() {
        var expired = new HostedKycPort.Session(kocId, UUID.randomUUID(), "sandbox",
                "old", null, "EXPIRED", now);
        var creating = new HostedKycPort.Session(kocId, UUID.randomUUID(), "sandbox",
                null, null, "CREATING", null);
        when(sessions.find(kocId, "sandbox")).thenReturn(Optional.of(expired), Optional.of(creating));
        assertThat(service.start(kocId)).isSameAs(creating);
        verifyNoInteractions(provider);
    }

    @Test
    void expiredLinkDoesNotReplaceAResultAwaitingReview() {
        var review = new HostedKycPort.Session(kocId, UUID.randomUUID(), "sandbox",
                "session", null, "IN_REVIEW", now.minusSeconds(1));
        when(sessions.find(kocId, "sandbox")).thenReturn(Optional.of(review));
        assertThat(service.start(kocId)).isSameAs(review);
        verifyNoInteractions(provider);
    }

    @Test
    void renewalPolicyDoesNotResetDeclinedOrAmbiguousCreation() {
        for (String status : new String[]{"DECLINED", "CREATING", "APPROVED", "IN_REVIEW"}) {
            assertThat(new HostedKycPort.Session(kocId, UUID.randomUUID(), "live",
                    "session", null, status, now.minusSeconds(1)).canRenew(now)).isFalse();
        }
        for (String status : new String[]{"EXPIRED", "ABANDONED", "KYC_EXPIRED", "NOT_STARTED"}) {
            assertThat(new HostedKycPort.Session(kocId, UUID.randomUUID(), "live",
                    "session", null, status, now).canRenew(now)).isTrue();
        }
    }

    @Test
    void pendingCreationBeforeCooldownReturnsStatusWithoutCallingProvider() {
        var pending = new HostedKycPort.Session(kocId, UUID.randomUUID(), "sandbox", null, null, "CREATING", null);
        when(sessions.find(kocId, "sandbox")).thenReturn(Optional.of(pending));
        assertThat(service.start(kocId)).isSameAs(pending);
        verifyNoInteractions(provider);
        verify(sessions, never()).reserve(any(), any(), any(), any());
    }

    @Test
    void oldCreationRecoversUsingOriginalReservationInsteadOfResettingIt() {
        UUID reservation = UUID.randomUUID();
        var pending = new HostedKycPort.Session(kocId, reservation, "sandbox", null, null, "CREATING", null);
        var recovered = new HostedKycProviderPort.Created("found", "https://verify.didit.me/session/test", now.plusSeconds(600));
        var ready = new HostedKycPort.Session(kocId, reservation, "sandbox", recovered.sessionId(), recovered.url(), recovered.status(), recovered.expiresAt());
        when(sessions.find(kocId, "sandbox")).thenReturn(Optional.of(pending), Optional.of(ready));
        when(sessions.claimRecovery(reservation, "sandbox", now)).thenReturn(true);
        when(provider.recover(reservation)).thenReturn(recovered);
        assertThat(service.start(kocId)).isSameAs(ready);
        verify(provider).recover(reservation);
        verify(provider, never()).create(any());
        verify(sessions).attachRecovered(reservation, recovered);
        verify(sessions, never()).reserve(any(), any(), any(), any());
        verify(sessions, never()).renew(any(), any(), any(), any(), any());
    }

    @Test
    void failedRecoveryPreservesReservationForAnotherAttempt() {
        UUID reservation = UUID.randomUUID();
        var pending = new HostedKycPort.Session(kocId, reservation, "sandbox", null, null, "CREATING", null);
        when(sessions.find(kocId, "sandbox")).thenReturn(Optional.of(pending));
        when(sessions.claimRecovery(reservation, "sandbox", now)).thenReturn(true);
        when(provider.recover(reservation)).thenThrow(new com.influencer.kyc.core.domain.exception.HostedKycUnavailableException());
        assertThatThrownBy(() -> service.start(kocId)).isInstanceOf(com.influencer.kyc.core.domain.exception.HostedKycUnavailableException.class);
        verify(sessions, never()).attachRecovered(any(), any());
        verify(sessions, never()).reserve(any(), any(), any(), any());
    }
}
