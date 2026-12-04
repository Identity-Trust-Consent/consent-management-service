# Consent Management Service

Separate Spring Boot service for creating notice templates. Maven / Java 17 / Spring
Boot 4.1.0, PostgreSQL, JDBC and environment-variable configuration follow the sibling
Identity OS services. Default HTTP port: **8088**.

## Source of domain fields

Only `consent-management-platform` supplies the consent domain model:

- `prisma/schema/taxonomy.prisma`: BusinessProcess, purpose mappings, processing rules and prerequisite masters.
- `lib/schemas/business-process-schemas.ts`: name, code, businessUnitId and grant-description validation.
- `lib/services/business-processes-service.ts`: creation at version 1, draft/published status, purpose selection and durations.
- `app/cms/data-fiduciary/business-processes/_components/step2-form.tsx`: `isMandatory`, `isReconsentable`, `isRevocable` form fields.
- `app/cms/data-fiduciary/business-processes/_components/step3-form.tsx`: legal documents are **document title -> URL**.
- `lib/constants/languages.ts`: supported language codes.

The earlier proposed UUID-based SQL schema in the conversation is a different design.
This service uses **CMP integer IDs plus public UUID strings**, the CMP table/column
names, global `(code, version)` uniqueness and canonical **hours** for durations.
The default connection uses the existing CMP database `privy_opencms`, schema `public`.
Use this service's `schema.sql` only in a new dedicated database; it is not a migration
of a running CMP database. Data Element Repository CRUD, purpose publishing/versioning,
processor mappings and optional propagation to new template versions are implemented.
Notice generation, consent recording and DPRM remain separate from these APIs.

## Start locally

1. The service defaults to the existing PostgreSQL database `privy_opencms` at
   `10.212.13.208:5432`, user `postgres`, schema `public`. Keep
   `CONSENT_SQL_INIT_MODE=never` for this database. No database creation or automatic
   schema initialization is needed to change the connection.

2. Set environment variables in the terminal/IDE. Spring does not automatically load
   `.env.example` or `.env` files. The example file lists the available settings.

   ```powershell
   $env:DB_HOST = '10.212.13.208'
   $env:DB_PORT = '5432'
   $env:CONSENT_DB_NAME = 'privy_opencms'
   $env:DB_USERNAME = 'postgres'
   $env:DB_PASSWORD = '<your database password>'
   $env:KEYCLOAK_ISSUER_URI = 'http://localhost:8085/realms/identity-os'
   $env:CONSENT_SQL_INIT_MODE = 'never'
   .\mvnw.cmd spring-boot:run
   ```

   `CONSENT_DB_URL` overrides the full JDBC URL; `DB_URL` is a compatibility fallback.
   These variables override the defaults in `application.yaml`. The JDBC URL uses
   `currentSchema=public`; the password is supplied separately in decoded form
   (`@`, not `%40`). Use `CONSENT_SERVICE_PORT` to override 8088. For a new dedicated
   database only, create it separately and initialize `schema.sql` once. Existing CMP
   schema differences require a reviewed migration before using affected operations.

3. Use Catalogue's Consent Management / Data Element Repository screens to create
   organizations, attributes, purpose sub masters and purpose masters. You can also
   import CMP master data. For a new LOCAL demo database, run
   `examples/master-data.sql` manually and use the IDs returned by its final query.
   No demonstration data is inserted automatically.

4. Obtain an Identity OS access token containing a CMP realm role. The service uses
   Spring Security resource-server JWT verification and maps Keycloak `realm_access.roles`.
   CMP writers: `privy_cgp_admin` or `privy_cgp_user`. Read-only roles also include
   `privy_auditor` and `privy_data_protection_officer`. Signed Identity OS administrator
   roles are bridged through `CONSENT_ADMIN_ROLES` (default: `privy_cgp_admin`,
   `PLATFORM_ADMIN`, `ORGANISATION_ADMIN`, `APPLICATION_SUPER_ADMIN`). Restrict this list
   if your deployment should permit only dedicated consent administrators.
   `createdBy` comes from the verified token subject, never from the request body.
   Tokens must be Keycloak Bearer access tokens. Set `CONSENT_JWT_AUDIENCE` to additionally
   restrict the expected audience when configured in your realm.

## API

Consent History and Notice Details read the existing CMP tables directly. Their
reference UI is `consent-management-platform/app/cms/data-fiduciary/consent-history`
and `.../notices`. All endpoints below require an administrator, CMP writer, auditor
or DPO read role. Existing databases need no migration for these read APIs; the
additional `schema.sql` definitions are only for NEW dedicated databases/tests.

