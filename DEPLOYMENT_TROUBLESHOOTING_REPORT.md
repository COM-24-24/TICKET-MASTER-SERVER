# Deployment Troubleshooting Report

**Scope:** Repository-based investigation of organizer authentication and event cover-image upload/display after deployment. No application code was changed.

**Evidence limit:** No production URL, hosting-provider configuration, production database connection, production logs, or Flutter source was present in this workspace. Therefore, live behavior and production data cannot be independently verified.

## Executive summary

The checked-in backend is a Java 17 / Spring Boot 3.3.5 application using Spring Security, JWT, and MariaDB. It listens on HTTP port `8082`; its checked-in Docker image has no TLS listener. HTTPS must therefore be provided by a hosting proxy/load balancer or another TLS terminator. Spring is already configured to consume forwarded headers, but the proxy configuration is absent, so the specific reason Swagger uses HTTP in production is **not confirmed**.

Authentication is implemented as `POST /api/auth/login` with email/password, BCrypt verification, and JWT issuance. Organizer authorization is derived from the user's current database role (`users.role`), not a separate role-assignment table. The code cannot establish whether the production account exists, has an `ORGANIZER` role, has a compatible BCrypt hash, or whether the production JWT secret and database are configured correctly.

Uploads are correctly accepted as multipart field `file`, checked for JPG/PNG signatures and a 2 MiB limit, saved to a local filesystem directory, and recorded in `events.cover_image_path`. The response and event DTO expose a **relative** path such as `/uploads/events/<uuid>.jpg`. Docker Compose mounts a persistent named volume for uploads, but the production platform and its volume configuration are unknown. The repository has no tracked Flutter/Dart client, so its URL construction, transport security, multipart request, model parsing, and image error handling cannot be audited here.

## 1. Actual architecture found

- **Backend:** Spring Boot 3.3.5, Java 17, Spring MVC/Security, springdoc OpenAPI 2.6.0; dependencies are declared in [`pom.xml`](pom.xml).
- **Database configuration:** MariaDB JDBC driver and `jdbc:mariadb:` defaults in [`application.yml`](src/main/resources/application.yml). Docker Compose specifies MariaDB 11.8 in [`docker-compose.yml`](docker-compose.yml). The actual online database provider/engine and deployed connection settings are not visible.
- **Container/deployment artifacts:** [`Dockerfile`](Dockerfile) builds a Java 17 image and exposes port 8082. [`docker-compose.yml`](docker-compose.yml) runs a local MariaDB service and backend. [`.github/workflows/backend-image.yml`](.github/workflows/backend-image.yml) builds and pushes a container image to GHCR. No provider-specific app, proxy, ingress, TLS, or production-volume configuration was found.
- **TLS:** The application/container listens on HTTP. No application keystore or TLS listener is configured. If the deployed service has HTTPS, TLS is expected to terminate upstream; that upstream is not represented in this repository.
- **Frontend:** There are no tracked `.dart` or Flutter platform files in this repository. No Flutter API base URL or image widget implementation can be confirmed.

## 2. Confirmed findings and root-cause candidates

### Confirmed repository facts

