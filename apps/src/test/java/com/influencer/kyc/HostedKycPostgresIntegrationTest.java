package com.influencer.kyc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencer.kyc.api.web.DiditWebhookController;
import com.influencer.kyc.api.web.InternalKycController;
import com.influencer.kyc.api.web.error.GlobalExceptionHandler;
import com.influencer.kyc.core.application.port.in.HostedKycWebhookUseCase;
import com.influencer.kyc.core.application.port.out.HostedKycPort;
import com.influencer.kyc.core.application.port.out.HostedKycProviderPort;
import com.influencer.kyc.core.application.service.HostedKycService;
import com.influencer.kyc.infra.didit.HostedKycProperties;
import com.influencer.kyc.infra.didit.HostedKycWebhook;
import com.influencer.kyc.infra.persistence.adapter.HostedKycAdapter;
import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Opt-in integration tests on an isolated local PostgreSQL schema, never production. */
@EnabledIfEnvironmentVariable(named = "KYC_TEST_POSTGRES_URL", matches = "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/postgres")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class HostedKycPostgresIntegrationTest {
    private static final String SECRET = "synthetic-webhook-secret-for-integration-tests";
    private static final String INTERNAL_SECRET = "synthetic-internal-secret";
    private static final Instant NOW = Instant.parse("2026-12-02T08:00:00Z");
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final String schema = "kyc_test_" + UUID.randomUUID().toString().replace("-", "");
    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private HostedKycAdapter sessions;
    private HostedKycProviderPort provider;
    private HostedKycService service;
    private MockMvc mvc;

    @BeforeAll
    void migrateIsolatedSchema() throws Exception {
        String url = System.getenv("KYC_TEST_POSTGRES_URL");
        var base = new DriverManagerDataSource(url, "kyc_e2e", "");
        admin = new JdbcTemplate(base);
        admin.execute("CREATE SCHEMA " + schema);
        var data = new DriverManagerDataSource(url + "?currentSchema=" + schema, "kyc_e2e", "");
        jdbc = new JdbcTemplate(data);
        for (String migration : List.of("20261202000100-hosted-kyc-sessions.xml",
                "20261202000200-retired-hosted-kyc-sessions.xml",
                "20261202000300-hosted-kyc-creation-recovery.xml",
                "20270102230000-hosted-kyc-last-reconciled-at.xml")) {
            try (var migrationRunner = new Liquibase("db/changelog/changes/" + migration,
                    new ClassLoaderResourceAccessor(), new JdbcConnection(data.getConnection()))) {
                migrationRunner.update(new Contexts());
            }
        }
        sessions = new HostedKycAdapter(jdbc);
    }

    @BeforeEach
    void setUpHttp() {
        provider = mock(HostedKycProviderPort.class);
        when(provider.create(any())).thenAnswer(invocation -> new HostedKycProviderPort.Created(
                UUID.randomUUID().toString(), "https://verify.didit.me/session/synthetic", NOW.plusSeconds(2419200)));
        service = new HostedKycService(sessions, provider, "sandbox", clock);
        var handler = new HostedKycWebhook(new HostedKycProperties(true, "sandbox", "test-app", "test-workflow",
                SECRET, "https://example.com"), sessions, new ObjectMapper(), clock);
        var beans = new StaticListableBeanFactory();
        beans.addBean("handler", handler);
        beans.addBean("service", service);
        mvc = MockMvcBuilders.standaloneSetup(
                new DiditWebhookController(beans.getBeanProvider(HostedKycWebhookUseCase.class)),
                new InternalKycController(INTERNAL_SECRET, beans.getBeanProvider(HostedKycService.class)))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @AfterAll
    void removeOnlyTestSchema() {
        if (admin != null) admin.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
    }

    @Test
    void demoGrantsOnlySignedApprovalAndCanBeDisabledWithoutRewritingSandboxRows() throws Exception {
        UUID koc = UUID.randomUUID();
        var session = service.start(koc);
        var demo = new HostedKycService(sessions, provider, "sandbox", clock, true);
        var demoBeans = new StaticListableBeanFactory(java.util.Map.of("service", demo));
        var demoHttp = MockMvcBuilders.standaloneSetup(
                new InternalKycController(INTERNAL_SECRET, demoBeans.getBeanProvider(HostedKycService.class)))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        byte[] body = payload(session.sessionId(), "sandbox", "Approved", NOW.getEpochSecond() - 1);
        deliver(body, "0".repeat(64), NOW.getEpochSecond(), 401);
        demoHttp.perform(get("/api/v1/internal/records/{id}", koc).header("X-Internal-Secret", INTERNAL_SECRET))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SANDBOX_NOT_STARTED"));
        deliver(body, sign(body), NOW.getEpochSecond(), 204);
        demoHttp.perform(get("/api/v1/internal/records/{id}", koc).header("X-Internal-Secret", INTERNAL_SECRET))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED"));
        assertThat(jdbc.queryForMap("SELECT environment,status FROM hosted_kyc_sessions WHERE koc_id=?", koc))
                .containsEntry("environment", "sandbox").containsEntry("status", "APPROVED");
        mvc.perform(get("/api/v1/internal/records/{id}", koc).header("X-Internal-Secret", INTERNAL_SECRET))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SANDBOX_APPROVED"));
        verify(provider, times(1)).create(any());
    }

    @Test
    void signedHttpDeliveryPersistsSandboxResultAndDuplicateIsIdempotent() throws Exception {
        UUID koc = UUID.randomUUID();
        var session = service.start(koc);
        UUID liveReservation = UUID.randomUUID();
        assertThat(sessions.reserve(koc, liveReservation, "live", NOW)).isTrue();
        sessions.attach(liveReservation, UUID.randomUUID().toString(),
                "https://verify.didit.me/session/synthetic-live", NOW.plusSeconds(2419200));
        byte[] body = payload(session.sessionId(), "sandbox", "Approved", NOW.getEpochSecond() - 1);
        deliver(body, sign(body), NOW.getEpochSecond(), 204);
        var first = jdbc.queryForMap("SELECT * FROM hosted_kyc_sessions WHERE koc_id=? AND environment='sandbox'", koc);
        deliver(body, sign(body), NOW.getEpochSecond(), 204);
        assertThat(jdbc.queryForMap("SELECT * FROM hosted_kyc_sessions WHERE koc_id=? AND environment='sandbox'", koc))
                .isEqualTo(first);
        assertThat(first).containsEntry("status", "APPROVED").containsEntry("verification_url", null)
                .containsEntry("document_hash", null);
        assertThat(sessions.find(koc, "live").orElseThrow().status()).isEqualTo("NOT_STARTED");
        mvc.perform(get("/api/v1/internal/records/{id}", koc).header("X-Internal-Secret", INTERNAL_SECRET))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SANDBOX_APPROVED"));
        assertThat(service.get(koc).orElseThrow().effectiveStatus()).isNotEqualTo("APPROVED");
        verify(provider, times(1)).create(any());
    }

    @Test
    void invalidSignatureStaleTimestampAndWrongEnvironmentCannotChangeDatabase() throws Exception {
        UUID koc = UUID.randomUUID();
        var session = service.start(koc);
        byte[] body = payload(session.sessionId(), "sandbox", "Approved", NOW.getEpochSecond() - 1);
        deliver(body, "0".repeat(64), NOW.getEpochSecond(), 401);
        deliver(body, sign(body), NOW.getEpochSecond() - 301, 401);
        byte[] wrongEnvironment = payload(session.sessionId(), "live", "Approved", NOW.getEpochSecond() - 1);
        deliver(wrongEnvironment, sign(wrongEnvironment), NOW.getEpochSecond(), 401);
        byte[] wrongApplication = new String(body, StandardCharsets.UTF_8)
                .replace("test-app", "other-app").getBytes(StandardCharsets.UTF_8);
        deliver(wrongApplication, sign(wrongApplication), NOW.getEpochSecond(), 401);
        byte[] tampered = payload(session.sessionId(), "sandbox", "Declined", NOW.getEpochSecond() - 1);
        deliver(tampered, sign(body), NOW.getEpochSecond(), 401);
        assertThat(sessions.find(koc, "sandbox").orElseThrow().status()).isEqualTo("NOT_STARTED");
    }

    @Test
    void validV2SignaturePersistsResultWithoutRawSignature() throws Exception {
        UUID koc = UUID.randomUUID();
        var session = service.start(koc);
        byte[] body = payload(session.sessionId(), "sandbox", "Approved", NOW.getEpochSecond() - 1);
        var mapper = new ObjectMapper();
        byte[] canonical = mapper.writeValueAsBytes(mapper.readValue(body, java.util.TreeMap.class));
        mvc.perform(post("/api/v1/kyc/webhooks/didit").contentType("application/json").content(body)
                        .header("X-Signature-V2", sign(canonical)).header("X-Timestamp", NOW.getEpochSecond()))
                .andExpect(status().isNoContent());
        assertThat(sessions.find(koc, "sandbox").orElseThrow().effectiveStatus()).isEqualTo("SANDBOX_APPROVED");
    }

    @Test
    void signedUnknownSessionRequestsRetryWithoutInsertingApproval() throws Exception {
        int before = jdbc.queryForObject("SELECT count(*) FROM hosted_kyc_sessions", Integer.class);
        byte[] body = payload(UUID.randomUUID().toString(), "sandbox", "Approved", NOW.getEpochSecond() - 1);
        deliver(body, sign(body), NOW.getEpochSecond(), 503);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM hosted_kyc_sessions", Integer.class)).isEqualTo(before);
    }

    @Test
    void webhookBeforeProviderAttachRequestsRetryThenPersistsAfterAttach() throws Exception {
        UUID koc = UUID.randomUUID();
        String sessionId = UUID.randomUUID().toString();
        byte[] body = payload(sessionId, "sandbox", "Approved", NOW.getEpochSecond() - 1);
        when(provider.create(any())).thenAnswer(invocation -> {
            // Execute the callback while the durable reservation exists but the response is still in flight.
            deliver(body, sign(body), NOW.getEpochSecond(), 503);
            assertThat(sessions.find(koc, "sandbox").orElseThrow().status()).isEqualTo("CREATING");
            return new HostedKycProviderPort.Created(sessionId,
                    "https://verify.didit.me/session/synthetic", NOW.plusSeconds(2419200));
        });
        service.start(koc);
        deliver(body, sign(body), NOW.getEpochSecond(), 204);
        assertThat(sessions.find(koc, "sandbox").orElseThrow().effectiveStatus()).isEqualTo("SANDBOX_APPROVED");
    }

    @Test
    void olderProgressAndEqualTimeApprovalCannotOverwriteFinalDecline() throws Exception {
        UUID koc = UUID.randomUUID();
        var session = service.start(koc);
        long event = NOW.getEpochSecond() - 1;
        byte[] approved = payload(session.sessionId(), "sandbox", "Approved", event);
        byte[] older = payload(session.sessionId(), "sandbox", "In Progress", event - 1);
        deliver(approved, sign(approved), NOW.getEpochSecond(), 204);
        deliver(older, sign(older), NOW.getEpochSecond(), 204);
        assertThat(sessions.find(koc, "sandbox").orElseThrow().status()).isEqualTo("APPROVED");
        byte[] declined = payload(session.sessionId(), "sandbox", "Declined", event);
        deliver(declined, sign(declined), NOW.getEpochSecond(), 204);
        deliver(approved, sign(approved), NOW.getEpochSecond(), 204);
        assertThat(sessions.find(koc, "sandbox").orElseThrow().status()).isEqualTo("DECLINED");
    }

    @Test
    void delayedWebhookForRetiredSessionCannotApproveItsReplacement() throws Exception {
        UUID koc = UUID.randomUUID();
        var old = service.start(koc);
        jdbc.update("UPDATE hosted_kyc_sessions SET expires_at=? WHERE koc_id=?", java.sql.Timestamp.from(NOW), koc);
        var replacement = service.start(koc);
        assertThat(replacement.sessionId()).isNotEqualTo(old.sessionId());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM retired_hosted_kyc_sessions WHERE session_id=?",
                Integer.class, old.sessionId())).isEqualTo(1);
        byte[] delayed = payload(old.sessionId(), "sandbox", "Approved", NOW.getEpochSecond() - 1);
        deliver(delayed, sign(delayed), NOW.getEpochSecond(), 204);
        assertThat(sessions.find(koc, "sandbox").orElseThrow().status()).isEqualTo("NOT_STARTED");
    }

    @Test
    void concurrentRenewalsCreateOnlyOneReplacement() throws Exception {
        UUID koc = UUID.randomUUID();
        service.start(koc);
        clearInvocations(provider);
        jdbc.update("UPDATE hosted_kyc_sessions SET expires_at=? WHERE koc_id=?", java.sql.Timestamp.from(NOW), koc);
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        Runnable request = () -> {
            ready.countDown();
            try { start.await(); service.start(koc); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new RuntimeException(interrupted); }
            catch (IllegalStateException creating) { /* Concurrent caller can observe the durable CREATING reservation. */ }
        };
        var one = CompletableFuture.runAsync(request);
        var two = CompletableFuture.runAsync(request);
        assertThat(ready.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        start.countDown();
        CompletableFuture.allOf(one, two).get(10, java.util.concurrent.TimeUnit.SECONDS);
        verify(provider, times(1)).create(any());
        assertThat(sessions.find(koc, "sandbox").orElseThrow().status()).isEqualTo("NOT_STARTED");
    }

    private byte[] payload(String id, String environment, String status, long eventTime) {
        return ("""
                {"timestamp":%d,"created_at":%d,"application_id":"test-app","environment":"%s",
                 "workflow_id":"test-workflow","session_id":"%s","webhook_type":"status.updated","status":"%s"}
                """.formatted(NOW.getEpochSecond(), eventTime, environment, id, status)).getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void migrationBackfillsLegacyReservationsAndRollbackPreservesExistingRows() throws Exception {
        String legacySchema = schema + "_legacy";
        admin.execute("CREATE SCHEMA " + legacySchema);
        var data = new DriverManagerDataSource(System.getenv("KYC_TEST_POSTGRES_URL") + "?currentSchema=" + legacySchema,
                "kyc_e2e", "");
        var legacy = new JdbcTemplate(data);
        try {
            try (var migration = new Liquibase("db/changelog/changes/20261202000100-hosted-kyc-sessions.xml",
                    new ClassLoaderResourceAccessor(), new JdbcConnection(data.getConnection()))) {
                migration.update(new Contexts());
            }
            UUID koc = UUID.randomUUID();
            UUID reservation = UUID.randomUUID();
            legacy.update("INSERT INTO hosted_kyc_sessions(koc_id,environment,reservation_id,status,created_at) VALUES (?,'sandbox',?,'CREATING',?)",
                    koc, reservation, java.sql.Timestamp.from(NOW.minusSeconds(300)));
            var before = legacy.queryForMap("SELECT * FROM hosted_kyc_sessions WHERE koc_id=?", koc);
            try (var migration = new Liquibase("db/changelog/changes/20261202000300-hosted-kyc-creation-recovery.xml",
                    new ClassLoaderResourceAccessor(), new JdbcConnection(data.getConnection()))) {
                migration.update(new Contexts());
                assertThat(new HostedKycAdapter(legacy).claimRecovery(reservation, "sandbox", NOW)).isTrue();
                migration.rollback(1, "");
                assertThat(legacy.queryForMap("SELECT * FROM hosted_kyc_sessions WHERE koc_id=?", koc)).isEqualTo(before);
                migration.update(new Contexts());
                assertThat(new HostedKycAdapter(legacy).claimRecovery(reservation, "sandbox", NOW)).isTrue();
            }
        } finally {
            admin.execute("DROP SCHEMA " + legacySchema + " CASCADE");
        }
    }

    @Test
    void failedCreationCanRecoverOriginalReservationAndThenAcceptSignedWebhook() throws Exception {
        UUID koc = UUID.randomUUID();
        when(provider.create(any())).thenThrow(new com.influencer.kyc.core.domain.exception.HostedKycUnavailableException());
        mvc.perform(post("/api/v1/internal/sessions/{id}", koc).header("X-Internal-Secret", INTERNAL_SECRET))
                .andExpect(status().isBadGateway());
        var pending = sessions.find(koc, "sandbox").orElseThrow();
        mvc.perform(post("/api/v1/internal/sessions/{id}", koc).header("X-Internal-Secret", INTERNAL_SECRET))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CREATING"));
        verify(provider, never()).recover(any());
        jdbc.update("UPDATE hosted_kyc_sessions SET creation_retry_after=? WHERE koc_id=?",
                java.sql.Timestamp.from(NOW.minusSeconds(1)), koc);
        String sessionId = UUID.randomUUID().toString();
        when(provider.recover(pending.reservationId())).thenReturn(new HostedKycProviderPort.Created(
                sessionId, "https://verify.didit.me/session/recovered", NOW.plusSeconds(600)));
        mvc.perform(post("/api/v1/internal/sessions/{id}", koc).header("X-Internal-Secret", INTERNAL_SECRET))
                .andExpect(status().isOk()).andExpect(jsonPath("$.sessionId").value(sessionId));
        assertThat(sessions.find(koc, "sandbox").orElseThrow().reservationId()).isEqualTo(pending.reservationId());
        byte[] body = payload(sessionId, "sandbox", "Approved", NOW.getEpochSecond());
        deliver(body, sign(body), NOW.getEpochSecond(), 204);
        assertThat(sessions.find(koc, "sandbox").orElseThrow().effectiveStatus()).isEqualTo("SANDBOX_APPROVED");
        verify(provider, times(1)).create(any());
        verify(provider, times(1)).recover(pending.reservationId());
    }

    @Test
    void recoveryLeaseAllowsOnlyOneConcurrentProviderLookupAndKeepsOtherEnvironmentUntouched() throws Exception {
        UUID koc = UUID.randomUUID();
        UUID reservation = UUID.randomUUID();
        assertThat(sessions.reserve(koc, reservation, "sandbox", NOW.minusSeconds(121))).isTrue();
        // A still-running old pod may insert a reservation without the new optional column.
        jdbc.update("UPDATE hosted_kyc_sessions SET creation_retry_after=NULL WHERE reservation_id=?", reservation);
        UUID liveReservation = UUID.randomUUID();
        assertThat(sessions.reserve(koc, liveReservation, "live", NOW.minusSeconds(121))).isTrue();
        var ready = new java.util.concurrent.CountDownLatch(2);
        var start = new java.util.concurrent.CountDownLatch(1);
        var recovered = new HostedKycProviderPort.Created(UUID.randomUUID().toString(),
                "https://verify.didit.me/session/recovered", NOW.plusSeconds(600));
        when(provider.recover(reservation)).thenReturn(recovered);
        Runnable request = () -> {
            ready.countDown();
            try { start.await(); service.start(koc); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new RuntimeException(e); }
        };
        var one = CompletableFuture.runAsync(request);
        var two = CompletableFuture.runAsync(request);
        assertThat(ready.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        start.countDown();
        CompletableFuture.allOf(one, two).get(10, java.util.concurrent.TimeUnit.SECONDS);
        verify(provider, times(1)).recover(reservation);
        verify(provider, never()).create(any());
        assertThat(sessions.find(koc, "sandbox").orElseThrow().sessionId()).isEqualTo(recovered.sessionId());
        assertThat(sessions.find(koc, "live").orElseThrow().sessionId()).isNull();
        assertThat(sessions.claimRecovery(liveReservation, "sandbox", NOW)).isFalse();
    }

    @Test
    void recoveredTerminalWaitsForSignedWebhookAndCannotBeOverwrittenOrApprovedByRecovery() throws Exception {
        UUID koc = UUID.randomUUID();
        UUID reservation = UUID.randomUUID();
        sessions.reserve(koc, reservation, "sandbox", NOW.minusSeconds(121));
        var recovered = new HostedKycProviderPort.Created(UUID.randomUUID().toString(), null, NOW.plusSeconds(600), "AWAITING_WEBHOOK");
        when(provider.recover(reservation)).thenReturn(recovered);
        var session = service.start(koc);
        assertThat(session.status()).isEqualTo("AWAITING_WEBHOOK");
        assertThat(session.effectiveStatus()).isNotEqualTo("APPROVED");
        assertThatThrownBy(() -> sessions.attachRecovered(reservation,
                new HostedKycProviderPort.Created(UUID.randomUUID().toString(), null, NOW.plusSeconds(600), "APPROVED")))
                .isInstanceOf(IllegalArgumentException.class);
        sessions.attachRecovered(reservation, new HostedKycProviderPort.Created(UUID.randomUUID().toString(), null, NOW.plusSeconds(600), "AWAITING_WEBHOOK"));
        assertThat(sessions.find(koc, "sandbox").orElseThrow().sessionId()).isEqualTo(recovered.sessionId());
        byte[] body = payload(session.sessionId(), "sandbox", "Approved", NOW.getEpochSecond());
        deliver(body, sign(body), NOW.getEpochSecond(), 204);
        assertThat(sessions.find(koc, "sandbox").orElseThrow().effectiveStatus()).isEqualTo("SANDBOX_APPROVED");
    }

    private String attached(String status, Instant createdAt) {
        UUID koc = UUID.randomUUID();
        UUID reservation = UUID.randomUUID();
        String sessionId = UUID.randomUUID().toString();
        assertThat(sessions.reserve(koc, reservation, "sandbox", createdAt)).isTrue();
        sessions.attach(reservation, sessionId, "https://verify.didit.me/session/synthetic", NOW.plusSeconds(86400));
        jdbc.update("UPDATE hosted_kyc_sessions SET status=? WHERE session_id=?", status, sessionId);
        return sessionId;
    }

    @Test
    void findStuckSelectsOnlyOldWaitingSessionsOfTheEnvironmentAndSkipsRecentlyReconciled() {
        jdbc.update("DELETE FROM hosted_kyc_sessions");
        Instant old = NOW.minusSeconds(2 * 86400);
        String review = attached("IN_REVIEW", old);
        String awaiting = attached("AWAITING_WEBHOOK", old.plusSeconds(60));
        attached("APPROVED", old);                       // đã quyết → không đối soát
        attached("IN_PROGRESS", NOW.minusSeconds(3600));  // chưa quá ngưỡng
        String withRecentEvent = attached("IN_PROGRESS", old);
        jdbc.update("UPDATE hosted_kyc_sessions SET last_event_at=? WHERE session_id=?",
                java.sql.Timestamp.from(NOW.minusSeconds(600)), withRecentEvent);
        UUID liveReservation = UUID.randomUUID();
        sessions.reserve(UUID.randomUUID(), liveReservation, "live", old);
        sessions.attach(liveReservation, UUID.randomUUID().toString(), "https://verify.didit.me/session/l", NOW.plusSeconds(60));
        sessions.reserve(UUID.randomUUID(), UUID.randomUUID(), "sandbox", old); // CREATING, chưa có session_id

        Instant stuckBefore = NOW.minusSeconds(86400);
        assertThat(sessions.findStuck("sandbox", stuckBefore, 10)).extracting(HostedKycPort.Session::sessionId)
                .containsExactly(review, awaiting);
        assertThat(sessions.findStuck("sandbox", stuckBefore, 1)).hasSize(1);

        sessions.markReconciled(review, "sandbox", NOW);
        assertThat(sessions.findStuck("sandbox", stuckBefore, 10)).extracting(HostedKycPort.Session::sessionId)
                .containsExactly(awaiting);
        // Qua ngưỡng kể từ lần đối soát trước → được kiểm lại (cảnh báo lặp hằng ngày nếu vẫn lỗi).
        assertThat(sessions.findStuck("sandbox", NOW.plusSeconds(60), 10)).extracting(HostedKycPort.Session::sessionId)
                .contains(review, awaiting);
    }

    @Test
    void reconciliationAppliesRemoteDecisionThroughMonotonicUpdate() {
        jdbc.update("DELETE FROM hosted_kyc_sessions");
        String sessionId = attached("IN_REVIEW", NOW.minusSeconds(2 * 86400));
        var remoteProvider = mock(HostedKycProviderPort.class);
        when(remoteProvider.fetchDecision(eq(sessionId), any()))
                .thenReturn(new HostedKycProviderPort.RemoteDecision(sessionId, "approved", null));
        var reconciliation = new com.influencer.kyc.core.application.service.HostedKycReconciliationService(
                sessions, remoteProvider, "sandbox", "", clock);
        var summary = reconciliation.reconcile(java.time.Duration.ofHours(24), 50);
        assertThat(summary.updated()).isEqualTo(1);
        var row = jdbc.queryForMap("SELECT status,verification_url,last_reconciled_at FROM hosted_kyc_sessions WHERE session_id=?", sessionId);
        assertThat(row).containsEntry("status", "APPROVED").containsEntry("verification_url", null);
        assertThat(row.get("last_reconciled_at")).isNotNull();
        assertThat(reconciliation.reconcile(java.time.Duration.ofHours(24), 50).scanned()).isZero();
    }

    @Test
    void advisoryLockAllowsOnlyOneHolder() throws Exception {
        var data = new DriverManagerDataSource(System.getenv("KYC_TEST_POSTGRES_URL") + "?currentSchema=" + schema, "kyc_e2e", "");
        var lock = new com.influencer.kyc.infra.persistence.lock.PostgresAdvisoryJobLock(data);
        long key = new java.util.Random().nextLong();
        var inner = new java.util.concurrent.atomic.AtomicBoolean(true);
        assertThat(lock.runExclusively(key, () -> inner.set(lock.runExclusively(key, () -> { })))).isTrue();
        assertThat(inner.get()).isFalse();
        assertThat(lock.runExclusively(key, () -> { })).isTrue(); // đã nhả khoá
    }

    private String sign(byte[] body) throws Exception {
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(body));
    }

    private void deliver(byte[] body, String signature, long timestamp, int expected) throws Exception {
        mvc.perform(post("/api/v1/kyc/webhooks/didit").contentType("application/json").content(body)
                        .header("X-Signature", signature).header("X-Timestamp", timestamp))
                .andExpect(status().is(expected));
    }
}