| Method | URL | Result |
| --- | --- | --- |
| GET | `/api/v1/consent/history` | CMP notice-based consent history. |
| GET | `/api/v1/consent/notices` | Issued-notice list with the same filters. |
| GET | `/api/v1/consent/records/options` | Process codes and recorded status options. |
| GET | `/api/v1/consent/notices/{publicId}` | Notice, metadata, submitted data and referenced template version. |
| GET | `/api/v1/consent/notices/{publicId}/consents` | Paginated consents matching the notice's principal/reference/process version. |
| GET | `/api/v1/consent/consents/{publicId}` | Consent fields and purpose/activity names. |
| GET | `/api/v1/consent/consents/{publicId}/events` | Paginated lifecycle audit events, newest first. |

List parameters: `searchType=reference_id|data_principal_id|notice_id`, `q` (comma-separated
exact IDs, at most 100), `startDate`, `endDate` (YYYY-MM-DD, inclusive IST days),
`businessProcessCodes`, `noticeStatus`, `consentStatus` (repeatable filters),
`view=all|pending|accepted|rejected|other`, `sort=createdAt|updatedAt|linkExpiresAt`,
`direction=asc|desc`, `offset=0`, `limit=10` (maximum 100). Null consent status is displayed
and filtered as pending. Both notice and consent status filters are applied.

CMP request IDs are independent of notice IDs. Association uses the same principal,
reference and process public ID; notices with null references deliberately return no
associated consents. No cross-version or principal-only matching is inferred. These
endpoints do not mutate notices, consent decisions, audit events or access tokens.

| Method | URL | Result |
| --- | --- | --- |
| POST | `/api/v1/consent/notice-templates` | Creates a version-1 template, mappings and rules atomically; returns 201 and a Location header. |
| GET | `/api/v1/consent/notice-templates/{id}` | Returns the complete saved template with nested mappings and rules. |
| GET | `/api/v1/consent/notice-templates` | Paginated, searchable template list. |
| GET | `/actuator/health` | Health endpoint; no token required. |

Edit the reference IDs in `examples/create-notice-template.json`, then call:

```powershell
$env:CONSENT_ACCESS_TOKEN = '<Identity OS access token with CMP role>'
curl.exe -i -X POST 'http://localhost:8088/api/v1/consent/notice-templates' `
  -H "Authorization: Bearer $env:CONSENT_ACCESS_TOKEN" `
  -H 'Content-Type: application/json' `
  --data-binary '@examples/create-notice-template.json'
