package com.influencer.kyc.core.application.service;

import com.influencer.kyc.core.application.port.in.GetKycQuery;
import com.influencer.kyc.core.application.port.in.KycStatusView;
import com.influencer.kyc.core.application.port.in.ManageKycSessionUseCase;
import com.influencer.kyc.core.application.port.out.DiditGatewayPort;
import com.influencer.kyc.core.application.port.out.DiditGatewayPort.DecisionSnapshot;
import com.influencer.kyc.core.application.port.out.DiditGatewayPort.FaceMatchResult;
import com.influencer.kyc.core.application.port.out.DiditGatewayPort.FeatureOutcome;
import com.influencer.kyc.core.application.port.out.DiditGatewayPort.IdVerificationResult;
import com.influencer.kyc.core.application.port.out.KycAuditLogPort;
import com.influencer.kyc.core.application.port.out.KycSessionRepositoryPort;
import com.influencer.kyc.core.application.port.out.TaxIdHashPort;
import com.influencer.kyc.core.domain.exception.DiditException;
import com.influencer.kyc.core.domain.exception.KycAlreadyCompletedException;
import com.influencer.kyc.core.domain.model.KycAuditEventType;
import com.influencer.kyc.core.domain.model.DiditStatusMapper;
import com.influencer.kyc.core.domain.model.KycAuditLog;
import com.influencer.kyc.core.domain.model.KycStatus;
import com.influencer.kyc.core.domain.model.KycVerification;
import com.influencer.kyc.core.domain.util.DocumentHash;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Verify KYC đồng bộ qua Didit Standalone APIs — domain KYC tách khỏi
 * koc-service (verification domain, tái sử dụng cho payout KYC sau này):
 * verify → id-verification + face-match → gộp snapshot → applyDecision
 * (phiên + hash CCCD + audit + đối chiếu tax hash từ koc qua internal).
 * Không webhook, không poll, không purge (save_api_request=false).
 */
public class KycSessionService implements ManageKycSessionUseCase, GetKycQuery {

    /** Giá trị gộp snapshot (đi qua DiditStatusMapper như mọi status Didit khác). */
    private static final String APPROVED = "Approved";
    private static final String DECLINED = "Declined";
    private static final String FEATURE_IDV = "id_verifications";
    private static final String FEATURE_FACE = "face_matches";

    /** Thứ tự feature trong decisionSummary (2 key theo yêu cầu KYC: ID + Face Match). */
    private static final List<String> FEATURE_KEYS = List.of(FEATURE_IDV, "passive_liveness", FEATURE_FACE);

    private final KycSessionRepositoryPort kycSessionRepository;
    private final KycAuditLogPort auditLog;
    private final DiditGatewayPort didit;
    private final TaxIdHashPort taxIdHashPort;
    private final Clock clock;
    private final String hmacKey;

    public KycSessionService(KycSessionRepositoryPort kycSessionRepository,
                             KycAuditLogPort auditLog,
                             DiditGatewayPort didit,
                             TaxIdHashPort taxIdHashPort,
                             Clock clock,
                             String hmacKey) {
        this.kycSessionRepository = Objects.requireNonNull(kycSessionRepository, "kycSessionRepository");
        this.auditLog = Objects.requireNonNull(auditLog, "auditLog");
        this.didit = Objects.requireNonNull(didit, "didit");
        this.taxIdHashPort = Objects.requireNonNull(taxIdHashPort, "taxIdHashPort");
        this.clock = Objects.requireNonNull(clock, "clock");
        if (hmacKey == null || hmacKey.isBlank()) {
            // Fail-fast: thiếu key thì không hash được CCCD — không cho khởi động.
            throw new IllegalStateException(
                    "app.kyc.document-hmac-key (KYC_DOCUMENT_HMAC_KEY) is required");
        }
        this.hmacKey = hmacKey;
    }

