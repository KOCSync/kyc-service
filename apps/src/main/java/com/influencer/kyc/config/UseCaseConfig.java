package com.influencer.kyc.config;

import com.influencer.kyc.core.application.service.HostedKycService;
import com.influencer.kyc.core.application.port.out.HostedKycPort;
import com.influencer.kyc.core.application.port.out.HostedKycProviderPort;
import com.influencer.kyc.infra.didit.HostedKycProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * Wiring cho application layer — service trong core không phụ thuộc Spring,
 * nên được khai báo bean ở đây (khớp cách làm của identity/business/koc hexagonal).
 */
@Configuration
public class UseCaseConfig {

    @Bean
    @ConditionalOnProperty(name = "app.didit.hosted.enabled", havingValue = "true")
    HostedKycService hostedKycService(HostedKycPort sessions, HostedKycProviderPort provider,
                                     HostedKycProperties settings, Clock clock,
                                     @Value("${app.didit.hosted.allow-sandbox-approval:false}") boolean allowSandboxApproval) {
        return new HostedKycService(sessions, provider, settings.environment(), clock, allowSandboxApproval);
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

}