1. [`docs/api-docs.json`](docs/api-docs.json) is a checked-in OpenAPI snapshot whose `servers` URL is `http://localhost:18082`. This can explain HTTP in a consumer using that **snapshot**, but does not prove that the live `/v3/api-docs` response uses HTTP.
2. [`OpenApiConfig.java`](src/main/java/com/ticketmaster/ticketmaster/config/OpenApiConfig.java) defines API metadata and bearer auth but no explicit public server URL. The live server URL is therefore not pinned to the deployed HTTPS origin by this class.
3. [`application.yml`](src/main/resources/application.yml) has `server.forward-headers-strategy: framework`. Correct forwarded `Forwarded` / `X-Forwarded-*` values should let Spring recognize the original HTTPS request. Whether the production proxy sends and sanitizes those headers is unknown.
4. The only configured CORS origins in [`SecurityConfig.java`](src/main/java/com/ticketmaster/ticketmaster/config/SecurityConfig.java) are localhost patterns. A Flutter **web** client served from a deployed, different origin will be blocked by browser CORS unless its production origin is allowed. Native Flutter apps do not enforce browser CORS.
5. Login is `POST /api/auth/login` with validated JSON fields `email` and `password`; `UserService.login` authenticates through Spring's `AuthenticationManager`, retrieves the user, and returns access/refresh tokens. The authentication provider uses BCrypt.
6. User roles are stored directly as `users.role` using the `CUSTOMER`, `ORGANIZER`, or `VALIDATOR` enum in [`User.java`](src/main/java/com/ticketmaster/ticketmaster/user/entity/User.java). [`CustomUserDetailsService.java`](src/main/java/com/ticketmaster/ticketmaster/security/CustomUserDetailsService.java) loads that role as `ROLE_<value>`. The JWT filter reloads the user and authorities from the database on each authenticated request; a token alone cannot compensate for a missing/wrong production role.
7. [`JwtService.java`](src/main/java/com/ticketmaster/ticketmaster/security/JwtService.java) signs JWTs with `JWT_SECRET` and rejects secrets shorter than 32 UTF-8 bytes. [`application.yml`](src/main/resources/application.yml) nevertheless contains a development fallback secret. Changing the secret between deployments/replicas invalidates previously issued tokens.
8. Upload is `POST /api/organizer/events/{eventId}/image`, `multipart/form-data`, with the part named `file`. It requires `ROLE_ORGANIZER`, then checks event ownership. JPG/PNG signature and size are checked in [`EventImageService.java`](src/main/java/com/ticketmaster/ticketmaster/events/service/EventImageService.java). GET access to `/uploads/**` is public, which is consistent with public event covers.
9. Upload files are saved under `${app.uploads-dir}/events`; the default is relative `uploads`. [`UploadResourceConfig.java`](src/main/java/com/ticketmaster/ticketmaster/config/UploadResourceConfig.java) serves that directory under `/uploads/**`. [`docker-compose.yml`](docker-compose.yml) sets `/app/uploads` and mounts `ticketmaster_uploads:/app/uploads`; the [`Dockerfile`](Dockerfile) creates `/app/uploads`. Persistence is present for this Compose setup only, not proven for the actual host.
10. The event DTO property is `coverImagePath`; the upload response has the same property. The backend returns a relative `/uploads/events/...` path, not an absolute public URL. The public GET event routes serialize the DTO via [`EventService.java`](src/main/java/com/ticketmaster/ticketmaster/events/entity/EventService.java).
11. The checked-in [`schema.sql`](schema.sql) does not match the current JPA entities: it uses `users.full_name` and `users.password_hash` while `User` maps `email`, `password`, and `role`; it includes `ADMIN`, which is not in the current enum. It also does not define the current event `organizer_username` or `cover_image_path` columns. The checked-in database migrations cover payments only. If production was created from this schema and has not had an additional data/schema migration, this is a serious migration mismatch; the actual production schema is not available to confirm that condition.
12. [`docker-compose.yml`](docker-compose.yml) explicitly activates profile `dev`. [`application-dev.yml`](src/main/resources/application-dev.yml) enables privileged registration and seeding. If this Compose configuration is used in production, it runs development-only behavior; the seed runner creates deterministic development accounts and sample events. Do not use this Compose profile as a production deployment configuration.
13. `POST /api/events` is protected by authentication, but the configured matcher does not require `ORGANIZER`; this differs from the event controller's “organizer” description. The image-upload endpoint itself does require organizer role and ownership. Confirm intended event-creation policy before tightening it.

### Not confirmed from this repository

- Whether the deployed account exists, its actual `role`, whether its password hash is a BCrypt hash matching the supplied password, and whether event ownership IDs/emails match the migrated user.
- Whether a production database migration preserved account password hashes and role values or created the current event columns and associations.
- Whether login fails at the client/network layer, returns 401 for bad credentials, returns 403 for a non-organizer, or fails from a database/JWT configuration error. No production requests or logs were supplied.
- Whether the deployed proxy forwards the original scheme/host correctly, whether the live OpenAPI document advertises HTTP, or whether the deployed API itself redirects/downgrades requests.
- Whether production storage is persistent/writable, whether previously uploaded files were copied from the old host, and whether a production image URL currently returns 200.
- Whether Flutter sends HTTPS, the correct base URL, a valid multipart request and bearer token, and whether it resolves the relative cover path correctly. No client source/build was present.

## 3. Swagger, HTTPS, proxy, and networking corrections

### Diagnosis

