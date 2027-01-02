package com.influencer.kyc.core.application.service;

import com.influencer.kyc.core.application.port.out.DiditGatewayPort;
import com.influencer.kyc.core.application.port.out.KycAuditLogPort;
import com.influencer.kyc.core.application.port.out.KycSessionRepositoryPort;
import com.influencer.kyc.core.application.port.out.TaxIdHashPort;
import com.influencer.kyc.core.domain.exception.DiditException;
import com.influencer.kyc.core.domain.exception.KycAlreadyCompletedException;
import com.influencer.kyc.core.domain.model.KycAuditEventType;
import com.influencer.kyc.core.domain.model.KycAuditLog;
import com.influencer.kyc.core.domain.model.KycStatus;
import com.influencer.kyc.core.domain.model.KycVerification;
import com.influencer.kyc.core.domain.util.DocumentHash;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Verify đồng bộ standalone: 2 call Didit → gộp snapshot → applyDecision + hash CCCD. */
class KycSessionServiceVerifyTest {

    private static final Instant NOW = Instant.parse("2026-10-01T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final UUID KOC_ID = UUID.randomUUID();
    private static final UUID ACTOR_ID = UUID.randomUUID();
    private static final String HMAC_KEY = "test-hmac-key";
    private static final byte[] IMG = {1, 2, 3};

    private FakeSessionRepo sessions;
    private FakeAudit audit;
    private FakeDidit didit;
    private FakeTaxIdHash taxIdHash;
    private KycVerification verification;
    private KycSessionService service;

    @BeforeEach
    void setUp() {
        sessions = new FakeSessionRepo();
        audit = new FakeAudit();
        didit = new FakeDidit();
        taxIdHash = new FakeTaxIdHash();

        verification = KycVerification.restore(UUID.randomUUID(), KOC_ID, "ses-1",
                KycStatus.IN_PROGRESS, null, null, null, null, null, null, NOW, NOW);
        sessions.verification = verification;

        service = new KycSessionService(sessions, audit, didit, taxIdHash, CLOCK, HMAC_KEY);
    }

    private void verify() {
        service.verify(KOC_ID, ACTOR_ID, IMG, IMG, IMG);
    }

    // --- gộp kết quả 2 standalone call ---

    @Test
    void failedLivenessDeclinesKycBeforeFaceMatch() {
        didit.livenessStatus = "Declined";
        verify();
        assertThat(verification.getStatus()).isEqualTo(KycStatus.DECLINED);
        assertThat(didit.faceCalls).isZero();
        assertThat(verification.getDecisionSummary()).contains("passive_liveness");
    }

    @Test
    void unknownLivenessDoesNotApproveKyc() {
        didit.livenessStatus = "In Review";
        assertThatThrownBy(this::verify).isInstanceOf(DiditException.class);
        assertThat(verification.getStatus()).isNotEqualTo(KycStatus.APPROVED);
    }

    @Test
    void bothApproved_appliesApproved_auditsTransition_savesHash() {
        verify();

        assertThat(verification.getStatus()).isEqualTo(KycStatus.APPROVED);
        assertThat(verification.getDecisionSummary())
                .contains("id_verifications", "face_matches")
                .doesNotContain("liveness_checks", "ip_analyses");
        assertThat(didit.faceCalls).isEqualTo(1);
        assertThat(verification.getDocumentHash())
                .isEqualTo(DocumentHash.of("012345678901", HMAC_KEY));
        assertThat(verification.getFaceReference())
                .isEqualTo(didit.portrait); // luu portrait base64 cho face-check/payment sau

        assertThat(audit.logs).hasSize(1);
        assertThat(audit.logs.get(0).getEventType()).isEqualTo(KycAuditEventType.STATUS_SYNCED);
        assertThat(audit.logs.get(0).getStatusFrom()).isEqualTo("IN_PROGRESS");
        assertThat(audit.logs.get(0).getStatusTo()).isEqualTo("APPROVED");
        assertThat(audit.logs.get(0).getActorId()).isEqualTo(ACTOR_ID);
    }

    @Test
    void idVerificationDeclined_skipsFaceMatch_declined() {
        didit.idvStatus = "Declined";

        verify();

        assertThat(didit.faceCalls).isZero(); // CCCD chưa đạt -> không tốn credit face-match
        assertThat(verification.getStatus()).isEqualTo(KycStatus.DECLINED);
        assertThat(verification.getDecisionSummary()).contains("\"face_matches\":[]");
    }

    @Test
    void faceMatchDeclined_declined() {
        didit.faceStatus = "Declined";
        didit.faceScore = 12.0;

        verify();

        assertThat(verification.getStatus()).isEqualTo(KycStatus.DECLINED);
        assertThat(verification.getDecisionSummary()).contains("\"score\":12");
    }

    @Test
    void portraitMissing_fallsBackToSentImage_faceMatchRuns() {
        didit.portrait = null; // sandbox mock khong tra portrait -> ref = anh CCCD gui len

        verify();

        assertThat(didit.faceCalls).isEqualTo(1);
        assertThat(verification.getStatus()).isEqualTo(KycStatus.APPROVED);
        assertThat(verification.getFaceReference())
                .isEqualTo(Base64.getEncoder().encodeToString(IMG));
        assertThat(audit.logs).extracting(KycAuditLog::getEventType)
                .doesNotContain(KycAuditEventType.ERROR);
    }

    @Test
    void featureStatusesMatchIgnoringCaseAndWhitespace_viaSharedMapper() {
        didit.idvStatus = " APPROVED ";
        didit.livenessStatus = " APPROVED ";
        didit.faceStatus = "Approved\u00A0";
        verify();
        assertThat(verification.getStatus()).isEqualTo(KycStatus.APPROVED);
    }

    @Test
    void lowercaseDeclinedIdv_declinesWithoutFaceMatch() {
        didit.idvStatus = "declined";
        verify();
        assertThat(verification.getStatus()).isEqualTo(KycStatus.DECLINED);
        assertThat(didit.faceCalls).isZero();
    }

    @Test
    void unknownFaceMatchStatus_throwsDiditException_notApproved() {
        didit.faceStatus = "Pending";
        assertThatThrownBy(this::verify).isInstanceOf(DiditException.class);
        assertThat(verification.getStatus()).isEqualTo(KycStatus.IN_PROGRESS);
    }

    @Test
    void unknownIdvStatus_throwsDiditException_statusUnchanged() {
        didit.idvStatus = "In Review"; // không hỗ trợ trong verify đồng bộ -> fail rõ

        assertThatThrownBy(this::verify).isInstanceOf(DiditException.class);
        assertThat(verification.getStatus()).isEqualTo(KycStatus.IN_PROGRESS); // không đổi
    }

    // --- guard 409 + tạo phiên ---

    @Test
    void sessionTerminal_throws409_doesNotCallDidit() {
        verification.applyDecision(KycStatus.DECLINED, "{}", null, NOW);

        assertThatThrownBy(this::verify).isInstanceOf(KycAlreadyCompletedException.class);
        assertThat(didit.idvCalls).isZero();
    }

    @Test
    void noSession_createsSession_auditsSessionCreated() {
        sessions.verification = null;

        verify();

        assertThat(sessions.verification).isNotNull();
        assertThat(sessions.verification.getStatus()).isEqualTo(KycStatus.APPROVED);
        assertThat(audit.logs).hasSize(2);
        assertThat(audit.logs.get(0).getEventType()).isEqualTo(KycAuditEventType.SESSION_CREATED);
        assertThat(audit.logs.get(1).getEventType()).isEqualTo(KycAuditEventType.STATUS_SYNCED);
    }

    // --- đối chiếu tax hash (koc-service) ---

    @Test
    void taxMatched_noMismatchAudit() {
        taxIdHash.hash = DocumentHash.of("012345678901", HMAC_KEY);

        verify();

        assertThat(audit.logs).extracting(KycAuditLog::getEventType)
                .doesNotContain(KycAuditEventType.DOCUMENT_MISMATCH);
    }

    @Test
    void taxMismatch_writesDocumentMismatchAudit() {
        taxIdHash.hash = DocumentHash.of("999999999999", HMAC_KEY);

        verify();

        assertThat(verification.getStatus()).isEqualTo(KycStatus.APPROVED); // không chặn
        assertThat(audit.logs).hasSize(2);
        assertThat(audit.logs.get(1).getEventType()).isEqualTo(KycAuditEventType.DOCUMENT_MISMATCH);
        assertThat(audit.logs.get(1).getPayloadSummary()).contains("tax_id_number_mismatch");
    }

    @Test
    void taxNotDeclared_noMismatchAudit() {
        taxIdHash.hash = null; // chưa khai thuế

        verify();

        assertThat(audit.logs).extracting(KycAuditLog::getEventType)
                .doesNotContain(KycAuditEventType.DOCUMENT_MISMATCH);
    }

    @Test
    void taxLookupFails_failOpen_auditsError_keepsApproved() {
        taxIdHash.throwOnLookup = true; // koc-service chưa có endpoint / lỗi mạng

        verify();

        assertThat(verification.getStatus()).isEqualTo(KycStatus.APPROVED); // fail-open
        assertThat(verification.getDocumentHash())
                .isEqualTo(DocumentHash.of("012345678901", HMAC_KEY)); // vẫn lưu hash
        assertThat(audit.logs).hasSize(2);
        assertThat(audit.logs.get(1).getEventType()).isEqualTo(KycAuditEventType.ERROR);
        assertThat(audit.logs.get(1).getPayloadSummary()).contains("tax_lookup_failed");
    }

    // --- document_number từ Didit ---

    @Test
    void missingDocumentNumber_failOpen_writesErrorAudit_noHash() {
        didit.documentNumber = null;

        verify();

        assertThat(verification.getDocumentHash()).isNull();
        assertThat(audit.logs).hasSize(2); // STATUS_SYNCED + ERROR
        assertThat(audit.logs.get(1).getEventType()).isEqualTo(KycAuditEventType.ERROR);
        assertThat(audit.logs.get(1).getPayloadSummary()).contains("missing_document_number");
    }

    // --- fakes ---

    private static final class FakeSessionRepo implements KycSessionRepositoryPort {
        KycVerification verification;

        @Override public Optional<KycVerification> findByKocId(UUID kocId) {
            return Optional.ofNullable(verification);
        }
        @Override public KycVerification save(KycVerification v) { verification = v; return v; }
    }

    private static final class FakeAudit implements KycAuditLogPort {
        final List<KycAuditLog> logs = new ArrayList<>();
        @Override public void append(KycAuditLog log) { logs.add(log); }
    }

    private static final class FakeDidit implements DiditGatewayPort {
        String livenessStatus = "Approved";
        @Override public FaceMatchResult checkLiveness(byte[] selfie) {
            return new FaceMatchResult(livenessStatus, 99.0, List.of());
        }
        String idvStatus = "Approved";
        String documentNumber = "012345678901";
        String portrait = "cG9ydHJhaXQ="; // base64
        String faceStatus = "Approved";
        Double faceScore = 98.0;
        int idvCalls;
        int faceCalls;

        @Override public IdVerificationResult verifyIdDocument(byte[] front, byte[] back) {
            idvCalls++;
            return new IdVerificationResult(idvStatus, documentNumber, portrait, List.of());
        }
        @Override public FaceMatchResult matchFace(byte[] selfie, String refPortraitBase64) {
            faceCalls++;
            return new FaceMatchResult(faceStatus, faceScore, List.of());
        }
    }

    private static final class FakeTaxIdHash implements TaxIdHashPort {
        String hash;
        boolean throwOnLookup;

        @Override public Optional<String> getTaxIdHash(UUID kocId) {
            if (throwOnLookup) {
                throw new IllegalStateException("koc-service down (test)");
            }
            return Optional.ofNullable(hash);
        }
    }
}
