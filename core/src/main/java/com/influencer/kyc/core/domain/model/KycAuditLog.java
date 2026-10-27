package com.influencer.kyc.core.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Bản ghi audit KYC — append-only (chỉ `append`, không method sửa/xóa).
 * Style theo `audit_logs` (ERD mục 10, NFR Audit Trails).
 *
 * @param payloadSummary JSON tóm tắt KHÔNG PII (status, score, feature keys)
 */
public class KycAuditLog {

    private final UUID id;
    private final String sessionId;
    private final String eventId;
    private final KycAuditEventType eventType;
    private final String statusFrom;
    private final String statusTo;
    private final UUID actorId;
    private final String payloadSummary;
    private final Instant occurredAt;

    private KycAuditLog(UUID id, String sessionId, String eventId, KycAuditEventType eventType,
                        String statusFrom, String statusTo, UUID actorId, String payloadSummary,
                        Instant occurredAt) {
        this.id = Objects.requireNonNull(id, "id");
        this.sessionId = sessionId;
        this.eventId = eventId;
        this.eventType = Objects.requireNonNull(eventType, "eventType");
        this.statusFrom = statusFrom;
        this.statusTo = statusTo;
        this.actorId = actorId;
        this.payloadSummary = payloadSummary;
        this.occurredAt = Objects.requireNonNull(occurredAt, "occurredAt");
    }

    /**
     * @param actorId user_id KOC chủ động verify; null = system
     */
    public static KycAuditLog append(String sessionId, String eventId, KycAuditEventType eventType,
                                     String statusFrom, String statusTo, UUID actorId,
                                     String payloadSummary, Instant occurredAt) {
        return new KycAuditLog(UUID.randomUUID(), sessionId, eventId, eventType,
                statusFrom, statusTo, actorId, payloadSummary, occurredAt);
    }

    public UUID getId() {
        return id;
    }

    public String getSessionId() {
        return sessionId;
    }

    public String getEventId() {
        return eventId;
    }

    public KycAuditEventType getEventType() {
        return eventType;
    }

    public String getStatusFrom() {
        return statusFrom;
    }

    public String getStatusTo() {
        return statusTo;
    }

    public UUID getActorId() {
        return actorId;
    }

    public String getPayloadSummary() {
        return payloadSummary;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }
}