```

`status` defaults to `draft`; published templates require purpose configuration.
`template` defaults to `default`; supported alternatives are `processing-purpose-only`
and `mandatory-non-mandatory-split`. Optional `creationType` defaults to `manual`.
Languages default to English plus the supplied translation keys; an explicit list
must include `defaultLanguage` and all translation languages. Translation values
retain the CMP JSON object structure. Legal-document values must be HTTP(S) URLs.

Purpose configuration uses `until_purpose_met` (no duration/unit) or `custom_duration`
(positive `consentDuration` plus `durationUnit`). Duration units: minutes, hours,
days, weeks, months, years. CMP conversions are retained: 30-day month and 365-day
year; 15 minutes is 0.25 hours. Retention accepts days/weeks/months/years and must
resolve to a positive 32-bit integer number of hours, matching the CMP field.
User-attribute names belong to the referenced processing-purpose master; template
creation does not alter them.

Validation errors return 400; missing references 404; inactive/unpublished/mismatched
master references or invalid configurations 422; duplicate code 409. Authentication
failures return 401 and insufficient roles 403. Errors use Problem Detail JSON for
application validation failures. Nested writes roll back together on failure.

This service has its own database; it does not connect to the Next.js CMS or require
the CMS process to run. Calls are made directly to port 8088. Gateway routing and
frontend integration have not been changed.

## Build and tests

```powershell
.\mvnw.cmd verify
```

Unit tests run without external services. The PostgreSQL API tests are enabled only
when `CONSENT_TEST_DB_URL` is set. Point it to a dedicated disposable test database;
the suite initializes its tables and inserts test records. It does not truncate data.

```powershell
$env:CONSENT_TEST_DB_URL = 'jdbc:postgresql://127.0.0.1:55439/consent_management_test'
$env:CONSENT_TEST_DB_USERNAME = 'postgres'
$env:CONSENT_TEST_DB_PASSWORD = ''
.\mvnw.cmd verify
```

The API tests use a mocked JWT decoder with Spring Security's JWT request helpers;
they check authorization, validation, PostgreSQL JSON/array persistence, duplicate
codes and rollback. They do not require a running Keycloak server.

## Data Element Repository APIs

Base: `/api/v1/consent/repository`. Supported resources:
`business-units`, `user-attributes`, `purposes-of-processing`, `consent-purposes`,
and `data-processors` (used by the Purpose Master processor-mapping step).

For each resource: GET list, GET `/{id}`, POST create, PUT `/{id}` update and DELETE
`/{id}` (204). Lists return `{items,total,offset,limit}`; query parameters are `q`,
`offset`, `limit` (1–1000), `sort` (`name` or `updatedAt`) and `direction` (`asc`/`desc`).
Processors use OU IDs; other resources use numeric IDs. GET `/{resource}/check?value=...&excludeId=...`
checks duplicate codes, identifiers, or case-insensitive attribute names.

Purpose-specific GET routes:

- `/consent-purposes/latest-version?code=...`
- `/consent-purposes/{id}/affected-templates`

Purpose create/update accepts a complete document:

```json
{
  "name": "Account registration",
  "code": "ACCOUNT_PURPOSE",
  "description": "Register and maintain a customer account",
  "status": "published",
  "translations": {"hi": {"name": "खाता"}},
  "processingPurposes": [{
    "name": "Verify email",
    "description": "Verify the registered email address",
    "purposeOfProcessingId": 1,
    "userAttributeNames": ["email"],
    "translations": {},
    "dataProcessors": [{"dataProcessorId": "OU123", "userAttributeNames": ["email"]}]
  }],
  "propagateToBPIds": []
}
```

On edit include each existing processing activity's `id`. A complete document omits
removed activities/mappings. Draft edits update the existing version. Structural
changes to published processing activities (addition/removal, names, descriptions,
sub-master or attribute changes) create the next purpose version; metadata-only
changes retain the version. Saving a published purpose as draft creates a new draft
version. Existing codes cannot be changed. Every selected attribute must exist, and
processor attribute selections must be a subset of their processing activity.

When publishing a new purpose version, `propagateToBPIds` can select published notice
templates returned by `affected-templates`. The service creates new template versions,
preserving the original templates and rules. The whole save/propagation is transactional.
Responses include `isNewVersion` and `propagatedTemplates`.

Referenced records cannot be deleted. Attribute names cannot be changed while used
in activity/mapping arrays; PII and translation metadata can still be edited.
Duplicate conflicts and referenced-delete conflicts return 409.

For an already initialized dedicated service database, apply the updated `schema.sql`
once (or start once with `CONSENT_SQL_INIT_MODE=always`) to add processor tables and
the case-insensitive attribute-name index. Existing duplicate attribute names differing
only by case must be reconciled before creating that index.

The Catalogue server uses `CONSENT_SERVICE_URL=http://localhost:8088`. Its same-origin
proxy forwards the existing signed-in bearer token; no CMP API key or second login is
required. Start Catalogue and open `/organization/consent/business-units`.

After `mvn verify` against a disposable local test DB and `npm run build` in Catalogue,
you can also run `node scripts/verify-catalogue-proxy.mjs` from this directory with
`CONSENT_TEST_DB_URL` set. It launches isolated test servers, verifies real RSA-signed
JWTs and exercises the production JAR through the production Next.js proxy. It uses
only localhost ports 55085/58088/53000 and leaves production services unchanged.

Framework reference: https://docs.spring.io/spring-security/reference/servlet/oauth2/resource-server/jwt.html

## Catalogue registration notices

The registration notice lifecycle is served by this service and Catalogue directly;
the separate consent-management-platform server is not used. Catalogue configures the
published notice template code through `CONSENT_NOTICE_TEMPLATE_CODE` (currently
`2X67hx8xHO`). The service selects the latest published version under an active organization.

- `POST /api/v1/consent/registration-notices`: issue a notice using `clientId`,
  `dataPrincipalId`, and `templateCode`; returns the notice content and a random token.
- `GET /api/v1/consent/registration-notices/{publicId}`: view the notice with
  `X-Notice-Token`; the token is never included in the view response.
- `POST /api/v1/consent/registration-notices/{publicId}/decision`: submit
  `decision` (`accepted` or `rejected`) and `selectedRuleIds` with `X-Notice-Token`.

