package com.influencer.kyc.infra.persistence.adapter;

import com.influencer.kyc.core.application.port.out.HostedKycPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class HostedKycAdapter implements HostedKycPort {
    private final JdbcTemplate jdbc;
    public HostedKycAdapter(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override
    public Optional<Session> find(UUID kocId, String environment) {
        return jdbc.query("""
                SELECT * FROM hosted_kyc_sessions WHERE koc_id=? AND environment=?
                """, (row, number) -> new Session(row.getObject("koc_id", UUID.class),
                row.getObject("reservation_id", UUID.class), row.getString("environment"),
                row.getString("session_id"), row.getString("verification_url"), row.getString("status"),
                row.getTimestamp("expires_at") == null ? null : row.getTimestamp("expires_at").toInstant(),
                row.getString("document_hash")),
                kocId, environment).stream().findFirst();
    }

    private static Session map(java.sql.ResultSet row) throws java.sql.SQLException {
        return new Session(row.getObject("koc_id", UUID.class),
                row.getObject("reservation_id", UUID.class), row.getString("environment"),
                row.getString("session_id"), row.getString("verification_url"), row.getString("status"),
                row.getTimestamp("expires_at") == null ? null : row.getTimestamp("expires_at").toInstant(),
                row.getString("document_hash"));
    }

    @Override
    public List<Session> findStuck(String environment, Instant stuckBefore, int limit) {
        // Mốc "event cuối" = last_event_at, chưa có event thì created_at. Phiên đã đối soát sau mốc kẹt bị bỏ qua.
        return jdbc.query("""
                SELECT * FROM hosted_kyc_sessions
                WHERE environment=? AND session_id IS NOT NULL
                  AND status IN ('NOT_STARTED','IN_PROGRESS','AWAITING_USER','RESUBMITTED','IN_REVIEW','AWAITING_WEBHOOK')
                  AND COALESCE(last_event_at, created_at) < ?
                  AND (last_reconciled_at IS NULL OR last_reconciled_at < ?)
                ORDER BY last_reconciled_at NULLS FIRST, COALESCE(last_event_at, created_at)
                LIMIT ?
                """, (row, number) -> map(row), environment, Timestamp.from(stuckBefore), Timestamp.from(stuckBefore), limit);
    }

    @Override
    public void markReconciled(String sessionId, String environment, Instant reconciledAt) {
        jdbc.update("UPDATE hosted_kyc_sessions SET last_reconciled_at=? WHERE session_id=? AND environment=?",
                Timestamp.from(reconciledAt), sessionId, environment);
    }

    @Override
    public boolean reserve(UUID kocId, UUID reservation, String environment, Instant now) {
        return jdbc.update("""
                INSERT INTO hosted_kyc_sessions(koc_id,reservation_id,environment,status,created_at,creation_retry_after)
                VALUES (?,?,?,'CREATING',?,?) ON CONFLICT(koc_id,environment) DO NOTHING
                """, kocId, reservation, environment, Timestamp.from(now), Timestamp.from(now.plusSeconds(120))) == 1;
    }

    @Override
    public boolean renew(UUID kocId, UUID previousReservation, UUID reservation, String environment, Instant now) {
        // Compare the reservation and recheck the status under the row lock. Preserve old IDs so
        // delayed webhooks are acknowledged without changing the replacement session.
        return jdbc.update("""
                WITH previous AS MATERIALIZED (
                    SELECT session_id FROM hosted_kyc_sessions
                    WHERE koc_id=? AND environment=? AND reservation_id=? AND session_id IS NOT NULL
                      AND (status IN ('EXPIRED','ABANDONED','KYC_EXPIRED') OR
                        (status IN ('NOT_STARTED','IN_PROGRESS','AWAITING_USER','RESUBMITTED') AND expires_at <= ?))
                    FOR UPDATE
                ), renewed AS (
                    UPDATE hosted_kyc_sessions s SET reservation_id=?,session_id=NULL,verification_url=NULL,
                        status='CREATING',status_rank=0,created_at=?,creation_retry_after=?,expires_at=NULL,last_event_at=NULL,document_hash=NULL
                    FROM previous p WHERE s.koc_id=? AND s.environment=? AND s.reservation_id=?
                    RETURNING p.session_id
                )
                INSERT INTO retired_hosted_kyc_sessions(session_id,environment,retired_at)
                SELECT session_id,?,? FROM renewed
                """, kocId, environment, previousReservation, Timestamp.from(now), reservation, Timestamp.from(now), Timestamp.from(now.plusSeconds(120)),
                kocId, environment, previousReservation, environment, Timestamp.from(now)) == 1;
    }

    @Override
    public boolean claimRecovery(UUID reservation, String environment, Instant now) {
        return jdbc.update("""
                UPDATE hosted_kyc_sessions SET creation_retry_after=?
                WHERE reservation_id=? AND environment=? AND session_id IS NULL AND status='CREATING'
                  AND COALESCE(creation_retry_after, created_at + interval '120 seconds') <= ?
                """, Timestamp.from(now.plusSeconds(120)), reservation, environment, Timestamp.from(now)) == 1;
    }

    @Override
    public void attachRecovered(UUID reservation, com.influencer.kyc.core.application.port.out.HostedKycProviderPort.Created recovered) {
        if (!java.util.Set.of("NOT_STARTED", "IN_PROGRESS", "AWAITING_USER", "RESUBMITTED", "AWAITING_WEBHOOK",
                "EXPIRED", "ABANDONED", "KYC_EXPIRED")
                .contains(recovered.status())) {
            throw new IllegalArgumentException("Recovery cannot grant a final KYC decision");
        }
        jdbc.update("""
                UPDATE hosted_kyc_sessions SET session_id=?,verification_url=?,expires_at=?,status=?,creation_retry_after=NULL
                WHERE reservation_id=? AND session_id IS NULL AND status='CREATING'
                """, recovered.sessionId(), recovered.url(), Timestamp.from(recovered.expiresAt()), recovered.status(), reservation);
    }

    @Override
    public void attach(UUID reservation, String sessionId, String url, Instant expiresAt) {
        jdbc.update("""
                UPDATE hosted_kyc_sessions SET session_id=?,verification_url=?,expires_at=?,status='NOT_STARTED',creation_retry_after=NULL
                WHERE reservation_id=? AND session_id IS NULL
                """, sessionId, url, Timestamp.from(expiresAt), reservation);
    }

    @Override
    public boolean update(String sessionId, String environment, String status, Instant eventTime, String documentHash) {
        int rank = switch (status) {
            case "IN_PROGRESS" -> 20;
            case "AWAITING_USER", "RESUBMITTED" -> 30;
            case "IN_REVIEW" -> 40;
            case "APPROVED" -> 50;
            case "DECLINED", "ABANDONED" -> 60;
            case "EXPIRED", "KYC_EXPIRED" -> 70;
            default -> 10;
        };
        // Ignore duplicate/out-of-order events. Sandbox and live rows cannot update each other.
        int updated = jdbc.update("""
                UPDATE hosted_kyc_sessions SET status=?,last_event_at=?,document_hash=?,status_rank=?,
                    verification_url=CASE WHEN ? IN ('APPROVED','DECLINED','ABANDONED','EXPIRED','KYC_EXPIRED')
                        THEN NULL ELSE verification_url END
                WHERE session_id=? AND environment=? AND (last_event_at IS NULL OR last_event_at < ?
                    OR (last_event_at = ? AND status_rank < ?))
                  AND (status NOT IN ('APPROVED','DECLINED','ABANDONED','EXPIRED','KYC_EXPIRED')
                       OR ? IN ('APPROVED','DECLINED','EXPIRED','KYC_EXPIRED'))
                """, status, Timestamp.from(eventTime), documentHash, rank, status, sessionId, environment,
                Timestamp.from(eventTime), Timestamp.from(eventTime), rank, status);
        if (updated == 1) return true;
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM hosted_kyc_sessions WHERE session_id=? AND environment=?
                    UNION ALL SELECT 1 FROM retired_hosted_kyc_sessions WHERE session_id=? AND environment=?)
                """, Boolean.class, sessionId, environment, sessionId, environment));
    }
}
