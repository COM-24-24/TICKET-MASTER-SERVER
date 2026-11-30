# Railway Swagger UI Mixed Content Fix

## Confirmed root cause

The live OpenAPI document at `https://ticket-master-server-production.up.railway.app/v3/api-docs` advertised this server:

```json
{
  "url": "http://ticket-master-server-production.up.railway.app",
  "description": "Generated server url"
}
```

Swagger UI uses the OpenAPI `servers` URL as the base for “Try it out”. That makes its login request HTTP even though the UI itself was loaded over HTTPS; the browser blocks it as mixed content.

The repository had no hardcoded server URL, `@Server`, or competing OpenAPI bean. The configured Spring Boot version is 3.3.5, and [`application.yml`](src/main/resources/application.yml) already sets `server.forward-headers-strategy: framework`. Despite that, the **observed deployed OpenAPI response** was HTTP. The exact Railway-side reason the request-derived scheme was HTTP (for example, headers not reaching the app or the deployed revision differing from this checkout) cannot be proven from repository access alone.

The login endpoint is registered as `POST /api/auth/login` in [`AuthController.java`](src/main/java/com/ticketmaster/ticketmaster/user/controller/AuthController.java). The path appears in the live OpenAPI document, so the evidence points to the generated base URL, not a missing endpoint.

## Files inspected

- [`pom.xml`](pom.xml): Spring Boot 3.3.5 and Springdoc dependency versions.
- [`OpenApiConfig.java`](src/main/java/com/ticketmaster/ticketmaster/config/OpenApiConfig.java): sole OpenAPI bean; previously had no server declaration.
- [`application.yml`](src/main/resources/application.yml): forward-header strategy and Springdoc path.
- [`application-dev.yml`](src/main/resources/application-dev.yml) and [`application-test.yml`](src/test/resources/application-test.yml): profile-specific settings.
- [`AuthController.java`](src/main/java/com/ticketmaster/ticketmaster/user/controller/AuthController.java): login mapping.
- [`SecurityConfig.java`](src/main/java/com/ticketmaster/ticketmaster/config/SecurityConfig.java): Swagger/login authorization and CORS.
- [`JwtAuthenticationFilter.java`](src/main/java/com/ticketmaster/ticketmaster/security/JwtAuthenticationFilter.java): confirmed no forwarded-header handling or proxy override.

Live checks performed before code changes:

- `/v3/api-docs` returned the HTTP `servers[0].url` shown above.
- `/v3/api-docs/swagger-config` used relative `/v3/api-docs` for the document URL. It also exposed an HTTP `oauth2RedirectUrl`; this app configures HTTP Bearer/JWT rather than OAuth, so that value is not the base URL used for the login operation.
- Swagger UI HTML loaded over HTTPS.

## Exact files modified

1. [`OpenApiConfig.java`](src/main/java/com/ticketmaster/ticketmaster/config/OpenApiConfig.java)
   - **Before:** no explicit `servers`; Springdoc generated a URL from the request and exposed HTTP in the deployed document.
   - **After:** adds one OpenAPI server from the configured `app.public-api-url`.
   - Existing bearer security scheme and requirement are unchanged.

2. [`application.yml`](src/main/resources/application.yml)
   - Adds `app.public-api-url`, defaulting to `https://ticket-master-server-production.up.railway.app`.
   - `APP_PUBLIC_API_URL` can override the non-secret public API origin for other deployment domains.
   - Existing forwarded-header strategy is unchanged.

3. [`application-dev.yml`](src/main/resources/application-dev.yml)
   - Defaults the OpenAPI server to `http://localhost:8082` in the dev profile; `APP_PUBLIC_API_URL` can still override it.

4. [`application-test.yml`](src/test/resources/application-test.yml)
   - Defaults the OpenAPI server to localhost in the test profile to prevent tests from advertising a production host.

5. [`OpenApiConfigTest.java`](src/test/java/com/ticketmaster/ticketmaster/config/OpenApiConfigTest.java)
   - Adds a focused test that the configured HTTPS server is emitted and the Bearer security scheme remains present.

## Why this fixes the browser error

The generated OpenAPI object now contains the explicit public HTTPS origin instead of asking Swagger UI to use the request-derived HTTP origin. “Try it out” therefore resolves `/api/auth/login` to:

```text
https://ticket-master-server-production.up.railway.app/api/auth/login
```

This keeps Spring's existing forwarded-header support for other request-derived behavior, does not enable internal TLS, and does not change the endpoint, token generation, authentication rules, authorization, CORS, or Flutter code.

Swagger and the API share the same origin, so CORS is not required for this request. Existing Security configuration continues to permit `/swagger-ui/**`, `/v3/api-docs/**`, and `/api/auth/**`; it also permits OPTIONS requests. No Security or CORS changes were made.

## Build and verification results

- `.\mvnw.cmd -B -Dtest=OpenApiConfigTest package` — **BUILD SUCCESS**; 1 focused test passed, 0 failures/errors.
- `git diff --check` — passed.
- Pre-change live OpenAPI check — **confirmed HTTP server URL**, establishing the problem.
- Post-change Railway check — **not yet available**. The public Railway deployment still returned the old HTTP server URL when checked after the local code change. No Railway deployment controls or credentials were available in this workspace, so the fix has not been deployed.
- No production login was attempted: valid account credentials were not provided. The controller mapping and live OpenAPI path confirm endpoint registration, but token issuance after a new Railway deployment remains to be verified.
- Flutter was not modified. The change is limited to OpenAPI server metadata and profile configuration; Flutter login, event retrieval, and ticket purchasing were not executable from this backend-only workspace.

## Deployment verification required

Deploy this revision to Railway (or ensure the deployed service builds from it). If Railway has `SPRING_PROFILES_ACTIVE=dev`, set the Railway variable `APP_PUBLIC_API_URL` explicitly to:

```text
https://ticket-master-server-production.up.railway.app
```

Then verify:

1. `GET /v3/api-docs` returns `servers[0].url` equal to the HTTPS origin.
2. Swagger UI “Try it out” sends login to `https://ticket-master-server-production.up.railway.app/api/auth/login`.
3. A browser reports no Mixed Content error; test login with an authorized account and confirm the normal token response.
4. Flutter login, event retrieval, and ticket purchasing still work against the same deployment.

## Remaining issues

- Production deployment validation, including a real authenticated login/token response, is pending redeployment and authorized test credentials.
- If an OAuth flow is added later, configure and verify the `oauth2RedirectUrl` separately; the currently observed HTTP OAuth redirect setting is not used by the app's Bearer/JWT login scheme.
- This fix makes Swagger's API request origin deterministic; it does not diagnose why the prior deployed revision generated HTTP despite the checked-in forwarded-header strategy.
