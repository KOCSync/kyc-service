package com.influencer.kyc.api.web;

import com.influencer.kyc.api.web.dto.KycRecordResponse;
import com.influencer.kyc.core.application.port.in.GetKycQuery;
import com.influencer.kyc.core.application.port.in.KycStatusView;
import com.influencer.kyc.core.application.port.in.ManageKycSessionUseCase;
import com.influencer.kyc.core.domain.model.KycStatus;
import com.influencer.kyc.core.domain.exception.OperationNotPermittedException;
import com.influencer.kyc.core.domain.model.KycVerification;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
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
    private final ManageKycSessionUseCase manageUseCase;
    private final GetKycQuery getQuery;

    public InternalKycController(@Value("${app.internal.secret}") String internalSecret,
                                 ManageKycSessionUseCase manageUseCase,
                                 GetKycQuery getQuery) {
        if (internalSecret == null || internalSecret.isEmpty()) {
            // Fail-fast: thiếu secret thì internal endpoint mở toang — không cho khởi động.
            throw new IllegalStateException(
                    "app.internal.secret (KYC_INTERNAL_SECRET) is required for internal endpoints");
        }
        this.internalSecret = internalSecret.getBytes(StandardCharsets.UTF_8);
        this.manageUseCase = manageUseCase;
        this.getQuery = getQuery;
    }

    @PostMapping("/verifications")
    public KycRecordResponse verify(
            @RequestParam("kocId") UUID kocId,
            @RequestParam(value = "userId", required = false) UUID userId,
            @RequestParam("front_image") MultipartFile frontImage,
            @RequestParam(value = "back_image", required = false) MultipartFile backImage,
            @RequestParam("selfie_image") MultipartFile selfieImage,
            @RequestHeader(name = "X-Internal-Secret", required = false) String secret)
            throws IOException {
        assertSecret(secret);
        KycVerification verification = manageUseCase.verify(kocId, userId,
                frontImage.getBytes(),
                backImage == null ? null : backImage.getBytes(),
                selfieImage.getBytes());
        return new KycRecordResponse(verification.getKocId(), verification.getStatus(),
                verification.getDecisionSummary(), verification.getDocumentHash());
    }

    @GetMapping("/records/{kocId}")
    public KycRecordResponse record(
            @PathVariable UUID kocId,
            @RequestHeader(name = "X-Internal-Secret", required = false) String secret) {
        assertSecret(secret);
        KycStatusView view = getQuery.getStatus(kocId);
        return new KycRecordResponse(kocId,
                toStatus(view),
                view == null ? null : view.decisionSummary(),
                view == null ? null : view.documentHash());
    }

    /** Parse KycStatus từ String trong view — null nếu chưa verify. */
    private static KycStatus toStatus(KycStatusView view) {
        if (view == null || view.status() == null) {
            return null;
        }
        try {
            return KycStatus.valueOf(view.status());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** So sánh không theo thời gian (constant-time) để không dò được secret qua timing. */
    private void assertSecret(String secret) {
        if (secret == null
                || !MessageDigest.isEqual(internalSecret, secret.getBytes(StandardCharsets.UTF_8))) {
            throw new OperationNotPermittedException("Invalid internal secret");
        }
    }
}
