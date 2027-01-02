package com.influencer.kyc.job;

import com.influencer.kyc.core.application.port.out.HostedKycPort;
import com.influencer.kyc.core.application.port.out.HostedKycProviderPort;
import com.influencer.kyc.core.application.port.out.JobLockPort;
import com.influencer.kyc.core.application.service.HostedKycReconciliationService;
import com.influencer.kyc.core.domain.exception.HostedKycUnavailableException;
import com.influencer.kyc.infra.didit.HostedKycProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class HostedKycReconciliationJobTest {
    private static final Instant NOW = Instant.parse("2027-01-02T20:00:00Z");
    private static final HostedKycReconciliationProperties PROPS =
            new HostedKycReconciliationProperties(true, null, null, null, 0);

    private final HostedKycPort sessions = mock(HostedKycPort.class);
    private final HostedKycProviderPort provider = mock(HostedKycProviderPort.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    private HostedKycReconciliationJob job(JobLockPort lock) {
        var service = new HostedKycReconciliationService(sessions, provider, "sandbox", "",
                Clock.fixed(NOW, ZoneOffset.UTC));
        return new HostedKycReconciliationJob(service, lock, PROPS, meters, "sandbox");
    }

    private static final JobLockPort ACQUIRED = (key, task) -> { task.run(); return true; };

    @Test
    void defaultsMatchAgreedSchedule() {
        assertThat(PROPS.cron()).isEqualTo("0 0 3 * * *");
        assertThat(PROPS.zone()).isEqualTo("Asia/Ho_Chi_Minh");
        assertThat(PROPS.stuckAfter()).isEqualTo(Duration.ofHours(24));
        assertThat(PROPS.batchSize()).isEqualTo(50);
    }

    @Test
    void invalidPropertiesFailFastOnlyWhenEnabled() {
        assertThatThrownBy(() -> new HostedKycReconciliationProperties(true, null, null, Duration.ZERO, 10))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new HostedKycReconciliationProperties(true, null, null, null, 501))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new HostedKycReconciliationProperties(true, null, "Mars/Base", null, 10))
                .isInstanceOf(RuntimeException.class);
        assertThatNoException().isThrownBy(() -> new HostedKycReconciliationProperties(false, null, null, Duration.ZERO, 999));
    }

    @Test
    void scheduledWithConfigurableCronAndZone() throws Exception {
        Scheduled scheduled = HostedKycReconciliationJob.class.getMethod("run").getAnnotation(Scheduled.class);
        assertThat(scheduled.cron()).isEqualTo("${app.didit.hosted.reconciliation.cron:0 0 3 * * *}");
        assertThat(scheduled.zone()).isEqualTo("${app.didit.hosted.reconciliation.zone:Asia/Ho_Chi_Minh}");
    }

    @Test
    void unresolvedSessionsIncrementFailureMetricByReason() {
        String id = UUID.randomUUID().toString();
        when(sessions.findStuck(anyString(), any(), anyInt())).thenReturn(List.of(
                new HostedKycPort.Session(UUID.randomUUID(), UUID.randomUUID(), "sandbox", id, null, "IN_REVIEW", NOW)));
        when(provider.fetchDecision(any(), any())).thenThrow(new HostedKycUnavailableException());
        job(ACQUIRED).run();
        assertThat(meters.counter("kyc.didit.reconciliation.failures", "environment", "sandbox",
                "reason", "PROVIDER_UNAVAILABLE").count()).isEqualTo(1);
        assertThat(meters.counter("kyc.didit.reconciliation.runs", "environment", "sandbox",
                "result", "completed").count()).isEqualTo(1);
        verify(sessions).findStuck("sandbox", NOW.minus(Duration.ofHours(24)), 50);
        verify(sessions).markReconciled(id, "sandbox", NOW);
    }

    @Test
    void otherPodHoldingLockSkipsRun() {
        job((key, task) -> false).run();
        verify(sessions, never()).findStuck(anyString(), any(), anyInt());
        assertThat(meters.counter("kyc.didit.reconciliation.runs", "environment", "sandbox",
                "result", "skipped").count()).isEqualTo(1);
    }

    @Test
    void usesFixedLockKey() {
        var key = new java.util.concurrent.atomic.AtomicLong();
        job((k, task) -> { key.set(k); return false; }).run();
        assertThat(key.get()).isEqualTo(HostedKycReconciliationJob.LOCK_KEY);
    }

    @Test
    void runFailureIsContainedAndCounted() {
        when(sessions.findStuck(anyString(), any(), anyInt())).thenThrow(new IllegalStateException("db down"));
        assertThatNoException().isThrownBy(() -> job(ACQUIRED).run());
        assertThat(meters.counter("kyc.didit.reconciliation.runs", "environment", "sandbox",
                "result", "error").count()).isEqualTo(1);
    }

    // --- bật/tắt qua property ---

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
            .withUserConfiguration(Ports.class, HostedKycReconciliationConfig.class);

    @Configuration
    @EnableConfigurationProperties(HostedKycReconciliationProperties.class)
    static class Ports {
        @Bean HostedKycPort sessions() { return mock(HostedKycPort.class); }
        @Bean HostedKycProviderPort provider() { return mock(HostedKycProviderPort.class); }
        @Bean JobLockPort lock() { return (key, task) -> false; }
        @Bean Clock clock() { return Clock.systemUTC(); }
        @Bean HostedKycProperties hosted() {
            return new HostedKycProperties(true, "sandbox", "synthetic-app", "synthetic-workflow",
                    "synthetic-webhook-secret", "https://example.com/kyc/complete");
        }
    }

    @Test
    void jobBeanOnlyWhenHostedAndReconciliationEnabled() {
        runner.withPropertyValues("app.didit.hosted.enabled=true", "app.didit.hosted.reconciliation.enabled=true",
                        "app.didit.hosted.reconciliation.batch-size=20", "app.didit.hosted.reconciliation.stuck-after=36h")
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(HostedKycReconciliationJob.class);
                    var props = ctx.getBean(HostedKycReconciliationProperties.class);
                    assertThat(props.batchSize()).isEqualTo(20);
                    assertThat(props.stuckAfter()).isEqualTo(Duration.ofHours(36));
                });
        runner.withPropertyValues("app.didit.hosted.enabled=true", "app.didit.hosted.reconciliation.enabled=false")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(HostedKycReconciliationJob.class));
        runner.withPropertyValues("app.didit.hosted.enabled=false", "app.didit.hosted.reconciliation.enabled=true")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(HostedKycReconciliationJob.class));
    }
}
