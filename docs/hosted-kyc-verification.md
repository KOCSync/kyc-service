# Hosted KYC verification — 2026-12-02

## External environment observations

- Confirmed the Didit application's mode is `sandbox` using the connected application context.
- Existing webhook destination remains enabled, version v3, at
  `https://api-ko-sync.io.vn/kyc/api/v1/kyc/webhooks/didit`.
- No endpoint, signing secret, subscribed event or webhook version was changed.
- Production health returned HTTP 200. An unsigned webhook probe returned HTTP 401;
  this alone does not prove the deployed signature handler is the new implementation.
- A previously authorized tester login succeeded. Reading KYC status returned HTTP 200
  with NOT_STARTED. Creating a hosted session through the authenticated KOC facade
  returned HTTP 500 / SYS_001. No authentication tokens were retained or printed.
- Created one synthetic Sandbox session with the approve scenario solely to exercise
  delivery. It has no association to a real KOC profile and does not grant real KYC.
- Didit reported one delivery and one failure, last attempted at
  2026-12-02T05:27:39.980570Z, with destination health degraded. The connector does not
  expose the individual delivery's HTTP response details, so its exact cause remains
  unconfirmed. No manual decision override was performed.

Production end-to-end verification has **not passed**. At the time of these probes,
the new hosted code was local/unpushed. Publishing a release does not itself prove rollout.
Deployment, production migration state, runtime logs and production
database contents could not be inspected because this host has no Kubernetes context.
The user's reported secret configuration was not changed or assumed absent.

## Real PostgreSQL integration verification

Used PostgreSQL 16.14 in a dedicated temporary cluster on loopback port 55439, with
16 MB shared buffers. Tests create a random schema, apply both actual Liquibase
changesets from the service classpath, and drop only that generated schema afterward.
The test cluster is stopped after verification. No production database is involved.

`HostedKycPostgresIntegrationTest` passes seven tests with no skips:

1. Signed HTTP callback persists approval in the Sandbox row. Exact duplicate returns
   204 and leaves all database columns unchanged. A live row for the same KOC remains
   NOT_STARTED. The internal status API returns SANDBOX_APPROVED.
2. Invalid signature, stale timestamp, wrong application/environment and modified
   payload return 401 without changing the record.
3. A V2 signature without the raw signature is accepted and persisted.
4. A signed unknown session returns 503 without inserting an approval.
5. Older progress cannot overwrite a final result. Equal-time decline wins over approval.
6. An expired session is replaced atomically; delayed callbacks for its retired ID are
   acknowledged without changing the replacement.
7. Concurrent renewals create exactly one replacement provider session.

The HTTP adapter, signature verification, service, JDBC adapter, Liquibase and
PostgreSQL are real in these tests. Provider session creation is mocked with synthetic
identifiers. This is not a successful real-provider production round trip.

Full KYC run passed 45 tests (apps 24, core 21), zero failures/errors/skips.
Existing KOC and campaign gate tests separately verify that an unfinished/Sandbox
result cannot open real invitations, and profile binding uses the authenticated user.

To reproduce against a disposable local cluster initialized with role `kyc_e2e`:

```powershell
$env:KYC_TEST_POSTGRES_URL = 'jdbc:postgresql://127.0.0.1:55439/postgres'
.\gradlew.bat :apps:test :core:test --max-workers=1 --console=plain
```

The PostgreSQL test is opt-in and accepts only a loopback JDBC URL. Ordinary test
runs without this environment variable skip the integration class.

## Incident investigation follow-up

The earlier Session #16 is **not** the result of the failed KOCSync session-create
request. It was created separately through the connected Didit tool, with synthetic
delivery-test metadata and no KOCSync reservation/profile binding. Its successful
creation establishes that this connector can create a Sandbox session; it does not
validate KOCSync's deployed API key, request mapping or database transaction.
The decision lookup confirms this session remains Not Started in Sandbox.

Fetched the latest Git refs during investigation. Desired GitOps versions are:

| Service | GitOps image commit | Source behavior at that commit |
| --- | --- | --- |
| kyc-service | 10eb14ac09864adde6cead367ff8ddd2367d80a7 | Hosted webhook controller absent; webhook path not publicly matched in Spring Security |
| koc-service | 83f8f9bc65be27da97e6930f94457ac44d70fd15 | KycController has GET status and multipart verify, no POST hosted session |

This is confirmed **desired-source drift**, not a verified inspection of running
pod image IDs or ArgoCD sync state. It strongly explains an unsupported facade
request and rejected unauthenticated provider callbacks. An actual server stack
trace and the individual delivery HTTP status are still required to establish the
deployed root cause. The catch-all exception advice can turn framework routing
exceptions into SYS_001; that remains a hypothesis for this particular request.
Public OpenAPI probes also returned 500 and did not establish route availability.

