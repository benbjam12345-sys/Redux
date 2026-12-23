# Kernel Launcher Community Catalog

This service stores ZIP submissions and makes clean, validated submissions public for every launcher user. The shared URL is configured in the APK as:

`https://kernel-launcher-catalog-benbjam12345.onrender.com`

## Deploy once

1. Connect your GitHub account to Render.
2. In Render, choose **New → Blueprint**.
3. Select repository `benbjam12345-sys/Redux` and branch `kernel-launcher-community-mods`.
4. Choose the root `render.yaml` file and deploy the blueprint.
5. Wait for the service health check to pass at `/api/health`.

The service uses a persistent 10 GB disk, so this blueprint selects Render's Starter plan. A persistent public ZIP catalog needs durable storage; don't change this to an ephemeral free instance for a real shared catalog.

The APK is already configured to use the service's expected URL. If Render says that the subdomain is unavailable and assigns a different URL, update `publisherApi` in `kernel-patch/app/config.js` and rebuild the APK.

## Behavior

- Actual ZIP uploads only; no direct-link field.
- Optional PNG/JPEG/WebP profile image, maximum 5 MiB.
- ZIP path/duplicate/symlink/encryption checks, expanded-size bounds, exactly one `run.sh`, syntax validation, and rejection of placeholder scripts.
- Three submissions per hour and eight per day per source IP, plus duplicate SHA-256 detection.
- Clean validated submissions are published to the shared catalog immediately. Simple high-risk patterns are placed in the review queue.
- The service inspects scripts but never executes them.
- Users must explicitly choose to download/install a mod. A downloaded root script can modify a headset, so only install ZIPs from creators you trust.
- There is no application-level compressed ZIP size cap (`MAX_UPLOAD_BYTES=0`). Hosting request-body limits, available storage, and the 4 GiB expanded-archive guard still apply; there is no physically unlimited upload size.
