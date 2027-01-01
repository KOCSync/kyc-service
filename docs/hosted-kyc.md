# Hosted KYC Sandbox

KOCSync creates a Didit verification session for each KOC and environment.
Didit captures the documents and face. KOCSync stores the provider session ID,
environment, workflow status, reservation ID, timestamps and a temporary resume URL.
Live results also retain a keyed document hash for the existing tax-document match.
Webhook payloads are processed in memory. Images are captured in Didit's flow.

## Configuration

Use the KOCSync (Sandbox) application's API key in backend secret DIDIT_API_KEY.
Configure the remaining variables from .env.example. Put the signing secret of
the KOCSync Sandbox KYC webhook destination in DIDIT_WEBHOOK_SECRET.
The connector redacts this value. Retrieve it in the Didit console and place it
directly in the deployment secret.
The existing GitOps deployment reads backend secrets from kyc-secrets.
Configure all hosted variables there, restart the KYC deployment after updating
the secret, and keep the Sandbox API key and signing secret in the backend.

Apply the new hosted session migration using the team's database-migration
deployment, then deploy the KYC service, KOC service, website and mobile changes.
Set DIDIT_HOSTED_ENABLED=true once the secret is configured.
The webhook destination starts disabled. Enable it after deploying the handler.

The hosted workflow ID is 1ac183c1-2275-41f6-8c3f-3f48c8e8b31e.
Its steps are OCR, liveness, face match and IP analysis.
The webhook destination ID is 74fb9df1-2832-4ea8-8551-9614db9d3e1f.
The endpoint is POST /kyc/api/v1/kyc/webhooks/didit.

## Verification

An authenticated KOC calls POST /koc/api/v1/koc-profiles/kyc/session.
The server resolves the current user's KOC ID. The website opens the returned
Didit HTTPS URL. Mobile opens it in a browser view, then refreshes server status
when the app resumes. The browser callback never changes KYC approval.

The webhook verifies full-payload HMAC signatures, signed timestamp freshness,
application, environment and workflow before updating a known session.
Duplicate or older events do not overwrite a newer decision.
For equal event times, a final outcome advances an intermediate state and a
decline/expiry takes precedence over approval.
Didit status matching ignores case and extra whitespace ("Kyc Expired" = "KYC Expired").
A signed status.updated event whose status is missing, null, blank or not a string
returns 400. A signed event with a status string that is not one of the 10 known
Didit statuses returns 503 so Didit retries; no KYC state changes in either case.

Sandbox statuses are returned as SANDBOX_APPROVED, SANDBOX_IN_PROGRESS, etc.
Only a live session can return APPROVED, which the existing social OAuth and
invitation gates require. Historical standalone records do not grant approval
through the new status endpoint.
Those KOCs must complete the appropriate hosted verification before regaining
eligibility. Live mode also requires the existing KYC_DOCUMENT_HMAC_KEY.

Verify a sandbox session and confirm that its completion is shown as a test
result while social verification remains locked. Configure a separate live
application and workflow before granting production approval.

Session creation uses a durable reservation to avoid concurrent duplicate
requests. If a provider response is lost, reconcile the reserved session in
Didit before retrying. Declined sessions require support review before a new attempt. Existing standalone media retained by previous versions requires
a separate retention review.

## Profile binding and expiration

The session endpoint resolves the authenticated user's KOC profile on the backend.
This applies to every KOC, including newly created profiles, without selecting a
tester account or trusting a KOC ID from the client.
KYC must be live APPROVED before social verification and campaign eligibility.
Sandbox completion stays visibly separate and cannot unlock those permissions.

New links use the published workflow's configured lifetime; the confirmed Sandbox
workflow is set to 2419200 seconds (28 days). The create request does not override
session_expiration_time, and the backend stores the actual expires_at from Didit.
The profile entry and recorded decision have no daily link-based expiry.
An APPROVED result remains stored when its resume link expires, while signed
provider revocation/document expiry still changes the result.
Already-issued links keep their original provider lifetime.

For HTTP 400 create/recovery failures, logs include only allowlisted rejected field
names when Didit returns structured validation errors. Request values, raw error
messages, API keys and session URLs are never included. An empty rejectedFields
list means the provider response did not identify a recognized field; it is not
proof that a particular parameter or credential is invalid.

On an explicit start/resume request, an expired unfinished session is replaced
atomically for the same KOC/environment. Expired/abandoned/KYC-expired provider
results also allow a fresh attempt. Approved, declined, under-review, and ambiguous
CREATING reservations keep their original reservation/vendor_data during recovery. Old session identifiers
are retained in retired_hosted_kyc_sessions to acknowledge delayed signed events
without modifying the replacement. Apply all hosted-KYC migrations before deployment.

## Recovering interrupted creation

The start/resume endpoint is also the recovery action for the authenticated KOC.
A CREATING row without a provider session is returned as a pending status, rather
than an unhandled 500. The website offers **Khôi phục phiên xác minh** and explains
the two-minute cooldown. No client-supplied profile, status or approval is trusted.

New migration 20261202000300 adds creation_retry_after and makes older stuck rows
eligible after created_at plus two minutes. One atomic database update claims a
two-minute lease per reservation/environment. This also handles rows created by
an older pod during rollout. A competing click returns current state without
making another provider call; crashes and failures leave the same reservation
available when the lease expires.

The provider queries GET /v3/sessions/ with exact vendor_data and workflow_id.
One match is retrieved and its session ID, vendor_data, workflow, optional
application/environment, expiry and verification host are checked before binding.
Only a complete successful empty lookup permits another POST /v3/session/, using
the **same vendor_data and configured workflow**. Didit's documented unfinished-
session reuse protects retries if an earlier response was lost. This is not a
global idempotency guarantee across workflow versions: keep the configured workflow
unchanged while reconciling an incident. Ambiguous/multiple/paginated/malformed or
failed lookups never initiate a POST. No reservation is deleted or assigned a new
vendor_data to clear an uncertain request.

Recovered unfinished sessions resume their actual link. Expired links are not
returned; the existing expiration/renewal policy allows a fresh attempt. A found
approval, decline or review only restores the binding with AWAITING_WEBHOOK and no
resume URL. Recovery cannot grant a final identity decision; a validated signed
webhook must update it. If the delivery retries are exhausted, an operator must
redeliver the genuine provider event. Sandbox results still cannot unlock social
OAuth or invitations. Upstream creation/lookup failures return sanitized 502 errors
and safe environment/reservation/status logs; keys, URLs and raw bodies are not logged.

References: https://docs.didit.me/sessions-api/list-sessions and
https://docs.didit.me/sessions-api/create-session