The backend's HTTP port is expected behind TLS termination. The current forwarded-header setting is appropriate when the proxy sends the original scheme and host. The checked-in HTTP OpenAPI snapshot is stale/local evidence, not proof about the live endpoint. Do not “fix” HTTPS by weakening TLS checks or enabling cleartext traffic in the mobile client.

### Proposed correction

- **Hosting proxy (configuration not in this repository):** Terminate TLS for the public API hostname and forward the original host and `https` scheme using standard `Forwarded` or `X-Forwarded-Proto` / `X-Forwarded-Host` headers. The trusted edge must overwrite/remove client-supplied forwarded headers. Keep Spring's existing `server.forward-headers-strategy: framework` in [`application.yml`](src/main/resources/application.yml).
- **If the proxy cannot supply trustworthy forwarded headers:** Add a configurable public HTTPS server URL in [`OpenApiConfig.java`](src/main/java/com/ticketmaster/ticketmaster/config/OpenApiConfig.java), sourced from a non-secret deployment setting (for example `API_PUBLIC_URL`), and set it to the real HTTPS API origin. Do not hardcode a domain before it is known, and avoid competing forwarded and static URL settings.
- **Snapshot:** Regenerate [`docs/api-docs.json`](docs/api-docs.json) from the deployed or correctly configured API if that file is meant to describe production. Do not use it as runtime Swagger configuration.
- **Flutter requests:** Once the client is available, set its environment-specific API origin to the HTTPS public API origin. Ensure image URLs are resolved against that same HTTPS API origin. There is no client file here to name or patch.
- **CORS for Flutter Web only:** In [`SecurityConfig.java`](src/main/java/com/ticketmaster/ticketmaster/config/SecurityConfig.java), replace localhost-only allow-listing with an explicit, environment-configured list of approved deployed web origins. Keep allowed headers/methods least-privilege; do not use `*` with credentials. This is not a fix for native Flutter TLS or URL errors.

### Tests

1. Fetch the live `/v3/api-docs` through the public HTTPS hostname; confirm its advertised server URL is HTTPS and matches that host. Open Swagger UI over HTTPS and verify “Try it out” requests stay HTTPS.
2. From the host, verify HTTP-to-HTTPS behavior and certificate chain/hostname. Confirm the application sees the forwarded HTTPS scheme/host using sanitized request diagnostics or proxy logs.
3. For Flutter Web, preflight an API call from the deployed web origin and confirm the expected `Access-Control-Allow-Origin`; confirm an unapproved origin is not allowed. Native app tests should instead verify HTTPS reachability and certificate validation.

## 4. Organizer authentication corrections

### Existing flow

`POST /api/auth/login` accepts `LoginRequest` JSON (`email`, `password`); bean validation checks nonblank values and email format. `UserService.login` calls `AuthenticationManager`; the configured DAO provider loads the email from `users`, compares the submitted password with the stored BCrypt hash, then returns `token`, `refreshToken`, and a `user` object including `role`. The access token is signed with `JWT_SECRET`; on later requests the JWT filter reloads the account and its current role from the DB. Access to `/api/organizer/**` requires `ROLE_ORGANIZER`.

There are no separate `roles` / `role_assignments` tables in this implementation. A migration that only copied accounts or used a different schema field for role/password will not satisfy this code.

### Proposed correction and exact files