    @Override
    public KycVerification verify(UUID kocId, UUID actorId, byte[] frontImage, byte[] backImage,
                                  byte[] selfieImage) {
        Objects.requireNonNull(kocId, "kocId");
        Instant now = clock.instant();
        String sessionId = UUID.randomUUID().toString(); // khóa tương quan audit

        var existing = kycSessionRepository.findByKocId(kocId);
        KycVerification verification;
        if (existing.isPresent()) {
            verification = existing.get();
            if (verification.getStatus().isTerminal()) {
                throw new KycAlreadyCompletedException("Phiên KYC đã hoàn tất — không thể verify lại");
            }
            // Reuse phiên unfinished — giữ nguyên sessionId/status làm statusFrom của audit.
        } else {
            verification = KycVerification.create(kocId, sessionId, null, null, now);
            kycSessionRepository.save(verification);
            auditLog.append(KycAuditLog.append(
                    sessionId, null, KycAuditEventType.SESSION_CREATED,
                    null, KycStatus.NOT_STARTED.name(), actorId,
                    "{\"status\":\"" + KycStatus.NOT_STARTED.name() + "\"}", now));
        }

        DecisionSnapshot decision;
        try {
            decision = callDidit(verification, actorId, kocId, frontImage, backImage,
                    selfieImage, now);
        } catch (DiditException ex) {
            auditLog.append(KycAuditLog.append(
                    verification.getSessionId(), null, KycAuditEventType.ERROR,
                    KycStatus.NOT_STARTED.name(), KycStatus.NOT_STARTED.name(), actorId,
                    "{\"reason\":\"didit_error\"}", now));
            throw ex;
        }

        applyDecision(verification, decision, actorId, kocId, now);
        return verification;
    }

    /**
     * Id-verification trước; face-match chỉ chạy khi CCCD đạt (Approved) và có
     * face_reference — null → tổng DECLINED + audit {face_reference_not_detected}.
     * Snapshot tổng = Approved khi cả 2 đạt, ngược lại Declined.
     */
    private DecisionSnapshot callDidit(KycVerification verification, UUID actorId, UUID kocId,
                                       byte[] front, byte[] back, byte[] selfie, Instant now) {
        IdVerificationResult idv = didit.verifyIdDocument(front, back);
        KycStatus idvMapped = decidedOrThrow(idv.status(), "id-verification");
        String idvStatus = idvMapped == KycStatus.APPROVED ? APPROVED : DECLINED;

        List<FeatureOutcome> features = new ArrayList<>();
        features.add(new FeatureOutcome(FEATURE_IDV, idvStatus, null, null));
        boolean faceApproved = false;

        // Ref = portrait base64 (luu vao DB cho face-check/payment sau nay).
        // Sandbox mock khong tra portrait -> fallback dung anh CCCD da gui len.
        String refBase64 = idv.portraitBase64();
        if (refBase64 == null && front != null && front.length > 0) {
            refBase64 = Base64.getEncoder().encodeToString(front);
        }
        if (refBase64 != null) {
            verification.applyFaceReference(refBase64, now);
        }

        if (!APPROVED.equals(idvStatus)) {
            // CCCD chưa đạt → bỏ face-match (không tốn credit), tổng = Declined.
        } else if (refBase64 == null) {
            auditLog.append(KycAuditLog.append(
                    verification.getSessionId(), null, KycAuditEventType.ERROR,
                    verification.getStatus().name(), verification.getStatus().name(), actorId,
                    "{\"reason\":\"face_reference_not_detected\"}", now));
        } else {
            FaceMatchResult liveness = didit.checkLiveness(selfie);
            KycStatus livenessMapped = decidedOrThrow(liveness.status(), "liveness");
            features.add(new FeatureOutcome("passive_liveness", liveness.status(),
                    liveness.score() == null ? null : liveness.score().intValue(), null));
            if (livenessMapped != KycStatus.APPROVED) {
                return new DecisionSnapshot(DECLINED, features, idv.documentNumber());
            }
            FaceMatchResult fm = didit.matchFace(selfie, refBase64);
            KycStatus faceMapped = decidedOrThrow(fm.status(), "face-match");
            features.add(new FeatureOutcome(
                    FEATURE_FACE, fm.status(),
                    fm.score() == null ? null : fm.score().intValue(), null));
            faceApproved = faceMapped == KycStatus.APPROVED;
        }

        String overall = APPROVED.equals(idvStatus) && faceApproved ? APPROVED : DECLINED;
        return new DecisionSnapshot(overall, features, idv.documentNumber());
    }

    /**
     * Verify đồng bộ chỉ nhận kết quả đã quyết (Approved/Declined) — so khớp qua
     * DiditStatusMapper (không phân biệt hoa thường/khoảng trắng); status khác/lạ → DiditException.
     */
    private static KycStatus decidedOrThrow(String diditStatus, String feature) {
        KycStatus mapped = DiditStatusMapper.tryMap(diditStatus).orElse(null);
        if (mapped != KycStatus.APPROVED && mapped != KycStatus.DECLINED) {
            throw new DiditException(feature + " chưa có kết quả xác minh hợp lệ trong verify đồng bộ");
        }
        return mapped;
    }

    @Override
    public KycStatusView getStatus(UUID kocId) {
        return kycSessionRepository.findByKocId(kocId)
                .map(v -> new KycStatusView(
                        v.getStatus() == null ? null : v.getStatus().name(),
                        v.getDecisionSummary(),
                        v.getDocumentHash()))
                .orElse(null);
    }