No Kubernetes contexts are configured on this host. The GitHub connector returned
404 for these private repository reads; native authenticated Git fetch succeeded.
No running pod logs, gateway logs, runtime environment values, Secret contents or
production constraints/migration history have been accessed. The user has been
asked for the existing cluster/server access mechanism. No deployment was changed
before collecting its original logs.

| Requested check | Evidence obtained | Still required on deployed environment |
| --- | --- | --- |
| Original SYS_001 stack trace | Observed generic HTTP 500; source advice inspected | Correlated koc-service and kyc-service logs |
| Didit request/response and Session #16 | Session #16 is the separate connector test; new HTTP contract tests pass | Actual backend reservation/session correlation and upstream status |
| DTO, transaction, constraints, migrations | Both real changesets and JDBC operations pass against PostgreSQL 16 | Production databasechangelog and session row |
| Actual webhook HTTP response | Provider aggregate confirms failure; unsigned probe returns 401 | Individual delivery details and gateway/service logs |
| Security, routing, raw body, HMAC | Actual SecurityFilterChain tests pass with /kyc context and full-payload HMAC | Running image and gateway route confirmation |
| Runtime Sandbox credentials | Connected application is Sandbox; no credentials modified | Verify runtime key's application and signing-secret match without displaying either |
| Callback/commit race | PostgreSQL test sends callback inside create before attach: 503, then retry 204 | Real provider receipt after deployment |
| Deployed commit/environment | Latest desired GitOps versions lack hosted handlers | Pod imageID, ArgoCD state and resolved nonsecret settings |
| Sandbox separation | Same-KOC live row remains NOT_STARTED after Sandbox approval | Deployed KOC status and invitation/OAuth gate checks |

Added three SecurityFilterChain regression tests, three real HTTP client contract
tests and one PostgreSQL callback-before-attach test. All 45 original tests still
pass; the full suite now passes **52 tests** (apps 31/core 21), no failures/errors/skips.
Provider creation logs now record environment, reservation/session references,
upstream HTTP status and exception type only. Webhook logs record rejection stage
or deferred/acknowledged outcome. No raw body, URL, API key, secret or signature is logged.

