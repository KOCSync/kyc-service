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
        assertThatThrownBy(() -> service.start(kocId)).isInstanceOf(IllegalStateException.class);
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
        assertThatThrownBy(() -> service.start(kocId)).isInstanceOf(IllegalStateException.class);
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
}
