package com.influencer.kyc.api.web;

import com.influencer.kyc.core.application.port.in.HostedKycWebhookUseCase;
import com.influencer.kyc.core.domain.exception.InvalidWebhookPayloadException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;

@RestController
public class DiditWebhookController {
    private final ObjectProvider<HostedKycWebhookUseCase> webhook;
    public DiditWebhookController(ObjectProvider<HostedKycWebhookUseCase> webhook) { this.webhook = webhook; }

    @PostMapping("/api/v1/kyc/webhooks/didit")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void receive(HttpServletRequest request,
                        @RequestHeader(value = "X-Signature", required = false) String signature,
                        @RequestHeader(value = "X-Signature-V2", required = false) String signatureV2,
                        @RequestHeader(value = "X-Timestamp", required = false) String timestamp) throws IOException {
        var handler = webhook.getIfAvailable();
        if (handler == null) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        byte[] raw = request.getInputStream().readNBytes(2_000_001);
        if (raw.length > 2_000_000) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        try {
            handler.acceptSigned(raw, signature, signatureV2, timestamp);
        } catch (SecurityException rejected) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        } catch (InvalidWebhookPayloadException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, invalid.getMessage());
        } catch (IllegalStateException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }
    }
}
