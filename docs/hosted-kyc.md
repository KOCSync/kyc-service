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

Each newly created link explicitly requests 2419200 seconds (28 days), the
provider maximum. The published Sandbox workflow uses the same lifetime.
The profile entry and recorded decision have no daily link-based expiry.
An APPROVED result remains stored when its resume link expires, while signed
provider revocation/document expiry still changes the result.
Already-issued links keep their original provider lifetime.

On an explicit start/resume request, an expired unfinished session is replaced
atomically for the same KOC/environment. Expired/abandoned/KYC-expired provider
results also allow a fresh attempt. Approved, declined, under-review, and ambiguous
CREATING reservations are never automatically reset. Old session identifiers
are retained in retired_hosted_kyc_sessions to acknowledge delayed signed events
without modifying the replacement. Apply both new migrations before deployment.
