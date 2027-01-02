package com.influencer.kyc.infra.didit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.influencer.kyc.core.application.port.out.HostedKycProviderPort;
import com.influencer.kyc.core.domain.exception.HostedKycUnavailableException;
import com.influencer.kyc.core.domain.model.DiditStatusMapper;
import com.influencer.kyc.core.domain.model.KycStatus;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.http.MediaType;

@Component
@ConditionalOnProperty(name = "app.didit.hosted.enabled", havingValue = "true")
public class HostedKycProvider implements HostedKycProviderPort {
    private static final Logger log = LoggerFactory.getLogger(HostedKycProvider.class);
    private static final ObjectWriter SESSION_JSON = new ObjectMapper().writer();
    private static final Set<String> VALIDATION_FIELDS = Set.of("workflow_id", "vendor_data", "callback",
            "callback_method", "session_expiration_time", "language", "metadata", "sandbox_scenario");
    private final RestClient client;
    private final RestClient workflowDiagnosticsClient;
    private final HostedKycProperties properties;
    private final Clock clock;

    public HostedKycProvider(DiditProperties api, HostedKycProperties properties, Clock clock) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(10));
        factory.setReadTimeout(Duration.ofSeconds(20));
        client = RestClient.builder().baseUrl(api.baseUrl()).defaultHeader("x-api-key", api.apiKey())
                .requestFactory(factory).build();
        var diagnosticsFactory = new SimpleClientHttpRequestFactory();
        diagnosticsFactory.setConnectTimeout(Duration.ofSeconds(2));
        diagnosticsFactory.setReadTimeout(Duration.ofSeconds(2));
        workflowDiagnosticsClient = client.mutate().requestFactory(diagnosticsFactory).build();
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    public Created create(UUID reservationId) {
        try {
            byte[] payload = SESSION_JSON.writeValueAsBytes(Map.of(
                    "workflow_id", properties.workflowId(),
                    "vendor_data", reservationId.toString(),
                    "callback", properties.callbackUrl(),
                    "callback_method", "initiator",
                    "language", "vi"));
            // Send the complete JSON as a fixed-length body to avoid chunked transfer.
            var body = client.post().uri("/v3/session/")
                    .contentType(MediaType.APPLICATION_JSON).contentLength(payload.length)
                    .body(payload).retrieve().body(JsonNode.class);
            if (body == null) throw new IllegalStateException();
            if (body.hasNonNull("vendor_data") && !reservationId.toString().equals(body.path("vendor_data").asText())) {
                throw new IllegalStateException();
            }
            if (body.hasNonNull("workflow_id") && !properties.workflowId().equals(body.path("workflow_id").asText())) {
                throw new IllegalStateException();
            }
            String sessionId = body.path("session_id").asText();
            UUID.fromString(sessionId);
            String url = verificationUrl(body.path("url").asText());
            // Workflow owns the lifetime. Persist the provider's actual expiry, never invent 28 days.
            Instant expires = Instant.parse(body.path("expires_at").asText());
            if (!expires.isAfter(clock.instant())) throw new IllegalStateException();
            log.info("Didit session created environment={} reservation={} session={}",
                    properties.environment(), reservationId, sessionId);
            return new Created(sessionId, url, expires);
        } catch (JsonProcessingException failure) {
            log.warn("Didit session request could not be encoded environment={} reservation={}",
                    properties.environment(), reservationId);
            throw new HostedKycUnavailableException();
        } catch (RuntimeException failure) {
            // Provider exceptions may include personal details or a signed session URL.
            int status = failure instanceof RestClientResponseException http ? http.getStatusCode().value() : 0;
            List<String> fields = rejectedFields(failure);
            log.warn("Didit create failed environment={} reservation={} httpStatus={} failureType={} rejectedFields={}",
                    properties.environment(), reservationId, status, failure.getClass().getSimpleName(), fields);
            if (fields.contains("workflow_id")) {
                logWorkflowAccess(reservationId, workflowRejectionReason(failure));
            }
            throw new HostedKycUnavailableException();
        }
    }

    private void logWorkflowAccess(UUID reservationId, WorkflowEvidence evidence) {
        String applicationId = safeIdentifier(properties.applicationId());
        String workflowId = safeIdentifier(properties.workflowId());
        int lookupStatus = 0;
        if (!"invalid".equals(workflowId)) {
            try {
                // Probe with the same key as session creation. Reading a workflow can require a separate scope.
                lookupStatus = workflowDiagnosticsClient.get().uri("/v3/workflows/{id}/", workflowId)
                        .retrieve().toBodilessEntity().getStatusCode().value();
            } catch (RestClientResponseException response) {
                lookupStatus = response.getStatusCode().value();
            } catch (RuntimeException ignored) {
                // Zero means no usable HTTP response. Preserve the original session creation error.
            }
        }
        log.warn("Didit workflow diagnostic environment={} reservation={} applicationId={} workflowId={} lookupHttpStatus={} workflowRejection={} providerCode={} workflowMessage={} createRequestId={}",
                properties.environment(), reservationId, applicationId, workflowId, lookupStatus, evidence.reason(),
                evidence.code(), evidence.message(), evidence.requestId());
    }

    private record WorkflowEvidence(String reason, String code, String message, String requestId) {}

    private static WorkflowEvidence workflowRejectionReason(RuntimeException failure) {
        var http = (RestClientResponseException) failure; // rejectedFields only accepts HTTP 400
        String requestId = http.getResponseHeaders() == null ? null : http.getResponseHeaders().getFirst("X-Request-ID");
        String reference = safeRequestId(requestId);
        try {
            JsonNode body = http.getResponseBodyAs(JsonNode.class);
            if ("-".equals(reference) && body != null) reference = safeRequestId(body.path("request_id").asText());
            JsonNode field = workflowError(body, 0);
            if (field != null && field.isArray() && !field.isEmpty()) field = field.get(0);
            if (field != null) {
                String message = field.isTextual() ? field.asText() : field.path("message").asText(field.path("msg").asText(field.path("detail").asText("")));
                String code = field.path("code").asText(field.path("type").asText(body.path("code").asText("")));
                String safeCode = filteredWords(code.replace('_', ' '));
                return new WorkflowEvidence(classifyWorkflow((code + " " + message).toLowerCase(Locale.ROOT).replace('_', ' ')),
                        safeCode, filteredWords(message), reference);
            }
        } catch (RuntimeException ignored) {
            // The request reference remains available even for an unfamiliar response format.
        }
        return new WorkflowEvidence("UNCLASSIFIED", "-", "-", reference);
    }

    private static JsonNode workflowError(JsonNode node, int depth) {
        if (node == null || !node.isContainerNode() || depth > 4) return null;
        if (node.has("workflow_id")) return node.get("workflow_id");
        for (String key : List.of("field", "parameter", "loc")) {
            JsonNode location = node.path(key);
            if ("workflow_id".equals(location.asText())) return node;
            for (JsonNode item : location) if ("workflow_id".equals(item.asText())) return node;
        }
        int inspected = 0;
        for (JsonNode child : node) {
            if (++inspected > 20) break;
            JsonNode found = workflowError(child, depth + 1);
            if (found != null) return found;
        }
        return null;
    }

    // Output only known validation vocabulary. Unknown words, values and URLs never reach the log.
    private static final Set<String> VOCABULARY = Set.of(("workflow workflow_id application account sandbox live version published unpublished " +
            "draft archived inactive active disabled enabled valid invalid uuid required missing field choice found not no " +
            "for this the is a an does exist belong to has access denied permission allowed available unavailable " +
            "limit exceeded validation error type value unknown insufficient credits balance unsupported plan " +
            "string parsing input should be selected configured environment only in with your id").split(" "));

    private static String filteredWords(String value) {
        if (value.isBlank()) return "-";
        return java.util.Arrays.stream(value.toLowerCase(Locale.ROOT).split("\\s+", 33)).limit(32)
                .map(word -> word.replaceFirst("[.,:;]$", ""))
                .map(word -> VOCABULARY.contains(word) ? word : "[redacted]")
                .collect(java.util.stream.Collectors.joining(" "));
    }

    private static String classifyWorkflow(String reason) {
        // Report only fixed categories. The provider response can contain sensitive values.
        if (reason.contains("not published") || reason.contains("no published") || reason.contains("unpublished")) {
            return "NOT_PUBLISHED";
        }
        if (reason.contains("archived") || reason.contains("inactive") || reason.contains("not active")) {
            return "INACTIVE";
        }
        if (reason.contains("permission") || reason.contains("access denied")
                || reason.contains("not allowed") || reason.contains("does not belong")) {
            return "ACCESS_DENIED";
        }
        if (reason.contains("not found") || reason.contains("does not exist")
                || reason.contains("not a valid choice")) {
            return "NOT_FOUND_OR_INVALID_CHOICE";
        }
        if (reason.contains("not a valid uuid") || reason.contains("invalid uuid")) return "INVALID_UUID";
        return "UNCLASSIFIED";
    }

    private static String safeRequestId(String value) {
        if (value == null) return "-";
        if (value.matches("req_[A-Za-z0-9]{16,40}")) return value;
        return "invalid".equals(safeIdentifier(value)) ? "-" : value;
    }

    private static String safeIdentifier(String value) {
        return value != null && value.matches("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                ? value : "invalid";
    }

    @Override
    public Created recover(UUID reservationId) {
        try {
            // Exact vendor_data filter spans workflow versions. Never follow a provider-supplied next URL.
            JsonNode page = client.get().uri(builder -> builder.path("/v3/sessions/")
                    .queryParam("vendor_data", reservationId.toString())
                    .queryParam("workflow_id", properties.workflowId()).queryParam("limit", 2).build())
                    .retrieve().body(JsonNode.class);
            if (page == null || !page.path("results").isArray() || !page.path("count").isIntegralNumber()
                    || !page.has("next") || !page.path("next").isNull()
                    || page.path("results").size() > 1 || page.path("count").asInt() != page.path("results").size()) {
                throw new IllegalStateException();
            }
            if (page.path("results").isEmpty()) {
                // Didit deduplicates unfinished sessions by vendor_data on the configured workflow.
                // Keep this reservation ID even if the retry response is lost again.
                log.info("Didit recovery lookup empty environment={} reservation={}", properties.environment(), reservationId);
                return create(reservationId);
            }
            JsonNode match = page.path("results").get(0);
            if (!reservationId.toString().equals(match.path("vendor_data").asText())) throw new IllegalStateException();
            String sessionId = match.path("session_id").asText();
            UUID.fromString(sessionId);
            JsonNode remote = decision(sessionId, reservationId);
            Instant expires = Instant.parse(remote.path("expires_at").asText());
            // Bộ so khớp chung với webhook/đối soát; status lạ → không khôi phục (503 cho client thử lại).
            KycStatus mapped = DiditStatusMapper.tryMap(remote.path("status").asText())
                    .orElseThrow(IllegalStateException::new);
            String status = mapped.name();
            Set<String> active = Set.of("NOT_STARTED", "IN_PROGRESS", "AWAITING_USER", "RESUBMITTED");
            // Recovery only restores the link. Final decisions come from a validated webhook
            // or the daily reconciliation job (HostedKycReconciliationService), never from here.
            boolean expiredActiveLink = active.contains(status) && !expires.isAfter(clock.instant());
            String url = active.contains(status) && !expiredActiveLink ? verificationUrl(remote.path("session_url").asText()) : null;
            String restoredStatus = expiredActiveLink ? "EXPIRED"
                    : active.contains(status) || Set.of("EXPIRED", "ABANDONED", "KYC_EXPIRED").contains(status)
                    ? status : "AWAITING_WEBHOOK";
            log.info("Didit session recovered environment={} reservation={} session={} status={}",
                    properties.environment(), reservationId, sessionId, restoredStatus);
            return new Created(sessionId, url, expires, restoredStatus);
        } catch (HostedKycUnavailableException alreadySanitized) {
            throw alreadySanitized;
        } catch (RuntimeException failure) {
            int status = failure instanceof RestClientResponseException http ? http.getStatusCode().value() : 0;
            log.warn("Didit recovery failed environment={} reservation={} httpStatus={} failureType={} rejectedFields={}",
                    properties.environment(), reservationId, status, failure.getClass().getSimpleName(), rejectedFields(failure));
            throw new HostedKycUnavailableException();
        }
    }

    /** GET /v3/session/{id}/decision/ + kiểm session/vendor_data/workflow/application/environment khớp cấu hình. */
    private JsonNode decision(String sessionId, UUID reservationId) {
        JsonNode remote = client.get().uri("/v3/session/{id}/decision/", sessionId).retrieve().body(JsonNode.class);
        if (remote == null || !sessionId.equals(remote.path("session_id").asText())
                || !reservationId.toString().equals(remote.path("vendor_data").asText())
                || !properties.workflowId().equals(remote.path("workflow_id").asText())
                || (remote.hasNonNull("application_id") && !properties.applicationId().equals(remote.path("application_id").asText()))
                || (remote.hasNonNull("environment") && !properties.environment().equals(remote.path("environment").asText()))) {
            throw new IllegalStateException();
        }
        return remote;
    }

    @Override
    public RemoteDecision fetchDecision(String sessionId, UUID reservationId) {
        try {
            UUID.fromString(sessionId);
            JsonNode remote = decision(sessionId, reservationId);
            JsonNode idv = remote.path("id_verifications").path(0);
            if (idv.isMissingNode()) idv = remote.path("decision").path("id_verifications").path(0);
            String documentNumber = idv.path("document_number").isTextual() ? idv.path("document_number").asText() : null;
            return new RemoteDecision(sessionId, remote.path("status").isTextual() ? remote.path("status").asText() : null,
                    documentNumber);
        } catch (RuntimeException failure) {
            // Không log body/URL: phản hồi Didit có thể chứa dữ liệu cá nhân.
            int status = failure instanceof RestClientResponseException http ? http.getStatusCode().value() : 0;
            log.warn("Didit decision lookup failed environment={} session={} httpStatus={} failureType={}",
                    properties.environment(), sessionId, status, failure.getClass().getSimpleName());
            throw new HostedKycUnavailableException();
        }
    }

    private String verificationUrl(String value) {
        URI url = URI.create(value);
        if (!"https".equals(url.getScheme()) || !"verify.didit.me".equals(url.getHost())
                || url.getUserInfo() != null || (url.getPort() != -1 && url.getPort() != 443)) {
            throw new IllegalStateException();
        }
        return url.toString();
    }

    private List<String> rejectedFields(RuntimeException failure) {
        var fields = new TreeSet<String>();
        if (failure instanceof RestClientResponseException http && http.getStatusCode().value() == 400) {
            try {
                collectValidationFields(http.getResponseBodyAs(JsonNode.class), fields, 0);
            } catch (RuntimeException ignored) {
                // Malformed or unstructured errors stay redacted; never fall back to the raw body.
            }
        }
        return List.copyOf(fields);
    }

    private void collectValidationFields(JsonNode node, Set<String> fields, int depth) {
        if (node == null || depth > 4) return;
        if (node.isArray()) {
            for (int i = 0; i < Math.min(node.size(), 20); i++) collectValidationFields(node.get(i), fields, depth + 1);
        } else if (node.isObject()) {
            var entries = node.fields();
            for (int i = 0; entries.hasNext() && i < 20; i++) {
                var entry = entries.next();
                if (VALIDATION_FIELDS.contains(entry.getKey())) fields.add(entry.getKey());
                // Support structured field/loc errors without logging their messages or supplied values.
                if (Set.of("field", "parameter", "loc").contains(entry.getKey())) {
                    JsonNode location = entry.getValue();
                    if (location.isTextual() && VALIDATION_FIELDS.contains(location.asText())) fields.add(location.asText());
                    if (location.isArray()) {
                        for (JsonNode value : location) {
                            if (value.isTextual() && VALIDATION_FIELDS.contains(value.asText())) fields.add(value.asText());
                        }
                    }
                }
                collectValidationFields(entry.getValue(), fields, depth + 1);
            }
        }
    }
}
