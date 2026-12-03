package com.influencer.kyc.api.web;

import com.influencer.kyc.api.web.dto.KycRecordResponse;
import com.influencer.kyc.core.domain.exception.OperationNotPermittedException;
import com.influencer.kyc.core.application.service.HostedKycService;
import com.influencer.kyc.core.application.port.out.HostedKycPort;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

/**
 * Internal API DUY NHẤT của kyc-service — facade koc-service gọi
 * (không JWT, chỉ {@code X-Internal-Secret} constant-time):
 * POST /internal/verifications — verify CCCD + selfie (multipart);
 * GET  /internal/records/{kocId} — đọc status + documentHash cho
 * aggregate gate BR-0.1 / KocProfileResponse / tax check.
 */
@RestController
@RequestMapping("/api/v1/internal")
public class InternalKycController {

    private final byte[] internalSecret;
    private final ObjectProvider<HostedKycService> hosted;

    public InternalKycController(@Value("${app.internal.secret}") String internalSecret,
                                 ObjectProvider<HostedKycService> hosted) {
        if (internalSecret == null || internalSecret.isEmpty()) {
            // Fail-fast: thiếu secret thì internal endpoint mở toang — không cho khởi động.
            throw new IllegalStateException(
                    "app.internal.secret (KYC_INTERNAL_SECRET) is required for internal endpoints");
        }
        this.internalSecret = internalSecret.getBytes(StandardCharsets.UTF_8);
        this.hosted = hosted;
    }

    @PostMapping("/verifications")
    public KycRecordResponse verify(
            @RequestHeader(name = "X-Internal-Secret", required = false) String secret) {
        assertSecret(secret);
        throw new OperationNotPermittedException("Vui lòng dùng phiên xác minh danh tính Didit.");
    }

    @PostMapping("/sessions/{kocId}")
    public HostedKycPort.Session start(@PathVariable UUID kocId,
            @RequestHeader(name = "X-Internal-Secret", required = false) String secret) {
        assertSecret(secret);
        var service = hosted.getIfAvailable();
        if (service == null) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        return service.start(kocId);
    }

    @GetMapping("/records/{kocId}")
    public KycRecordResponse record(
            @PathVariable UUID kocId,
            @RequestHeader(name = "X-Internal-Secret", required = false) String secret) {
        assertSecret(secret);
        var service = hosted.getIfAvailable();
        var session = service == null ? java.util.Optional.<HostedKycPort.Session>empty() : service.get(kocId);
        return new KycRecordResponse(kocId, session.map(value -> service.effectiveStatus(value)).orElse("NOT_STARTED"),
                null, session.map(HostedKycPort.Session::documentHash).orElse(null));
    }

    private void assertSecret(String secret) {
        if (secret == null
                || !MessageDigest.isEqual(internalSecret, secret.getBytes(StandardCharsets.UTF_8))) {
            throw new OperationNotPermittedException("Invalid internal secret");
        }
    }
}