These narrow registration endpoints support anonymous users. Tokens have 256 bits of
randomness, are stored only as SHA-256 hashes in `notices.notice_config`, and expire
after 24 hours. Other consent APIs retain administrator/reader authorization.
Acceptance enforces mandatory processing rules and atomically creates selected consent
records and GRANTED audit events; rejection records no grants. Row locking makes retries
idempotent and prevents conflicting second decisions. Notice/principal/reference/template
identifiers match the existing consent-history queries. No schema migration is required
when the existing notices, metadata, consents and audit tables are already present.

`RegistrationNoticeApiTests` covers issuance, required and unknown activities, successful
grants, rejection, replay, token isolation, expiry and unpublished templates. Run it with
the same disposable `CONSENT_TEST_DB_URL` used by the other database integration tests.

## Notice and consent audit logs

Successful notice creation queues `CONSENT_NOTICE_CREATED`; a new decision queues
`CONSENT_GRANTED` or `CONSENT_DECLINED`. The event includes the notice/reference IDs,
application, actor, exact template code/version, selected rule IDs and timestamp. It
never includes the notice token, token hash, password, OTP, or submitted identity fields.
Existing per-consent GRANTED lifecycle records remain available in consent history.

Events are stored transactionally in `notice_metadata` using `catalogue_audit_pending`.
Only committed events are delivered to `${AUDIT_SERVICE_URL:http://localhost:8086}/audits`.
Successful delivery changes the metadata key to `catalogue_audit_delivered`; unavailable
audit servers leave the event pending for retry. Stable audit primary keys make retries
idempotent. Decision replays do not queue another event. No additional table is required.
Configure `CONSENT_AUDIT_ENABLED` (default true) and `CONSENT_AUDIT_INTERVAL_MS` (default
3000). Restart audit-service with support for origin `consent-management-service`.

Catalogue's Organization **Audit Logs** screen shows these events under service
`consent-management-service`, refreshes every 10 seconds, and provides **Refresh logs**.
Select an event to inspect template/version and activity counts or open its notice record.

## Administrator consent actions

- `GET /api/v1/consent/admin-consents?q=&offset=0&limit=10` lists consent records whose
  exact original processing rule allows reconsent or revocation, including locked
  mandatory records. Reader roles can list; only existing consent writer/admin roles
  can mutate.
- `POST /api/v1/consent/admin-consents/{consentPublicId}/revoke` revokes active accepted
  consent only when revocation is allowed and the activity is not mandatory.
- `POST /api/v1/consent/admin-consents/{consentPublicId}/update` renews/re-enables an
  accepted, revoked or expired consent only when reconsent is allowed and the activity
  is not mandatory. It restores accepted status and the exact original template's duration
  from the renewal time, without adding attributes or changing purpose/template versions.

Both actions require `{ "expectedUpdatedAt": "<value from list>", "reason": "..." }`.
Row locks and timestamp checks reject stale updates. Already revoked retries do not
create duplicate lifecycle entries. Records with completed retention actions cannot
be re-enabled through this endpoint. REVOKED/RENEWED events retain the admin actor,
reason and prior status in `consent_audit_trail`. Where the original notice can be
matched by principal, reference and exact template version, CONSENT_REVOKED/CONSENT_RENEWED
events are also queued for the central audit screen. Legacy records without a matching
notice still retain their lifecycle trail.

Child / guardian demo flow and configuration: [CONSENT_CHILD_GUARDIAN_DEMO.md](../docs/CONSENT_CHILD_GUARDIAN_DEMO.md).
# Guardian email OTP with Mailpit

Start Mailpit with SMTP on `localhost:1025` and open its inbox at `http://localhost:8025`.
The consent service uses the same mail settings as registration: `MAIL_HOST`,
`MAIL_PORT`, `MAIL_USERNAME`, `MAIL_PASSWORD`, `MAIL_SMTP_AUTH`, and `MAIL_SMTP_STARTTLS`.
It also uses `ORG_REGISTRATION_MAIL_FROM` (or `CONSENT_MAIL_FROM` for a separate sender).
The previous `SMTP_*` settings remain supported as fallbacks. In Docker use
`MAIL_HOST=mailpit` and `MAIL_PORT=1025`; for the integration compose stack running
services on the host, use `MAIL_HOST=localhost`, `MAIL_PORT=51025`, and inbox
`http://localhost:58025` unless the compose ports were overridden.
Enable the existing guardian demo profile for local child-consent testing.
In the child notice, enter the parent details, choose **Email OTP**, send the code,
read the email in Mailpit, and enter the six-digit OTP to verify before accepting.
Email verification does not verify parental identity, age or authority.
Codes expire after five minutes, allow five attempts, and can be resent after 60 seconds.
Outstanding codes are held in memory for a single service instance and expire on restart.

