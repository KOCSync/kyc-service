package com.influencer.kyc.core.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Phiên KYC của KOC — source of truth trong kyc_db: status + decisionSummary
 * (không PII, không media URL) + documentHash (HMAC CCCD đã verify — KHÔNG plaintext).
 *
 * <p>Không annotation JPA/Lombok — persistence adapter (infra) giữ entity riêng.</p>
 */
public class KycVerification {

    private final UUID id;
    private final UUID kocId;
    private String sessionId;
    private KycStatus status;
    private String verificationUrl;
    private Instant expiresAt;
    private String decisionSummary;
    private String lastEventId;
    private String documentHash;
    private String faceReference;
    private final Instant createdAt;
    private Instant updatedAt;

    private KycVerification(UUID id, UUID kocId, String sessionId, KycStatus status,
                            String verificationUrl, Instant expiresAt, String decisionSummary,
                            String lastEventId, String documentHash, String faceReference,
                            Instant createdAt, Instant updatedAt) {
        this.id = Objects.requireNonNull(id, "id");
        this.kocId = Objects.requireNonNull(kocId, "kocId");
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId");
        this.status = Objects.requireNonNull(status, "status");
        this.verificationUrl = verificationUrl;
        this.expiresAt = expiresAt;
        this.decisionSummary = decisionSummary;
        this.lastEventId = lastEventId;
        this.documentHash = documentHash;
        this.faceReference = faceReference;
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
        this.updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");
    }

    /** Session mới — verify đồng bộ standalone (sessionId = khóa tương quan audit). */
    public static KycVerification create(UUID kocId, String sessionId, String verificationUrl,
                                         Instant expiresAt, Instant now) {
        Objects.requireNonNull(now, "now");
        return new KycVerification(UUID.randomUUID(), kocId, sessionId, KycStatus.NOT_STARTED,
                verificationUrl, expiresAt, null, null, null, null, now, now);
    }

    /** Dựng lại từ persistence — status null (dòng cũ) → NOT_STARTED. */
    public static KycVerification restore(UUID id, UUID kocId, String sessionId, KycStatus status,
                                          String verificationUrl, Instant expiresAt,
                                          String decisionSummary, String lastEventId,
                                          String documentHash, String faceReference,
                                          Instant createdAt, Instant updatedAt) {
        return new KycVerification(id, kocId, sessionId,
                status == null ? KycStatus.NOT_STARTED : status,
                verificationUrl, expiresAt, decisionSummary, lastEventId, documentHash,
                faceReference, createdAt, updatedAt);
    }

    /** Cập nhật status trong flow (mid-flow: IN_PROGRESS/AWAITING_USER...). */
    public void applyStatus(KycStatus newStatus, Instant now) {
        Objects.requireNonNull(newStatus, "newStatus");
        this.status = newStatus;
        this.updatedAt = now;
    }

    /** Ghi kết quả terminal: status + decisionSummary (chỉ terminal mới có summary). */
    public void applyDecision(KycStatus terminalStatus, String summary, String eventId, Instant now) {
        Objects.requireNonNull(terminalStatus, "terminalStatus");
        Objects.requireNonNull(now, "now");
        this.status = terminalStatus;
        this.decisionSummary = summary;
        this.lastEventId = eventId;
        this.updatedAt = now;
    }

    /** Lưu HMAC(document_number) CCCD đã verify — KHÔNG BAO GIỜ plaintext. */
    public void applyDocumentHash(String hash, Instant now) {
        this.documentHash = hash;
        this.updatedAt = now;
    }

    /** Lưu face_reference từ Didit — dùng lại cho face-match/payment sau này. */
    public void applyFaceReference(String faceReference, Instant now) {
        this.faceReference = faceReference;
        this.updatedAt = now;
    }

    /** Ghi event id — không đổi status. */
    public void markEvent(String eventId, Instant now) {
        this.lastEventId = eventId;
        this.updatedAt = now;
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

    public KycStatus getStatus() {
        return status;
    }

    public String getVerificationUrl() {
        return verificationUrl;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public String getDecisionSummary() {
        return decisionSummary;
    }

    public String getLastEventId() {
        return lastEventId;
    }

    public String getDocumentHash() {
        return documentHash;
    }

    public String getFaceReference() {
        return faceReference;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