| File | What is wrong / when it applies | Proposed correction | How to test |
|---|---|---|---|
| [`application.yml`](src/main/resources/application.yml) and a new `src/main/resources/application-prod.yml` | Base configuration provides a known development JWT fallback and uses Hibernate `ddl-auto: update`. Missing production secrets may appear to work insecurely; automatic schema updates are not a substitute for reviewed data migration. | For the production profile, require `JWT_SECRET` (at least 32 bytes) with no fallback, require real datasource values, and use `ddl-auto: validate` after applying explicit migrations. Keep development settings isolated. Set one stable secret shared by replicas; never commit its value. | Start with `SPRING_PROFILES_ACTIVE=prod` and missing/short secrets: startup must fail clearly. Start with valid secret/DB: health check and login work; restart/scale and verify existing tokens remain valid. |
| Production DB migration (new migration under [`database/migrations/`](database/migrations/), exact SQL/name depends on the real schema) | The checked-in bootstrap schema and current entities disagree; there is no checked-in user/event migration or data-copy procedure. Actual production state is unknown, so a safe exact SQL migration cannot be authored from this repository alone. | First compare production table definitions and anonymized row counts to the current entity mappings. Back up, then write a reviewed, idempotent migration that maps existing password hashes and roles into the current columns and fills required event ownership columns without losing records. Do not reset production users or replace password hashes with plaintext. | Apply to a production-like copy, verify user counts and role distribution, verify stored password hashes are BCrypt-compatible without exposing hashes, and test organizer login plus event access before promoting. |
| [`GlobalExceptionHandler.java`](src/main/java/com/ticketmaster/ticketmaster/common/exception/GlobalExceptionHandler.java) | Bad credentials intentionally return generic 401 but are not logged here; repository evidence therefore cannot distinguish failures from production logs. | If existing platform access logs are insufficient, add sanitized auth outcome/exception logging (never password, token, or full credential payload) and correlate with request IDs. Preserve the generic client error. | Exercise bad password, missing account, invalid token, DB outage, and non-organizer access; confirm status distinctions and safe diagnostic logs with no secrets/credential values. |
| [`SecurityConfig.java`](src/main/java/com/ticketmaster/ticketmaster/config/SecurityConfig.java) | `/api/events` creation currently requires authentication but not an organizer role, despite its organizer description. This is separate from the observed upload authorization and may be intentional legacy behavior. | Confirm product policy. If only organizers may create events, add a POST-specific `/api/events` matcher requiring `ORGANIZER`; retain ownership checks and all existing protections. Do not change this until confirming customer workflows. | Verify unauthenticated and customer requests are denied if policy is organizer-only; verify organizer can create and only the owner can edit/publish. |

### Production checks before changing code

1. Confirm production DB connection points to the intended online database; inspect safe table/column metadata, not credentials.
2. Check for the organizer account by exact email in production and verify one `users` row with `role='ORGANIZER'`. Do not retrieve or print password hashes. Confirm event `organizer_id` and `organizer_username` agree with that account.
3. Confirm the stored password value is a compatible BCrypt hash. If the old system used another hash, use a planned password-reset/hash-upgrade flow; do not migrate plaintext passwords or bypass authentication.
4. Verify the app receives the intended stable `JWT_SECRET`; a mismatch across instances or a changed secret explains invalid-token behavior after login, but not a bad-password login response.
5. Distinguish outcomes: 400 validation, 401 bad credentials/absent or invalid token, 403 authenticated user lacking organizer role/ownership, 5xx DB/config failure. Current bad-password handling returns a generic 401.

## 5. Image upload and persistence corrections

### Existing flow

`POST /api/organizer/events/{eventId}/image` uses `multipart/form-data` and requires part name `file`. The request must include `Authorization: Bearer <access-token>`. Spring checks the 2 MiB request/file limit; service code verifies JPG/PNG magic bytes and checks that the authenticated organizer owns the event. The file is written to `<app.uploads-dir>/events/<random-name>`, the database stores `/uploads/events/<random-name>`, and the response is `{ "coverImagePath": "/uploads/events/<random-name>" }`.

The backend's multipart contract is internally consistent. It does not store image bytes in MariaDB or object storage. The production persistence outcome depends on the host's volume/disk configuration.

### Proposed correction and exact files

| File/configuration | What is wrong / when it applies | Proposed correction | How to test |
|---|---|---|---|
| Production platform volume configuration; [`docker-compose.yml`](docker-compose.yml) is the existing Compose example | Compose has a persistent `ticketmaster_uploads` volume, but no production host config is available. If the deployed host uses an ephemeral container filesystem, uploads disappear on redeploy/restart. | Mount a persistent volume at the configured upload directory and set `APP_UPLOADS_DIR` to that mount. If the selected host cannot provide persistent filesystem storage, plan object storage as a separate change rather than assuming container files persist. | Upload a cover, verify the returned path is fetchable, restart/redeploy the service, and fetch the same path again. Check available disk space, owner/write permissions, and behavior on every replica. |
| [`EventImageService.java`](src/main/java/com/ticketmaster/ticketmaster/events/service/EventImageService.java) and [`UploadResourceConfig.java`](src/main/java/com/ticketmaster/ticketmaster/config/UploadResourceConfig.java) | No backend contract defect is evident if the configured directory is writable and persistent. | No code change is indicated before checking deployed `APP_UPLOADS_DIR`, mount, and permissions. Keep validation, role, and ownership checks. | Upload valid JPG and PNG under 2 MiB; verify oversize/unsupported files fail, non-owner and non-organizer requests are denied, and successful file GET returns 200. |
| Flutter upload caller (not present in this repository) | Client's multipart encoding, field name, token attachment, and HTTPS endpoint cannot be verified. | When client source is available, use multipart field `file`, let the HTTP library set the multipart `Content-Type` boundary, and attach the bearer token. Do not manually set a boundary-less `multipart/form-data` header. | Inspect the actual request in a test/proxy capture with secrets redacted; confirm POST path, part name, boundary, file size, Authorization header, and 2xx response. |

