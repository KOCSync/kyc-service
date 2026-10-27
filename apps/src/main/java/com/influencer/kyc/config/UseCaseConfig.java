package com.influencer.kyc.config;

import com.influencer.kyc.core.application.port.out.DiditGatewayPort;
import com.influencer.kyc.core.application.port.out.KycAuditLogPort;
import com.influencer.kyc.core.application.port.out.KycSessionRepositoryPort;
import com.influencer.kyc.core.application.port.out.TaxIdHashPort;
import com.influencer.kyc.core.application.service.KycSessionService;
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
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    KycSessionService kycSessionService(KycSessionRepositoryPort kycSessionRepository,
                                        KycAuditLogPort kycAuditLogPort,
                                        DiditGatewayPort diditGateway,
                                        TaxIdHashPort taxIdHashPort,
                                        Clock clock,
                                        @Value("${app.kyc.document-hmac-key:}")
                                        String documentHmacKey) {
        return new KycSessionService(kycSessionRepository, kycAuditLogPort,
                diditGateway, taxIdHashPort, clock, documentHmacKey);
    }
}
