# Railway Swagger Server URL Diagnosis

## Summary

The local source on `origin/main` already contains the explicit HTTPS OpenAPI server configuration. The live Railway document still advertises an HTTP server with Springdoc's description `Generated server url`. A Spring-context test in this checkout confirms that Springdoc emits the configured HTTPS server locally. This points to Railway not running the corrected app configuration (for example, an older deployment/image), or to Railway runtime configuration overriding the property.

The exact Railway deployment commit, active profile, and environment variable values cannot be inspected from this workspace. Therefore, a stale Railway deployment is the strongest evidence-based explanation, but the exact deployment-side cause remains unconfirmed. No application configuration correction is justified by the local test; the required next step is to align Railway's deployed source/image and runtime variables with the current `main` configuration.

## Findings

### OpenAPI configuration and local document

- Spring Boot is 3.3.5; Springdoc is 2.6.0 ([`pom.xml`](pom.xml)).
- There is one OpenAPI bean, [`OpenApiConfig.java`](src/main/java/com/ticketmaster/ticketmaster/config/OpenApiConfig.java). It injects `${app.public-api-url}` and explicitly adds it as the OpenAPI server. It retains the existing HTTP Bearer/JWT scheme and global security requirement.
- Base [`application.yml`](src/main/resources/application.yml) defines:

  ```yaml
  server:
    forward-headers-strategy: framework
  app:
    public-api-url: ${APP_PUBLIC_API_URL:https://ticket-master-server-production.up.railway.app}
  ```

- [`application-dev.yml`](src/main/resources/application-dev.yml) defaults this property to `http://localhost:8082`; [`application-test.yml`](src/test/resources/application-test.yml) does likewise for tests. An `APP_PUBLIC_API_URL` environment variable overrides those defaults.
- There are no other `@OpenAPIDefinition`, `@Server`, `GroupedOpenApi`, or OpenAPI bean declarations in application source. The only other HTTP URL found is the stale, checked-in documentation snapshot [`docs/api-docs.json`](docs/api-docs.json), which is not the live Swagger document configuration.
- Live `/v3/api-docs/swagger-config` returns `url: "/v3/api-docs"` and no grouped `urls`, so Swagger UI is loading the default OpenAPI document. Its initializer contains the Springdoc default Petstore URL as fallback, but also loads `/v3/api-docs/swagger-config`; it does not point Swagger at a separate application document.
- The live `/v3/api-docs` response still contains:

  ```json
  {
    "url": "http://ticket-master-server-production.up.railway.app",
    "description": "Generated server url"
  }
  ```

  This does not match the explicit-server response expected from the current `OpenApiConfig` configuration.

### Git/deployment evidence

- Current local `main` and `origin/main` point to commit `b7f5719d2df81a80b2ac748e6d9f2aeff57456b6` (`fixed swagger openapi config http method`). That commit contains the explicit `servers(...)` configuration and HTTPS default.
- `origin/feature/app-aligned-backend` points to `54a31cb6e47c253e1f260dd722634c136ca6cae0`, which does **not** contain the fix commit.
- [`.github/workflows/backend-image.yml`](.github/workflows/backend-image.yml) builds/publishes on pushes to `feature/app-aligned-backend` and version tags; it does not trigger on pushes to `main`. The GitHub Actions listing returned no runs for either branch filter.
- No Railway project/service/deployment metadata is available here, so it is unknown whether Railway deploys directly from GitHub `main`, from the older feature branch, or from a GHCR image. The exact commit currently running on Railway cannot be proven.
- The local `.env` and current shell do not set `SPRING_PROFILES_ACTIVE` or `APP_PUBLIC_API_URL`. Those local values do not reveal Railway Variables.

### Endpoint and security

