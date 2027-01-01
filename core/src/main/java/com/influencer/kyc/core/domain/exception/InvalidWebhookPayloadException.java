package com.influencer.kyc.core.domain.exception;

/**
 * Webhook đã qua kiểm chữ ký/envelope nhưng nội dung nghiệp vụ không hợp lệ
 * (vd. status Didit thiếu, null, sai kiểu hoặc rỗng) — api layer map → 400,
 * không đổi trạng thái KYC nào.
 */
public class InvalidWebhookPayloadException extends DomainException {

    public InvalidWebhookPayloadException(String message) {
        super(message);
    }
}