## 6. Event image retrieval and Flutter display

- Current API field name is `coverImagePath` (camel case), including in `EventResponse` and `EventImageResponse`.
- The value is a relative path, not an absolute URL or filesystem path. A client must resolve it against the deployed API origin; a path beginning with `/` should resolve from the origin root.
- `/uploads/**` is served from the configured filesystem directory and is public. Uploaded files should be reachable at `https://<public-api-host>/uploads/events/<filename>` when the proxy routes that path and storage is present.
- No production event JSON, database image-path values, live URL, or Flutter model/widget exists here to compare. It is not possible to confirm a localhost/old-domain path or test direct image retrieval.
- No Flutter file-specific edit can responsibly be named without the client source. When supplied, inspect the event JSON key mapping, nullable path handling, base URL joining, HTTPS policy, `Image.network`/equivalent loading/error states, and 401/404 behavior. Do not construct URLs from local filesystem paths.

**Verification once production host and client are available:** fetch a published event and confirm `coverImagePath`; resolve it against the HTTPS API origin; GET the resolved URL without credentials and confirm 200 plus an image content type. Repeat after an application restart. In the app, test null path, slow network, 404, and valid image states.

## 7. Required production configuration

Provide these through the hosting platform's secret/configuration manager, not source control:

| Setting | Requirement |
|---|---|
| `SPRING_DATASOURCE_URL` | JDBC URL for the actual production database; use provider-required TLS parameters and network allow-listing. Do not copy the localhost Compose URL. |
| `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD` | Least-privilege application DB credentials. Keep separate from database administrator credentials. |
| `JWT_SECRET` | Random secret of at least 32 UTF-8 bytes, stable across instances/restarts and never the checked-in fallback. Rotation intentionally invalidates existing tokens unless a rotation strategy is implemented. |
| `SPRING_PROFILES_ACTIVE` | Use a production profile, not `dev`; the current Compose file explicitly selects `dev`. |
| `APP_UPLOADS_DIR` | Absolute path to a persistent writable mount (for example `/app/uploads` only when that mount is actually configured). |
| `API_PUBLIC_URL` | Only needed if adopting a static/configured OpenAPI server URL because forwarded headers cannot reliably express the public URL. Must be the actual HTTPS origin; no secret. |
| CORS allowed origins | Explicit deployed Flutter Web origins if using a browser build. Current code permits localhost only. Not required for native Flutter's CORS policy. |
| `GOOGLE_CLIENT_ID` / `GOOGLE_CLIENT_SECRET` | Required only for Google login configuration; verify the deployed client ID matches the client app. |
| `PAYCHANGU_SECRET_KEY`, `PAYCHANGU_CALLBACK_URL`, `PAYCHANGU_RETURN_URL`, optional `PAYCHANGU_WEBHOOK_SECRET` | Payment-only settings; callback/return URLs must use the public HTTPS API hostname. |
| `APP_DEMO_PAYMENT_ENABLED` | Keep false in production. Do not activate development demo payment routes. |

`MARIADB_ROOT_PASSWORD` and `MARIADB_DATABASE` are used by the local Compose database container; do not assume they configure an externally managed database. Never put real values in this report or commit them.

## 8. Database migration checks

