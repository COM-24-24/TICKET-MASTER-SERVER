# Railway Deployment Mismatch Verification

## Result

The corrected OpenAPI configuration is present on GitHub `main`, but the live Railway API still serves the old HTTP-generated server URL. The deployed commit and image cannot be read from this workspace because Railway project access/metadata is unavailable.

The evidence strongly indicates Railway is using an older release/image or branch. In particular, the checked-in `v0.2.0` release tag points to a commit that does not contain the fix, and the checked-in Compose file references image tag `0.2.0`. Whether Railway actually uses that image is unknown and must be confirmed in Railway.

**Production final URL:** Not verified as HTTPS. The latest live response during this investigation remains:

```text
http://ticket-master-server-production.up.railway.app
```

## Branch comparison

| Branch/ref | Commit | Contains corrected OpenAPI config? |
|---|---|---|
| `main` / `origin/main` | `b7f5719d2df81a80b2ac748e6d9f2aeff57456b6` — `fixed swagger openapi config http method` | Yes |
| `feature/app-aligned-backend` / `origin/feature/app-aligned-backend` | `54a31cb6e47c253e1f260dd722634c136ca6cae0` — `Document profile ownership and cover image rules` | No |

`feature/app-aligned-backend` is an ancestor of `main`; the feature branch has no commits that would be lost by deploying `main`. `main` contains the feature tip plus subsequent commits, including `b7f5719`.

The corrected source configures `OpenApiConfig` with `app.public-api-url`. Base [`application.yml`](src/main/resources/application.yml) defaults this to `https://ticket-master-server-production.up.railway.app`; `APP_PUBLIC_API_URL` may override it. The `dev` and `test` profiles use localhost fallbacks.

## Workflow and image findings

- [`.github/workflows/backend-image.yml`](.github/workflows/backend-image.yml) triggers on pushes to `feature/app-aligned-backend` and tags matching `v*`. It does **not** trigger on pushes to `main`.
- The workflow publishes `ghcr.io/${{ github.repository_owner }}/ticketmaster-backend` with metadata tags:
  - branch reference (for the selected branch),
  - commit SHA,
  - semantic version from a `v*` tag (for example `v0.2.0` becomes `0.2.0`).
- The repository has tag `v0.2.0` at commit `d4dbb56b3e36c71f0685121a58abcb3f822ac2fc` (`fixed port server and jwt key`, 2026-11-17). The OpenAPI configuration at that tag has no explicit server URL and no `app.public-api-url`. It predates `b7f5719`.
- [`docker-compose.yml`](docker-compose.yml) references `ghcr.io/com-24-24/ticketmaster-backend:0.2.0`. The [`Dockerfile`](Dockerfile) builds the JAR from the checked-out source.
- No Railway deployment file/configuration was found. GitHub Actions listings exposed no workflow runs for the checked branches. An unauthenticated GHCR tag-list request returned 401, so the actual published registry tags/digests could not be enumerated.
- **Actual Railway source branch, deployed commit, and image digest/tag:** Unknown; they are not exposed by the repository or public API checks available here.

## Railway runtime configuration

Railway's private project settings and Variables cannot be inspected here. Verify these in the Railway project:

1. **Service → Settings → Source:** confirm repository is `COM-24-24/TICKET-MASTER-SERVER`.
2. **Connected branch:** determine whether it is `main` or `feature/app-aligned-backend`. If it is the feature branch, it does not contain the fix. Switching to `main` preserves feature-branch work because `main` includes that branch's tip and later commits.
3. **Deployment details:** open the active deployment and inspect commit SHA, source branch, build method, and build logs. Confirm the deployment corresponds to `b7f5719` or a later commit.
4. **If the service uses a Docker image:** inspect the exact image reference and digest. `ghcr.io/com-24-24/ticketmaster-backend:0.2.0` is based on a pre-fix source tag. Confirm that a new image from the corrected source was built and that Railway uses it.
5. **Variables:** inspect `SPRING_PROFILES_ACTIVE` and `APP_PUBLIC_API_URL`. `APP_PUBLIC_API_URL` must be exactly `https://ticket-master-server-production.up.railway.app`. If the `dev` profile is active, explicitly set this variable because the dev fallback is `http://localhost:8082`.
6. **Redeploy:** deploy the corrected source/image and wait for the deployment to become active before checking Swagger. Avoid changing or overwriting the old `0.2.0` image/tag; retain it as a rollback option.

## Safest deployment route

First identify whether Railway builds repository source or pulls a registry image:

- **Railway source build:** select the existing repository's `main` branch and deploy commit `b7f5719` or later. This does not discard feature-branch changes because `main` includes the feature branch tip. Preserve Railway's existing variables and database attachments.
- **Railway image source:** create a new immutable release/image from the corrected `main` source (for example, a new semantic version or SHA-tagged build), wait for the image build to succeed, then update Railway to that new reference. Do not reuse the older `0.2.0` tag. The current workflow can publish a `v*` tag; if publishing from `main` without a version tag is required, the workflow trigger/tagging policy needs a deliberate change.

Do not alter application authentication, JWT, database, or Flutter configuration for this deployment mismatch. No workflow or Railway setting was changed during this investigation because Railway's active deployment method is unknown.

## Verification

- Local Spring-context test uses an HTTPS `app.public-api-url` and verifies the generated `/v3/api-docs` has exactly one HTTPS server entry.
- `.\mvnw.cmd -B -Dtest=TicketmasterApplicationTests test` — **BUILD SUCCESS**, 2 tests passed.
- Live production `/v3/api-docs` was fetched during this investigation and still advertised `http://ticket-master-server-production.up.railway.app` with description `Generated server url`.
- **Post-deployment production verification:** Not possible until Railway deploys the corrected source/image. The current observed production URL does not meet the expected HTTPS value.

After redeploy, verify `/v3/api-docs` returns:

```json
{
  "servers": [
    {
      "url": "https://ticket-master-server-production.up.railway.app"
    }
  ]
}
```

Then confirm Swagger “Try it out” uses HTTPS. Test login with an authorized account; authentication and security behavior were not changed.
