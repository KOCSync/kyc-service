package com.influencer.kyc.infra.didit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencer.kyc.core.application.port.out.HostedKycPort;
import com.influencer.kyc.core.application.port.in.HostedKycWebhookUseCase;
import com.influencer.kyc.core.domain.exception.DiditException;
import com.influencer.kyc.core.domain.exception.InvalidWebhookPayloadException;
import com.influencer.kyc.core.domain.model.KycStatus;
import com.influencer.kyc.core.domain.util.DocumentHash;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.TreeMap;
import java.util.ArrayList;

@Component
@ConditionalOnProperty(name = "app.didit.hosted.enabled", havingValue = "true")
public class HostedKycWebhook implements HostedKycWebhookUseCase {
    private static final Logger log = LoggerFactory.getLogger(HostedKycWebhook.class);
    private final HostedKycProperties properties;
    private final HostedKycPort sessions;
    private final ObjectMapper mapper;
    private final Clock clock;

    public HostedKycWebhook(HostedKycProperties properties, HostedKycPort sessions,
                            ObjectMapper mapper, Clock clock) {
        this.properties = properties;
        this.sessions = sessions;
        this.mapper = mapper;
        this.clock = clock;
    }

    public void accept(byte[] raw, String signature, String timestamp) {
        acceptSigned(raw, signature, null, timestamp);
    }

    @Override
    public void acceptSigned(byte[] raw, String signature, String signatureV2, String timestamp) {
        JsonNode payload;
        String rejectionStage = "timestamp";
        try {
            long sent = Long.parseLong(timestamp);
            long now = clock.instant().getEpochSecond();
            if (sent < now - 300 || sent > now + 300 || raw.length > 2_000_000) {
                throw new IllegalArgumentException();
            }
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(properties.webhookSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            rejectionStage = "payload_parse";
            payload = mapper.readTree(raw);
            byte[] canonical = mapper.writeValueAsBytes(canonicalize(payload));
            rejectionStage = "signature";
            if (!matches(mac, canonical, signatureV2) && !matches(mac, raw, signature)) {
                throw new IllegalArgumentException();
            }
            rejectionStage = "envelope";
            if (payload == null || payload.path("timestamp").asLong(-1) != sent
                    || !properties.applicationId().equals(payload.path("application_id").asText())
                    || !properties.environment().equals(payload.path("environment").asText())) {
                throw new IllegalArgumentException();
            }
        } catch (Exception invalid) {
            log.warn("Didit webhook rejected environment={} stage={} httpStatus=401", properties.environment(), rejectionStage);
            throw new SecurityException("Invalid Didit webhook signature or envelope");
        }
        if (!"status.updated".equals(payload.path("webhook_type").asText())) return;
        if (!properties.workflowId().equals(payload.path("workflow_id").asText())) {
            log.warn("Didit webhook rejected environment={} stage=workflow httpStatus=401", properties.environment());
            throw new SecurityException("Unexpected Didit workflow");
        }
        JsonNode statusNode = payload.path("status");
        if (!statusNode.isTextual() || KycStatus.normalizeDidit(statusNode.asText()).isEmpty()) {
            // Payload hỏng cấu trúc (thiếu status, null, sai kiểu, rỗng) → 400, không đổi trạng thái KYC.
            log.warn("Didit webhook rejected environment={} stage=status reason=missing_or_invalid_type httpStatus=400",
                    properties.environment());
            throw new InvalidWebhookPayloadException("Didit webhook thiếu status hoặc status sai kiểu");
        }
        String status;
        try {
            status = KycStatus.fromDidit(statusNode.asText()).name();
        } catch (DiditException unknownStatus) {
            // Đã ký hợp lệ nhưng status chưa nhận diện được (Didit có thể thêm giá trị mới):
            // 503 để Didit gửi lại, không mất event KYC; không đổi trạng thái KYC nào.
            log.warn("Didit webhook deferred environment={} reason=unknown_status statusLength={} httpStatus=503",
                    properties.environment(), statusNode.asText().length());
            throw new IllegalStateException("Unrecognized Didit status");
        }
        long eventTime = payload.path("created_at").asLong(-1);
        if (eventTime < 0 || eventTime > clock.instant().getEpochSecond() + 300) {
            throw new SecurityException("Invalid Didit event time");
        }
        String documentHash = null;
        if ("live".equals(properties.environment()) && "APPROVED".equals(status)) {
            String number = payload.path("decision").path("id_verifications").path(0).path("document_number").asText();
            documentHash = DocumentHash.of(number, properties.documentHmacKey());
            if (documentHash == null) throw new IllegalStateException("Verified document details are not available yet");
        }
        if (!sessions.update(payload.path("session_id").asText(), properties.environment(),
                status, Instant.ofEpochSecond(eventTime), documentHash)) {
            // Session creation may still be attaching the provider identifier. Ask Didit to retry.
            log.warn("Didit webhook deferred environment={} reason=session_not_attached httpStatus=503", properties.environment());
            throw new IllegalStateException("KYC session is not available yet");
        }
        log.info("Didit webhook acknowledged environment={} status={} httpStatus=204", properties.environment(), status);
    }

    private boolean matches(Mac mac, byte[] bytes, String signature) {
        if (signature == null || !signature.matches("[a-fA-F0-9]{64}")) return false;
        return MessageDigest.isEqual(mac.doFinal(bytes), HexFormat.of().parseHex(signature));
    }

    private Object canonicalize(JsonNode value) {
        if (value.isObject()) {
            var sorted = new TreeMap<String, Object>();
            value.properties().forEach(field -> sorted.put(field.getKey(), canonicalize(field.getValue())));
            return sorted;
        }
        if (value.isArray()) {
            var items = new ArrayList<Object>();
            value.forEach(item -> items.add(canonicalize(item)));
            return items;
        }
        if (value.isFloatingPointNumber()) {
            var decimal = value.decimalValue().stripTrailingZeros();
            return decimal.scale() <= 0 ? decimal.toBigIntegerExact() : decimal;
        }
        return value;
    }
}
