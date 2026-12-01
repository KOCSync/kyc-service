package com.influencer.kyc.core.application.port.out;

import java.util.List;

/**
 * Outbound gọi Didit Verification API — adapter duy nhất
 * `infra/didit/DiditClientAdapter` (file DUY NHẤT chứa header/URL gọi Didit).
 *
 * <p>Standalone APIs (không webhook, không hosted session): ID Verification +
 * Face Match — đồng bộ, mỗi call 200 là xong.</p>
 */
public interface DiditGatewayPort {

    /**
     * Một dòng per-feature trong decisionSummary (render cho client).
     *
     * @param featureKey id_verifications hoặc face_matches (2 feature theo yêu cầu KYC)
     */
    record FeatureOutcome(String featureKey, String status, Integer score, String nodeId) {
    }

    /**
     * Gộp kết quả 2 standalone call thành snapshot cho applyDecision.
     *
     * @param documentNumber số giấy tờ OCR từ id-verification — chỉ dùng để
     *                       tính HMAC so với tax khai báo, KHÔNG log/luu plaintext
     *                       (null nếu Didit khong tra ve)
     */
    record DecisionSnapshot(String diditStatus, List<FeatureOutcome> features,
                            String documentNumber) {
    }

    /**
     * POST /v3/id-verification/ (multipart, save_api_request=false — anh tra ve
     * inline base64, khong luu tren Didit): OCR + fraud check CCCD.
     *
     * @param portraitBase64 anh chan dung cat tu CCCD (base64 JPEG) — luu vao DB
     *                       lam ref cho face-match/payment; null neu khong phat
     *                       hien duoc
     */
    record IdVerificationResult(String status, String documentNumber,
                                String portraitBase64, List<String> warnings) {
    }

    /**
     * POST /v3/face-match/ (multipart): so khop selfie voi anh chan dung tham chieu.
     *
     * @param refPortraitBase64 chan dung base64 (lay tu IdVerificationResult hoac
     *                          da luu trong DB — Didit chi nhan ref_image file)
     * @param score diem tuong dong 0–100, null neu khong cham duoc
     */
    record FaceMatchResult(String status, Double score, List<String> warnings) {
    }

    IdVerificationResult verifyIdDocument(byte[] frontImage, byte[] backImage);

    FaceMatchResult matchFace(byte[] selfieImage, String refPortraitBase64);

    FaceMatchResult checkLiveness(byte[] selfieImage);
}
