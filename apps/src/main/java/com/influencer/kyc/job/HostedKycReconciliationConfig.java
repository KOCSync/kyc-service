package com.influencer.kyc.job;

import com.influencer.kyc.core.application.port.out.HostedKycPort;
import com.influencer.kyc.core.application.port.out.HostedKycProviderPort;
import com.influencer.kyc.core.application.port.out.JobLockPort;
import com.influencer.kyc.core.application.service.HostedKycReconciliationService;
import com.influencer.kyc.infra.didit.HostedKycProperties;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.time.Clock;

/** Chỉ bật khi hosted KYC bật VÀ app.didit.hosted.reconciliation.enabled=true. */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = {"app.didit.hosted.enabled", "app.didit.hosted.reconciliation.enabled"},
        havingValue = "true")
public class HostedKycReconciliationConfig {

    @Bean
    HostedKycReconciliationService hostedKycReconciliationService(HostedKycPort sessions,
                                                                   HostedKycProviderPort provider,
                                                                   HostedKycProperties settings, Clock clock) {
        return new HostedKycReconciliationService(sessions, provider, settings.environment(),
                settings.documentHmacKey(), clock);
    }

    @Bean
    HostedKycReconciliationJob hostedKycReconciliationJob(HostedKycReconciliationService service, JobLockPort lock,
                                                          HostedKycReconciliationProperties properties,
                                                          ObjectProvider<MeterRegistry> meters,
                                                          HostedKycProperties settings) {
        MeterRegistry registry = meters.getIfAvailable(io.micrometer.core.instrument.simple.SimpleMeterRegistry::new);
        return new HostedKycReconciliationJob(service, lock, properties, registry, settings.environment());
    }
}
