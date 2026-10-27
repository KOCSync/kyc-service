package com.influencer.kyc.infra.koc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencer.kyc.core.application.port.out.TaxIdHashPort;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.Optional;
import java.util.UUID;

/**
 * HTTP client sang koc-service (port 8087) — lấy HMAC tax id để đối chiếu
 * với CCCD đã verify. Header X-Internal-Secret = secret CỦA koc-service
 * ({@code KOC_INTERNAL_SECRET}).
 */
@Component
public class KocTaxIdHashAdapter implements TaxIdHashPort {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final byte[] internalSecretBytes;
    private final RestClient client;

    public KocTaxIdHashAdapter(@Value("${app.koc.base-url}") String kocBaseUrl,
                               @Value("${app.koc.internal-secret}") String internalSecret) {
        if (internalSecret == null || internalSecret.isEmpty()) {
            throw new IllegalStateException(
                    "app.koc.internal-secret (KOC_INTERNAL_SECRET) is required for koc calls");
        }
        this.internalSecretBytes = internalSecret.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        this.client = RestClient.builder()
                .baseUrl(kocBaseUrl)
                .defaultHeader("X-Internal-Secret", internalSecret)
                .build();
    }

    @Override
    public Optional<String> getTaxIdHash(UUID kocId) {
        try {
            String body = client.get()
                    .uri("/api/v1/internal/koc-profiles/{id}/tax-id-hash", kocId)
                    .retrieve()
                    .body(String.class);
            JsonNode node = MAPPER.readTree(body);
            JsonNode hashNode = node.get("hash");
            return hashNode == null || hashNode.isNull()
                    ? Optional.empty()
                    : Optional.of(hashNode.asText());
        } catch (RestClientException e) {
            // koc-service offline — fail-open: cho KYC đi tiếp (không chặn vì lỗi hạ tầng)
            return Optional.empty();
        } catch (Exception e) {
            return Optional.empty();
        }
    }
}