    /** Áp snapshot vào phiên: terminal → decisionSummary; mid-flow → status. */
    private static KycStatus applySnapshot(KycVerification verification, DecisionSnapshot decision,
                                           String eventId, Instant now) {
        KycStatus mapped = DiditStatusMapper.map(decision.diditStatus());
        if (mapped.isTerminal()) {
            verification.applyDecision(mapped, buildSummary(decision.features()), eventId, now);
        } else {
            verification.applyStatus(mapped, now);
            if (eventId != null && !eventId.isBlank()) {
                verification.markEvent(eventId, now);
            }
        }
        return mapped;
    }

    /**
     * Apply decision: cập nhật phiên, ghi audit transition; terminal →
     * lưu hash CCCD + đối chiếu tax (koc-service).
     */
    private void applyDecision(KycVerification verification, DecisionSnapshot decision,
                               UUID actorId, UUID kocId, Instant now) {
        KycStatus previous = verification.getStatus();
        KycStatus mapped = applySnapshot(verification, decision, null, now);
        auditLog.append(KycAuditLog.append(
                verification.getSessionId(), null, KycAuditEventType.STATUS_SYNCED,
                previous.name(), mapped.name(), actorId,
                "{\"status\":\"" + mapped.name() + "\"}", now));
        if (mapped.isTerminal()) {
            matchDocumentNumber(verification, decision, kocId, actorId, now);
        }
        kycSessionRepository.save(verification);
    }

    /**
     * Đối chiếu CCCD: terminal → lưu HMAC(document_hash) vào phiên (KHÔNG plaintext).
     * Check ngược tax đã khai (lấy hash từ koc qua internal): lệch → audit
     * DOCUMENT_MISMATCH. Thiếu document_number → audit ERROR {missing_document_number},
     * fail-open. Lookup tax lỗi → audit {tax_lookup_failed}, fail-open (không chặn KYC).
     */
    private void matchDocumentNumber(KycVerification verification, DecisionSnapshot decision,
                                     UUID kocId, UUID actorId, Instant now) {
        if (decision.documentNumber() == null || decision.documentNumber().isBlank()) {
            auditLog.append(KycAuditLog.append(
                    verification.getSessionId(), null, KycAuditEventType.ERROR,
                    verification.getStatus().name(), verification.getStatus().name(), actorId,
                    "{\"reason\":\"missing_document_number\"}", now));
            return;
        }
        String hash = DocumentHash.of(decision.documentNumber(), hmacKey);
        verification.applyDocumentHash(hash, now);

        Optional<String> taxHash;
        try {
            taxHash = taxIdHashPort.getTaxIdHash(kocId);
        } catch (RuntimeException ex) {
            // koc-service chưa phản hồi (vd: chưa có endpoint) — fail-open, chỉ audit.
            auditLog.append(KycAuditLog.append(
                    verification.getSessionId(), null, KycAuditEventType.ERROR,
                    verification.getStatus().name(), verification.getStatus().name(), actorId,
                    "{\"reason\":\"tax_lookup_failed\"}", now));
            return;
        }
        if (taxHash.isEmpty() || taxHash.get().isBlank()) {
            return; // chưa khai thuế → không có gì để so
        }
        boolean matched = MessageDigest.isEqual(
                hash.getBytes(StandardCharsets.UTF_8),
                taxHash.get().getBytes(StandardCharsets.UTF_8));
        if (!matched) {
            auditLog.append(KycAuditLog.append(
                    verification.getSessionId(), null, KycAuditEventType.DOCUMENT_MISMATCH,
                    verification.getStatus().name(), verification.getStatus().name(), actorId,
                    "{\"reason\":\"tax_id_number_mismatch\"}", now));
        }
    }

    /** JSON tóm tắt KHÔNG PII: {feature: [{status, score, node_id}...]} — 2 key. */
    private static String buildSummary(List<FeatureOutcome> features) {
        StringBuilder sb = new StringBuilder("{");
        boolean firstKey = true;
        for (String key : FEATURE_KEYS) {
            if (!firstKey) {
                sb.append(',');
            }
            firstKey = false;
            sb.append('"').append(key).append("\":[");
            boolean firstItem = true;
            for (FeatureOutcome feature : features) {
                if (!key.equals(feature.featureKey())) {
                    continue;
                }
                if (!firstItem) {
                    sb.append(',');
                }
                firstItem = false;
                sb.append("{\"status\":\"").append(escape(feature.status()))
                        .append("\",\"score\":")
                        .append(feature.score() == null ? "null" : feature.score())
                        .append(",\"node_id\":\"").append(escape(feature.nodeId()))
                        .append("\"}");
            }
            sb.append(']');
        }
        return sb.append('}').toString();
    }

    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
