package com.influencer.kyc.infra.didit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencer.kyc.core.application.port.out.DiditGatewayPort;
import com.influencer.kyc.core.domain.exception.DiditException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.MediaType;
import org.springframework.http.client.BufferingClientHttpRequestFactory;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.function.Consumer;

/**
 * HTTP client Didit Standalone APIs - FILE DUY NHAT trong codebase goi
 * `verification.didit.me` (base-url lay tu config, header `x-api-key` khong log).
 *
 * <p>2 feature: ID Verification (CCCD) + Face Match. Ca 2 dong bo, multipart.
 * save_api_request=false -> anh portrait tra ve inline base64 (khong luu tren
 * Didit) - luu vao DB de face-match/payment sau nay. Timeout: connect 10s,
 * read 30s (OCR co the cham).</p>
 *
 * <p>Dung MultipartBodyBuilder (Spring 6) chu ko dung MultiValueMap - da gap
 * loi Didit tra 400 "No file was submitted" khi gui qua RestClient bang
 * MultiValueMap.</p>
 *
 * <p>Anh/portrait KHONG BAO GIUO duoc log.</p>
 */
@Component
public class DiditClientAdapter implements DiditGatewayPort {

    private static final Logger log = LoggerFactory.getLogger(DiditClientAdapter.class);

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final DiditProperties properties;
    private final RestClient client;

    public DiditClientAdapter(DiditProperties properties) {
        this.properties = properties;
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(10));
        requestFactory.setReadTimeout(Duration.ofSeconds(30));
        this.client = RestClient.builder()
                .baseUrl(properties.baseUrl())
                .defaultHeader("x-api-key", properties.apiKey())
                // Buffer -> co Content-Length, khong gui chunked: server Django
                // huy file part khi nhan chunked (tra loi sai "No file was submitted").
                .requestFactory(new BufferingClientHttpRequestFactory(requestFactory))
                .build();
    }

    @Override
    public IdVerificationResult verifyIdDocument(byte[] frontImage, byte[] backImage) {
        if (frontImage == null || frontImage.length == 0) {
            throw new DiditException("Thieu anh mat truoc CCCD");
        }
        JsonNode idv = parse(postForm("/v3/id-verification/", builder -> {
            builder.part("front_image", multipartFile(frontImage, "front.jpg"));
            if (backImage != null && backImage.length > 0) {
                builder.part("back_image", multipartFile(backImage, "back.jpg"));
            }
            // false -> anh tra inline base64 (khong luu tren Didit, khong webhook)
            builder.part("save_api_request", "false");
        }), "id-verification/").path("id_verification");
        String status = textOrNull(idv, "status");
        if (status == null) {
            throw new DiditException("Didit id-verification khong tra ve status");
        }
        // portrait_image = anh chan dung da crop; khong co thi dung anh CCCD.
        String portrait = textOrNull(idv, "portrait_image");
        if (portrait == null) {
            portrait = textOrNull(idv, "front_image");
        }
        return new IdVerificationResult(status, textOrNull(idv, "document_number"),
                portrait, warnings(idv));
    }

    @Override
    public FaceMatchResult matchFace(byte[] selfieImage, String refPortraitBase64) {
        if (selfieImage == null || selfieImage.length == 0 || refPortraitBase64 == null) {
            throw new DiditException("Thieu anh selfie hoac anh chan dung tham chieu");
        }
        JsonNode fm = parse(postForm("/v3/face-match/", builder -> {
            builder.part("user_image", multipartFile(selfieImage, "selfie.jpg"));
            builder.part("ref_image", multipartFile(decodeBase64(refPortraitBase64), "portrait.jpg"));
        }), "face-match/").path("face_match");
        String status = textOrNull(fm, "status");
        if (status == null) {
            throw new DiditException("Didit face-match khong tra ve status");
        }
        return new FaceMatchResult(status, doubleOrNull(fm, "score"), warnings(fm));
    }

    @Override
    public FaceMatchResult checkLiveness(byte[] selfieImage) {
        if (selfieImage == null || selfieImage.length == 0) {
            throw new DiditException("Thiếu ảnh selfie để kiểm tra người thật");
        }
        JsonNode result = parse(postForm("/v3/passive-liveness/", builder -> {
                builder.part("user_image", multipartFile(selfieImage, "selfie.jpg"));
                builder.part("save_api_request", "false");
            }),
                "passive-liveness/").path("liveness");
        String status = textOrNull(result, "status");
        // Chỉ kiểm có status; Approved/Declined do KycSessionService quyết qua DiditStatusMapper.
        if (status == null) {
            throw new DiditException("Liveness không trả kết quả xác minh hợp lệ");
        }
        return new FaceMatchResult(status, doubleOrNull(result, "score"), warnings(result));
    }

    private static byte[] decodeBase64(String base64) {
        try {
            return Base64.getDecoder().decode(base64);
        } catch (IllegalArgumentException e) {
            throw new DiditException("Anh chan dung tham chieu khong phai base64 hop le");
        }
    }

    private static ByteArrayResource multipartFile(byte[] bytes, String filename) {
        // Filename bat buoc de Didit validate extension (jpg).
        return new ByteArrayResource(bytes) {
            @Override
            public String getFilename() {
                return filename;
            }
        };
    }

    private static List<String> warnings(JsonNode node) {
        List<String> out = new ArrayList<>();
        JsonNode arr = node.path("warnings");
        if (arr.isArray()) {
            for (JsonNode w : arr) {
                String risk = textOrNull(w, "risk");
                if (risk != null) {
                    out.add(risk);
                }
            }
        }
        return out;
    }

    private static Double doubleOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        return value.asDouble();
    }

    private String postForm(String path, Consumer<MultipartBodyBuilder> parts) {
        // Chi log path - KHONG log form (chua anh/portrait).
        log.info("Didit POST {}", path);
        MultipartBodyBuilder builder = new MultipartBodyBuilder();
        parts.accept(builder);
        try {
            return client.post()
                    .uri(path)
                    .body(builder.build())
                    .retrieve()
                    .body(String.class);
        } catch (RestClientResponseException e) {
            throw new DiditException("Didit API loi HTTP " + e.getStatusCode().value() + " tai " + path
                    + ": " + truncate(e.getResponseBodyAsString()),
                    e.getStatusCode().value());
        } catch (RestClientException e) {
            throw new DiditException("Didit API loi ket noi tai " + path + ": " + e.getMessage());
        }
    }

    private static String truncate(String value) {
        if (value == null) {
            return "";
        }
        return value.length() > 300 ? value.substring(0, 300) : value;
    }

    private static JsonNode parse(String json, String where) {
        if (json == null || json.isBlank()) {
            throw new DiditException("Didit tra ve body rong tai " + where);
        }
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new DiditException("Didit tra ve JSON khong hop le tai " + where);
        }
    }

    private static String textOrNull(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        String text = value.asText(null);
        return text == null || text.isBlank() ? null : text;
    }
}
