package com.influencer.kyc.api.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Cấu hình bảo vệ web: gom {@code app.security.*} thành record
 * {@code @ConfigurationProperties} thay vì {@code @Value} rải rác.
 *
 * @param jwkSetUri      JWKS của identity-service (verify RS256)
 * @param allowedOrigins CORS origins, phân cách bằng dấu phẩy
 */
@ConfigurationProperties(prefix = "app.security")
public record WebSecurityProperties(String jwkSetUri, String allowedOrigins) {
}
