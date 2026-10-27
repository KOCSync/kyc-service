# kyc-service

Microservice xác thực **KYC (Know Your Customer)** — kiểm tra CCCD + selfie
qua **Didit Standalone API** (ID Verification + Face Match) cho KOC trước khi
được nhận campaign. Chỉ có internal API (gate `X-Internal-Secret`), không có
endpoint public — facade koc-service gọi.

Spring Boot 3.5.3 · JDK 21 · PostgreSQL 16 · cấu trúc hexagonal 4 module
(`api` / `core` / `infra` / `apps`).

> **Thiết kế tối thiểu PII:** không lưu ảnh CCCD/selfie sau khi verify; chỉ giữ
> `documentHash` (HMAC-SHA256 của số CCCD), trạng thái + audit log từng bước.
> Hash đối chiếu **số CCCD khai báo** (lấy từ koc-service, dạng hash) với
> **số CCCD được Didit verify** — không ai sửa được số CCCD sau khi verified.

## Cổng & dịch vụ lân cận

| Service | Port | DB |
|---|---|---|
| identity-service | 8081 | identity_db |
| business-service | 8086 | business_db |
| koc-service | 8087 | koc_db |
| kyc-service | **8088** | kyc_db |
| notification-service | 8089 | notification_db |

## Chạy local

```powershell
# 1. Yêu cầu: JDK 21, PostgreSQL 16 (db "kyc_db")
# 2. Biến môi trường — copy .env.example -> .env rồi điền (.env KHÔNG commit)
#    bắt buộc: DIDIT_API_KEY (>=16 ký tự, fail-fast),
#              KYC_INTERNAL_SECRET (verifier internal endpoint),
#              KYC_DOCUMENT_HMAC_KEY (băm số CCCD),
#              KOC_INTERNAL_SECRET (gọi koc lấy tax-id hash)

# 3. Build
.\gradlew.bat build

# 4. Chạy (hoặc start-kyc.bat ngoài repo)
java -jar apps\build\libs\kyc-service.jar
```

- **JPA `ddl-auto: update`** tự tạo bảng `kyc_verifications`, `kyc_audit_logs`
  (service mới, chưa dùng Liquibase).
- JWKS verify token từ `identity-service` (`/.well-known/jwks.json`).

## API (Swagger: `/swagger-ui.html`)

Toàn bộ endpoint nằm dưới `/api/v1/internal/**` — **không JWT**, xác thực bằng
header `X-Internal-Secret` (so sánh constant-time, fail-fast khi thiếu secret).

### Verify — `POST /api/v1/internal/verifications`

koc-service gọi khi KOC bắt đầu phiên KYC — gửi ảnh CCCD (mặt trước + tuỳ chọn
mặt sau) + selfie:

```
POST /api/v1/internal/verifications   (multipart/form-data)
X-Internal-Secret: ...

  kocId=<uuid>                  (bắt buộc)
  userId=<uuid>                 (tuỳ chọn — trace về identity)
  front_image=@cccd-front.jpg   (<= 10MB, bắt buộc)
  back_image=@cccd-back.jpg     (<= 10MB, tuỳ chọn)
  selfie_image=@selfie.jpg      (<= 5MB, bắt buộc)

→ 200 { "kocId": "...", "status": "VERIFIED", "decisionSummary": "...",
        "documentHash": "..." }
```

Flow: tạo session — băm số CCCD khai báo — gọi Didit ID Verification (đọc số
CCCD từ ảnh) — so khớp hash — gọi Didit Face Match selfie vs ảnh CCCD — chốt
trạng thái + audit log. Mỗi bước đều ghi `kyc_audit_logs`.

### Đọc trạng thái — `GET /api/v1/internal/records/{kocId}`

koc-service dùng để gate (BR-0.1: phải `VERIFIED` mới confirm hồ sơ/campaign):

```
GET /api/v1/internal/records/{kocId}
X-Internal-Secret: ...

→ 200 { "kocId": "...", "status": "VERIFIED", "decisionSummary": "...",
        "documentHash": "..." }
→ record chưa có:	status/summary/hash = null
```

| Lỗi | HTTP | Ý nghĩa |
|---|---|---|
| `403` | sai/thiếu `X-Internal-Secret` |
| `400` | thiếu kocId/ảnh bắt buộc, ảnh vượt multipart limit (12MB/file, 25MB request) |
| `500` | Didit API lỗi/timeout → rollback session, trả `PENDING` lại |

## Trạng thái KYC

```
PENDING ──► VERIFIED   (Face Match PASS/NORISK + hash khớp)
   │    ──► REJECTED    (Didit FAIL hoặc hash CCCD không khớp)
   └    ──► EXPIRED     (dự phòng — session timeout)
```

## Kiến trúc — hexagonal

```
core/    domain: KycVerification, KycStatus, KycAuditLog, DocumentHash (HMAC-SHA256)
         port.in:  ManageKycSessionUseCase (verify), GetKycQuery (status)
         port.out: DiditGatewayPort (ID+face match), KycSessionRepositoryPort,
                   KycAuditLogPort, TaxIdHashPort (gọi koc)
infra/   persistence: JPA kyc_verifications + kyc_audit_logs
         didit:  DiditClientAdapter (Standalone API)
         koc:    KocTaxIdHashAdapter (internal koc, lấy tax-id dạng hash)
api/     InternalKycController + SecurityConfig + GlobalExceptionHandler
apps/    KycApplication + UseCaseConfig + application.yml
```

## Kiểm thử

```powershell
.\gradlew.bat test        # unit tests: KycSessionServiceVerifyTest,
                          #   KycStatusTest, DocumentHashTest
```

- `KycSessionServiceVerifyTest`: fake Didit + fake repo — face match
  PASS/NORISK → VERIFIED, face fail → REJECTED, Didit lỗi → rollback.
- `DocumentHashTest`: HMAC ổn định/khác key khác kết quả, không lộ plaintext.

## Bảo mật

- **`X-Internal-Secret`** — mỗi service một env riêng, so sánh constant-time
  (`MessageDigest.isEqual`); thiếu secret khi khởi động → fail-fast
- **Tối thiểu PII** — ảnh không lưu DB; chỉ `documentHash` + status + audit log
- **`DocumentHash`** — HMAC-SHA256, key từ `KYC_DOCUMENT_HMAC_KEY` (env only)
- **Didit api-key** — env `DIDIT_API_KEY` only, `>= 16` ký tự, fail-fast
- `.env` nằm ngoài git (`.gitignore`); repo chỉ chứa `.env.example`