1. Take a verified backup and compare production schema metadata against current JPA entities before applying any migration.
2. Verify table/column names and types for `users.email`, `users.password`, `users.role`, `events.organizer_id`, `events.organizer_username`, and `events.cover_image_path`, plus current ticket/event relationships.
3. Confirm row counts and role distribution before/after migration. Preserve user IDs where event ownership references them.
4. Preserve compatible password hashes exactly; if hashes are not BCrypt-compatible, define a secure reset/rehash process.
5. Confirm all existing image-path values are relative `/uploads/events/...` paths and that the referenced files were copied to persistent storage. DB migration alone does not migrate the uploaded files.
6. Apply migrations to a production-like copy first. Once explicit migrations are complete, use production schema validation rather than relying on `ddl-auto:update`.
7. The checked-in payment migrations do not establish completeness for user/event data migration. No evidence in this repository confirms the online database migration ran successfully.

## 9. Logs and diagnostics

No production log access was available. The application maps bad credentials to a generic 401 in [`GlobalExceptionHandler.java`](src/main/java/com/ticketmaster/ticketmaster/common/exception/GlobalExceptionHandler.java); unexpected exceptions are logged with method/path and stack trace. Spring Security log level is INFO in [`application.yml`](src/main/resources/application.yml). Do not enable credential/token/body logging.

Correlate production request logs by request ID and status for `POST /api/auth/login`, organizer API requests, `POST /api/organizer/events/{id}/image`, public `GET /uploads/...`, and `/v3/api-docs`. Check database connection/startup failures, 401 versus 403, multipart 400/413 responses, filesystem permission errors, and proxy 404/502 responses. Redact email addresses where not needed, Authorization headers, cookies, passwords, JWTs, and database URLs/credentials.

## 10. Prioritized implementation plan

1. **Confirm HTTPS path:** obtain the production API hostname and proxy/ingress configuration; verify forwarded scheme/host and live OpenAPI server URL. Correct proxy forwarding first; only add configured OpenAPI `servers` if necessary.
2. **Restore organizer sign-in:** inspect production datasource target, account presence, role, compatible hash, and stable `JWT_SECRET`; reproduce login against production-like data and distinguish 401 from 5xx.
3. **Validate schema/data migration:** compare production schema to the current entities, back up, then prepare a reviewed migration for missing/current user and event fields. Do not assume the checked-in legacy `schema.sql` is the production schema.
4. **Prove persistent image storage:** verify mount, permissions, configured path, and file existence; perform upload → GET → restart → GET before migrating or replacing files.
5. **Verify the returned event path:** fetch a production event, confirm `coverImagePath`, then directly fetch the HTTPS URL. Repair migrated path/file mismatches without exposing server filesystem paths.
6. **Audit the Flutter client:** obtain the Flutter repository/source and inspect configured API origin, TLS behavior, multipart call, Authorization header, JSON key mapping, URL resolution, and image error/loading UI. Update exact client files only after confirming their names and current behavior.
7. **Harden production profile and CORS:** require production secrets, validate rather than auto-update the schema, use explicit web origins where needed, and ensure production does not run the dev seed/profile. Revisit organizer-only event creation policy separately.

## 11. Deployment verification checklist

- [ ] Public API certificate is valid; API, Swagger UI, OpenAPI server URL, login, and image URLs all remain HTTPS.
- [ ] Proxy forwards and overwrites trusted original scheme/host headers; application has no unintended public HTTP endpoint.
- [ ] Production profile is active; dev seeding, privileged self-registration, and demo payment are disabled.
- [ ] Startup fails on missing/short JWT secret or invalid DB configuration; stable secret is shared by all instances.
- [ ] Production DB schema matches current entity mappings; user/event migration was backed up, staged, and verified.
- [ ] Organizer account exists with `ORGANIZER` role and a compatible password hash; event ownership rows match.
- [ ] Login returns 200 and both tokens; organizer endpoint succeeds with bearer token; customer/non-owner access remains denied.
- [ ] Upload uses multipart field `file`, valid bearer token, and an owned event; valid JPG/PNG succeeds, invalid/oversized files fail safely.
- [ ] Uploaded file remains accessible after restart/redeploy and from each serving replica.
- [ ] Public event response contains expected `coverImagePath`; direct HTTPS image GET returns 200 and image content.
- [ ] Flutter Web CORS (if applicable) allows only expected production origins; native Flutter validates TLS and uses the deployed API origin.
- [ ] Flutter displays valid images and handles null, loading, and failed-image cases.
- [ ] Logs expose useful request/status and server-side failure context without logging credentials, tokens, or request secrets.