- `POST /api/auth/login` is registered in [`AuthController.java`](src/main/java/com/ticketmaster/ticketmaster/user/controller/AuthController.java) and is present in the live OpenAPI document.
- [`SecurityConfig.java`](src/main/java/com/ticketmaster/ticketmaster/config/SecurityConfig.java) continues to permit `/api/auth/**`, `/swagger-ui/**`, and `/v3/api-docs/**`, and permits OPTIONS. Swagger and the API share the same origin; CORS is not needed to correct this URL scheme.
- No authentication, authorization, JWT, or CORS changes were made.

## Local versus production comparison

| Source | Document server URL | Result |
|---|---|---|
| Current Spring-context test, `app.public-api-url=https://ticket-master-server-production.up.railway.app` | `https://ticket-master-server-production.up.railway.app` | Passed; one server entry returned by actual `GET /v3/api-docs` through MockMvc |
| Current source default in `application.yml` | `https://ticket-master-server-production.up.railway.app` | Correct unless overridden by profile/environment |
| Live Railway `/v3/api-docs` | `http://ticket-master-server-production.up.railway.app` with `Generated server url` description | Still incorrect; does not match the intended configured output |
| Existing `OpenApiConfigTest` | HTTPS when passed an HTTPS constructor argument | Passed previously, but it only tested manual construction; it did not verify Spring property binding or Springdoc serialization |

The existing unit test's limitation is addressed by adding a Spring-context request assertion to [`TicketmasterApplicationTests.java`](src/test/java/com/ticketmaster/ticketmaster/TicketmasterApplicationTests.java). It verifies the configured value in the generated `/v3/api-docs`, not just the `OpenAPI` bean in isolation.

## Confirmed cause and remaining uncertainty

**Confirmed:** The active production OpenAPI document is still being served with an HTTP-generated server URL. The expected explicit HTTPS URL is produced locally by the current source, and the current GitHub `main` contains that source.

**Strongly indicated:** Railway is not running this corrected configuration (stale branch/image/deployment), because its document still identifies the server as `Generated server url`.

**Not confirmed:** Whether Railway is deploying an older commit/image or whether its active profile/`APP_PUBLIC_API_URL` overrides the base property. Railway's deployment metadata and Variables were not accessible. An `APP_PUBLIC_API_URL` set to HTTP would be a direct override to correct, but it cannot be claimed to exist based on this evidence.

## Changes and verification

- Application configuration: **no change in this task**. It is already set to the expected HTTPS URL on the base profile and remains environment-overridable.
- Test file changed: [`TicketmasterApplicationTests.java`](src/test/java/com/ticketmaster/ticketmaster/TicketmasterApplicationTests.java), adding a MockMvc test for the actual generated OpenAPI response under an HTTPS property override.
- Verification command: `.\mvnw.cmd -B -Dtest=TicketmasterApplicationTests test` — **BUILD SUCCESS**, 2 tests passed, including the generated-document assertion.
- Production verification: repeated GET of the live `/v3/api-docs` still returned HTTP. No production login was attempted, and no Railway deployment was triggered from this workspace.

## Required Railway checks

1. In Railway, inspect the service's **Deployments** details and confirm the deployed commit is `b7f5719d2df81a80b2ac748e6d9f2aeff57456b6` or a later commit containing the `OpenApiConfig` change.
2. Confirm the service deploys from `main`, or merge/cherry-pick the fix into the configured branch. If it uses GHCR, ensure Railway is pulling an image built from the corrected commit; the checked-in image workflow currently does not publish on `main` pushes.
3. Inspect the active Railway profile. If `SPRING_PROFILES_ACTIVE=dev`, set the Railway variable `APP_PUBLIC_API_URL` explicitly to `https://ticket-master-server-production.up.railway.app`; otherwise the dev profile's fallback is localhost. Also ensure no variable overrides it with `http://`.
4. Redeploy/restart the corrected service, then fetch `/v3/api-docs` again and check that `servers[0].url` is exactly `https://ticket-master-server-production.up.railway.app` and no generated HTTP server is present.
5. In Swagger UI, verify the login request uses the HTTPS origin. Test with an authorized account and confirm the usual token response.