Signature checks remain full-payload HMAC-SHA256, constant-time comparison and a
300-second freshness window. No Simple-signature fallback or security bypass was
added. According to [Didit's webhook contract](https://docs.didit.me/integration/webhooks),
5xx responses are retried with freshly signed timestamps. The pre-attach path
therefore returns 503 rather than acknowledging an update that has not been stored.

Production acceptance criteria remain **unverified/not met** until log access,
deployment/migration confirmation and an actual KOC-bound provider round trip.

## Startup constructor-binding hotfix

The deployed log supplied after release bcf7e19 identified a concrete startup failure:
HostedKycProperties had an overload plus a canonical record constructor, without an
explicit constructor-binding annotation. Spring attempted JavaBean/default-constructor
instantiation and failed with NoSuchMethodException. Earlier component/HTTP tests
constructed this record directly and therefore missed configuration binding.

Marked the canonical constructor with @ConstructorBinding. Four always-run Spring
context tests cover Sandbox binding, disabled settings, successful live binding and
the required live document HMAC key. The Sandbox/disabled tests reproduced the exact
startup failure before the fix. Test-only configuration classes now use
@TestConfiguration so application component scanning excludes them.

Added an opt-in full KycApplication startup test against isolated PostgreSQL, applying
the complete migration changelog and starting the HTTP server under /kyc. Health
returned 200. The full suite passed 57 tests (apps 36/core 21), no failures/errors/skips,
and bootJar built successfully. No secret, signature policy or environment setting
was changed. Production rollout and provider E2E still require separate confirmation.

## Runtime configuration failure after enabling hosted mode

The user supplied an Argo startup log identifying the constructor validation failure
"Hosted KYC requires application, workflow, webhook secret and HTTPS callback configuration".
This confirms the new pod reached hosted configuration binding with enabled=true,
but at least one required setting is absent or invalid. It does not alone identify
which field, or prove which GitOps revision reached that pod.

The validation now reports all invalid environment variable names without their
values: DIDIT_APPLICATION_ID, DIDIT_WORKFLOW_ID, DIDIT_WEBHOOK_SECRET (minimum 16
characters), and DIDIT_CALLBACK_URL (HTTPS required). Added binding tests for missing
and invalid settings, including proof that secret values are not included in errors.
All 59 tests passed (apps 38/core 21), with real PostgreSQL and the full startup test,
and bootJar built successfully.

Public Sandbox settings are explicitly defined in GitOps revision 12c27f5.
The existing destination signing secret must be available as DIDIT_WEBHOOK_SECRET
through the Kubernetes Secret kyc-secrets in namespace dev-kyc-service. The console
destination secret is not automatically propagated into Kubernetes. Do not rotate it,
substitute the Didit API key, weaken validation, or copy secret values into Git/logs.
Runtime Secret key names and the deployed revision still require operator access.

## Interrupted-creation recovery regression

The latest authenticated runtime probe returned HTTP 500 from session creation
and SANDBOX_CREATING from the status endpoint while KOC/KYC health were UP.
The source confirms the repeat-request failure: an unattached durable reservation
was rejected by requireReady and never reconciled. The initiating provider error
is still unknown without the original server log; this change addresses the
permanent account lock and error handling, not an unobserved credential failure.

Added a two-minute database recovery lease and a new additive migration that
backfills existing reservations. Recovery queries Didit by the original vendor_data,
validates a matching session, and retries creation only after a complete empty
lookup using that same identifier and workflow. Terminal approvals cannot be
written through the recovery adapter. They remain AWAITING_WEBHOOK until a valid
signed event arrives; Sandbox approval remains separate from live verification.

Observed local verification: all 72 KYC tests passed (apps 51/core 21), zero
failures/errors/skips, and bootJar built. This includes the original regression
cases plus HTTP lookup/retry/mismatch/redaction cases, concurrent PostgreSQL recovery,
late signed webhook processing and an actual Liquibase migration/rollback/reapply
test preserving a pre-existing reservation. Tests include old-pod rows with null
recovery metadata. Website TypeScript/scoped ESLint and central migration lint for
nine databases passed; both new migration copies are byte-identical.

The runtime KOC reservation has not been manually reset or deleted. Production
deployment, original provider failure, real recovery URL and real webhook delivery
remain unverified. Apply the central creation-recovery migration before the new KYC
service and website. No API key, webhook secret, environment or workflow was changed.

## Create-session HTTP 400 investigation (2026-12-03)

User-supplied production logs confirm a successful empty recovery lookup followed
by Didit POST /v3/session/ returning HTTP 400. Therefore the observed public 502 is
the provider adapter's mapped failure, rather than proof of a broken ingress or a
missing database column. The original provider validation body was not logged, so
the specific rejected field is not yet established.

Read-only connector checks confirm the intended Sandbox workflow is published at
version 3 and session_expiration_time remains 2419200. No provider settings changed.
Created Sandbox session #17 through the connected Didit API using an existing
backend reservation from the supplied log, with the same workflow, callback,
initiator callback method and Vietnamese language, omitting a session-lifetime
override. This uses connector authorization, not the service's API-key POST.
The existing authenticated KOC resume endpoint then found/attached that same
session and returned HTTP 200, SANDBOX_NOT_STARTED and a valid verification URL.
The URL/token was not recorded in shared context or logs. Didit subsequently
reported one successful webhook delivery (7 total, 6 historical failures).
No identity approval was issued, no reservation was reset, and Sandbox cannot grant
real social/invitation eligibility. This verifies recovery and a real delivery,
not the service's fresh-create path or completion of identity verification.

The compatibility patch omits the redundant per-session expiration override and
persists Didit's returned expires_at, rejecting absent/expired dates instead of
assuming a lifetime. HTTP 400 logging adds only allowlisted validation field names;
raw error text, supplied values, credentials and URLs remain redacted. This keeps
the payload aligned with the successful connector call and the documented workflow
default. It does not establish the precise rejected field until fresh creation is
tested after rollout or structured validation fields are observed.

Verification: all 75 KYC tests passed (apps 54/core 21), zero failures/errors/skips,
with actual local PostgreSQL/full application startup; bootJar built. HTTP tests
cover omission of the override, actual workflow expiry, missing/expired response
expiry and log redaction. The optional deleted schema guard is absent from the JAR.
The isolated PostgreSQL cluster was stopped after tests. No migration, Secret,
workflow, environment or signature policy changed. Fresh service-driven creation
still requires post-deployment verification.

## Remaining external verification after create-payload patch

Deploy the reviewed hosted-service/facade code and both migrations through the team's
deployment process. Keep the existing webhook configuration. Confirm session creation
returns a bound Sandbox session, complete that session, inspect the provider delivery
response, and verify the production row and KOC status show SANDBOX_APPROVED while
social verification and real invitation permissions remain locked.

## Demo approval override — 2026-12-03

The user explicitly changed the earlier Sandbox eligibility requirement for the
demonstration. `DIDIT_ALLOW_SANDBOX_APPROVAL=true` now permits the internal record
API to expose `APPROVED` for a bound Sandbox session whose provider status is
already `APPROVED`. KOC status, OAuth and invitation eligibility consume this same
record API. Pending/rejected/ambiguous/unbound sessions do not gain approval.

The flag defaults to false in source. The dev KYC GitOps deployment enables it for
the requested demonstration. Disable it after the demo to restore
`SANDBOX_APPROVED`; no database rewriting, new session or repeated identity capture
is needed. PostgreSQL keeps `environment=sandbox` and the original provider status.
This is demo eligibility, not evidence that a Live identity verification occurred.
API Key, workflow, webhook secret, signature validation, event idempotency and
session reservation/recovery are unchanged. Historical isolation assertions above
describe the default policy; the opt-in override supersedes them only for the demo.
