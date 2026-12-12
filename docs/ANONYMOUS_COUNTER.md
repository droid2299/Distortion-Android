# Zero-ID Anonymous Active-User Counter

Distortion includes an **opt-out, zero-ID anonymous counter** that estimates daily and monthly app activity without storing user identifiers in the counter. It cannot verify unique people: reinstallations, multiple devices, retries and deliberately repeated public requests can inflate the totals.

## How It Works

1. **Deduplication stays on your phone:** The app saves two local calendar strings (`last_day` and `last_month`) in private `SharedPreferences`. They never leave the phone.
2. **One tiny, unlinkable ping per day/month:** When the UTC calendar day or month rolls over (and the feature is enabled), Distortion sends one HTTPS `POST` with an empty/generic `User-Agent: Distortion` and this exact ~28-byte payload:
   ```json
   {"d":true,"m":true,"v":"1.2"}
   ```
   - `d`: `true` once per UTC day (`+1` to today's active count)
   - `m`: `true` once per UTC month (`+1` to this month's active count)
   - `v`: coarse `major.minor` version only (no build number or beta hash)
3. **Zero PII & zero identifiers:** No `ANDROID_ID`, no random UUID, no device model, no OS version, no Spotify account or Guest status, and no listening data. Monday's ping and Tuesday's ping from the same phone are completely unlinkable.
4. **Opt-out anytime:** Users can inspect the exact payload and toggle it off in **Settings → App → Anonymous User Count** (Signed-In) or **Library → Anonymous User Count** (Guest).

## Deploying the Free Cloudflare Worker (\$0/month)

Cloudflare Workers' free tier handles up to **100,000 requests/day** for free:

1. Create a Worker from [docs/anon_counter_worker.js](anon_counter_worker.js) and configure a SQLite Durable Object binding named `ACTIVE_COUNTER` for the exported `ActiveCounter` class. Add a Durable Object class migration in the Worker configuration; see [Cloudflare's migration guide](https://developers.cloudflare.com/durable-objects/reference/durable-objects-migrations/).
2. If upgrading an existing installation, retain its `COUNTER_KV` binding as read-only: historical counts are added to new Durable Object counts. Back up the namespace before deployment and keep it bound for as long as the old history is needed.
3. Add a secret `STATS_TOKEN` (any random secret string). Deploy and test in a separate staging Worker before replacing a live endpoint. Public counts are estimates: unauthenticated clients can submit repeated pings.
4. Deploy the Worker (e.g., `https://distortion-count.<your-subdomain>.workers.dev`).
5. In your GitHub repository **Settings → Secrets and variables → Actions → Variables**, add:
   - Name: `DISTORTION_ANON_COUNTER_URL`
   - Value: `https://distortion-count.<your-subdomain>.workers.dev/ping`
6. Check your live DAU / MAU / version counts anytime:
   - **Public Open Telemetry Dashboard:** [droid2299.github.io/Distortion-Android/stats.html](https://droid2299.github.io/Distortion-Android/stats.html) (reads the 60-second edge-cached `/public-stats` endpoint)
   - **Uncached Maintainer Endpoint:**
     ```bash
     curl -H "Authorization: Bearer YOUR_STATS_TOKEN" \
       https://distortion-count.<your-subdomain>.workers.dev/stats
     ```

*(Local and fork builds without `DISTORTION_ANON_COUNTER_URL` configured send zero network requests.)*
