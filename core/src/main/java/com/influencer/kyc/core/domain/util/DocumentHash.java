package com.influencer.kyc.core.domain.util;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;

/**
 * Đối chiếu CCCD khai báo (tax profile ở koc-service) với CCCD đã xác thực qua
 * Didit mà KHÔNG lưu số plaintext — chỉ lưu HMAC-SHA256 (key = KYC_DOCUMENT_HMAC_KEY).
 */
public final class DocumentHash {

    private DocumentHash() {
    }

    /** Chuẩn hóa số/giấy tờ: bỏ space, '-', trim, uppercase. */
    public static String normalize(String value) {
        if (value == null) {
            return null;
        }
        return value.replace(" ", "").replace("-", "").trim().toUpperCase();
    }

    /**
     * HMAC-SHA256 (hex) của giá trị đã normalize.
     * Key rỗng = fail-fast {@link IllegalStateException} — không hash mờ ám.
     * Trả null nếu value rỗng (không có gì để hash).
     */
    public static String hmacSha256(String normalizedValue, String key) {
        if (normalizedValue == null || normalizedValue.isBlank()) {
            return null;
        }
        if (key == null || key.isBlank()) {
            throw new IllegalStateException(
                    "KYC_DOCUMENT_HMAC_KEY is required to hash document numbers");
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] raw = mac.doFinal(normalizedValue.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(raw.length * 2);
            for (byte b : raw) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16))
                        .append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Không tính được HMAC-SHA256", e);
        }
    }

    /** Convenience: normalize + hash một lượt. */
    public static String of(String rawValue, String key) {
        return hmacSha256(normalize(rawValue), key);
    }
}
