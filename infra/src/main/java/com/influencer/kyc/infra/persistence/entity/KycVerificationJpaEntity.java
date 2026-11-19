package com.influencer.kyc.infra.persistence.entity;

import com.influencer.kyc.core.domain.model.KycStatus;
import com.influencer.kyc.core.domain.model.KycVerification;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * JPA entity cho bảng `kyc_verifications` (ddl-auto update tao trong kyc_db).
 * 1 phiên / KOC — koc_id unique, session_id unique.
 * document_hash = HMAC CCCD da verify — KHONG luu plaintext.
 */
@Entity
@Table(name = "kyc_verifications",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_kyc_verifications_koc_id", columnNames = "koc_id"),
                @UniqueConstraint(name = "uk_kyc_verifications_session_id", columnNames = "session_id")
        })
public class KycVerificationJpaEntity {

    @Id
    @Column(name = "id", nullable = false)
    private UUID id;

    @Column(name = "koc_id", nullable = false)
    private UUID kocId;

    @Column(name = "session_id", nullable = false, length = 64)
    private String sessionId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private KycStatus status;

    @Column(name = "verification_url")
    private String verificationUrl;

    @Column(name = "expires_at")
    private LocalDateTime expiresAt;

    /** JSON tóm tắt KHÔNG PII — chỉ ghi khi terminal. */
    @Column(name = "decision_summary", columnDefinition = "text")
    private String decisionSummary;

    @Column(name = "last_event_id", length = 64)
    private String lastEventId;

    /** HMAC-SHA256 CCCD đã verify — KHÔNG BAO GIỜ plaintext. */
    @Column(name = "document_hash", length = 128)
    private String documentHash;

    /** Ảnh chân dung (portrait) base64 từ Didit — lưu cho face-check/payment. */
    @Column(name = "face_reference", columnDefinition = "text")
    private String faceReference;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    /** Người tạo/sửa — kyc chỉ có API nội bộ (không JWT user) nên null = system. */
    @Column(name = "created_by")
    private UUID createdBy;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Column(name = "updated_by")
    private UUID updatedBy;

    protected KycVerificationJpaEntity() {
    }

    public static KycVerificationJpaEntity from(KycVerification verification) {
        KycVerificationJpaEntity entity = new KycVerificationJpaEntity();
        entity.id = verification.getId();
        entity.kocId = verification.getKocId();
        entity.sessionId = verification.getSessionId();
        entity.status = verification.getStatus();
        entity.verificationUrl = verification.getVerificationUrl();
        entity.expiresAt = toLocal(verification.getExpiresAt());
        entity.decisionSummary = verification.getDecisionSummary();
        entity.lastEventId = verification.getLastEventId();
        entity.documentHash = verification.getDocumentHash();
        entity.faceReference = verification.getFaceReference();
        entity.createdAt = toLocal(verification.getCreatedAt());
        entity.updatedAt = toLocal(verification.getUpdatedAt());
        return entity;
    }

    /** Cập nhật entity đã nạp từ DB (giữ nguyên id/kocId/createdAt). */
    public void apply(KycVerification verification) {
        this.sessionId = verification.getSessionId();
        this.status = verification.getStatus();
        this.verificationUrl = verification.getVerificationUrl();
        this.expiresAt = toLocal(verification.getExpiresAt());
        this.decisionSummary = verification.getDecisionSummary();
        this.lastEventId = verification.getLastEventId();
        this.documentHash = verification.getDocumentHash();
        this.faceReference = verification.getFaceReference();
        this.updatedAt = toLocal(verification.getUpdatedAt());
    }

    public KycVerification toDomain() {
        return KycVerification.restore(id, kocId, sessionId, status, verificationUrl,
                expiresAt == null ? null : expiresAt.toInstant(ZoneOffset.UTC),
                decisionSummary, lastEventId, documentHash, faceReference,
                createdAt.toInstant(ZoneOffset.UTC), updatedAt.toInstant(ZoneOffset.UTC));
    }

    private static LocalDateTime toLocal(java.time.Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    public UUID getId() {
        return id;
    }

    public UUID getKocId() {
        return kocId;
    }

    public String getSessionId() {
        return sessionId;
    }
}
