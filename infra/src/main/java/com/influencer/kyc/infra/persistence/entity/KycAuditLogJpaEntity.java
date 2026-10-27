package com.influencer.kyc.infra.persistence.entity;

import com.influencer.kyc.core.domain.model.KycAuditEventType;
import com.influencer.kyc.core.domain.model.KycAuditLog;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * JPA entity cho báº£ng má»›i `kyc_audit_log` (ddl-auto dev táº¡o) â€” append-only:
 * adapter chá»‰ `save`, khÃ´ng bao giá» update/delete.
 */
@Entity
@Table(name = "kyc_audit_log")
public class KycAuditLogJpaEntity {

    @Id
    @Column(name = "id", nullable = false)
    private UUID id;

    @Column(name = "session_id", length = 64)
    private String sessionId;

    @Column(name = "event_id", length = 64)
    private String eventId;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", nullable = false)
    private KycAuditEventType eventType;

    @Column(name = "status_from")
    private String statusFrom;

    @Column(name = "status_to")
    private String statusTo;

    @Column(name = "actor_id")
    private UUID actorId;

    @Column(name = "payload_summary", columnDefinition = "text")
    private String payloadSummary;

    @Column(name = "occurred_at", nullable = false)
    private LocalDateTime occurredAt;

    protected KycAuditLogJpaEntity() {
    }

    public static KycAuditLogJpaEntity from(KycAuditLog log) {
        KycAuditLogJpaEntity entity = new KycAuditLogJpaEntity();
        entity.id = log.getId();
        entity.sessionId = log.getSessionId();
        entity.eventId = log.getEventId();
        entity.eventType = log.getEventType();
        entity.statusFrom = log.getStatusFrom();
        entity.statusTo = log.getStatusTo();
        entity.actorId = log.getActorId();
        entity.payloadSummary = log.getPayloadSummary();
        entity.occurredAt = LocalDateTime.ofInstant(log.getOccurredAt(), ZoneOffset.UTC);
        return entity;
    }
}
