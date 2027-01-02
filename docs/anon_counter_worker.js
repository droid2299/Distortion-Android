/**
 * Distortion — Zero-ID Anonymous Active-User Counter (Cloudflare Worker)
 * License: GPL-3.0 (see LICENSE.md)
 *
 * Privacy guarantee (auditable right here in the repository):
 * - No client identifiers, IP addresses or request metadata in counter storage.
 * - Accepts ONLY `{ "d": boolean, "m": boolean, "v": "major.minor" }`.
 * - Stores ONLY aggregate integer counters in a SQLite Durable Object:
 *     - `dau:YYYY-MM-DD`
 *     - `mau:YYYY-MM`
 *     - `ver:YYYY-MM:<major.minor>`
 *
 * Bindings required in Cloudflare Workers:
 * - Durable Object namespace: `ACTIVE_COUNTER` (class `ActiveCounter`)
 * - Optional read-only legacy KV namespace: `COUNTER_KV`
 * - Secret (optional, for uncached /stats): `STATS_TOKEN`
 */

const VERSION_RE = /^\d{1,3}\.\d{1,3}$/;

const PUBLIC_CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, OPTIONS",
  "Access-Control-Allow-Headers": "Authorization",
};

// The Durable Object uses SQLite increments, so concurrent pings cannot overwrite each other.
// Legacy KV remains read-only and is added to the new counts when presenting statistics.
export class ActiveCounter {
  constructor(state) {
    this.state = state;
    this.sql = state.storage.sql;
    this.sql.exec("CREATE TABLE IF NOT EXISTS counters (key TEXT PRIMARY KEY, value INTEGER NOT NULL)");
  }
  async fetch(request) {
    const url = new URL(request.url);
    if (request.method === "POST" && url.pathname === "/increment") {
      const { keys, cutoff } = await request.json();
      this.state.storage.transactionSync(() => {
        for (const key of keys) this.sql.exec("INSERT INTO counters (key, value) VALUES (?, 1) ON CONFLICT(key) DO UPDATE SET value = value + 1", key);
        this.sql.exec("DELETE FROM counters WHERE key LIKE 'dau:%' AND key < ?", `dau:${cutoff}`);
      });
      return new Response(null, { status: 204 });
    }
    if (request.method === "GET" && url.pathname === "/counts") {
      return Response.json([...this.sql.exec("SELECT key, value FROM counters")]);
    }
    return new Response(null, { status: 404 });
  }
}

function counterStub(env) {
  if (!env.ACTIVE_COUNTER) throw new Error("ACTIVE_COUNTER binding is required");
  return env.ACTIVE_COUNTER.get(env.ACTIVE_COUNTER.idFromName("global"));
}

async function combinedCounters(env) {
  const legacy = env.COUNTER_KV ? await readCounters(env.COUNTER_KV) : { dau: {}, mau: {}, versions: {} };
  const response = await counterStub(env).fetch("https://counter.internal/counts");
  if (!response.ok) throw new Error("Counter read failed");
  for (const { key, value } of await response.json()) {
    const [prefix, ...parts] = key.split(":");
    const bucket = prefix === "dau" ? legacy.dau : prefix === "mau" ? legacy.mau : prefix === "ver" ? legacy.versions : null;
    if (bucket) { const name = parts.join(":"); bucket[name] = (bucket[name] || 0) + value; }
  }
  // Enforce the public window even on quiet days and for historical KV keys.
  const now = new Date();
  const cutoff = new Date(now.getTime() - 89 * 86400000).toISOString().slice(0, 10);
  for (const day of Object.keys(legacy.dau)) {
    if (day < cutoff) delete legacy.dau[day];
  }
  return { ...legacy, generated_at: now.toISOString() };
}

/** Constant-time Bearer token check (hashes both sides to avoid length timing leaks). */
async function verifyBearerToken(authHeader, expectedToken) {
  if (!expectedToken || typeof authHeader !== "string" || !authHeader.startsWith("Bearer ")) {
    return false;
  }
  const provided = authHeader.slice(7);
  const encoder = new TextEncoder();
  const [providedHash, expectedHash] = await Promise.all([
    crypto.subtle.digest("SHA-256", encoder.encode(provided)),
    crypto.subtle.digest("SHA-256", encoder.encode(expectedToken)),
  ]);
  return crypto.subtle.timingSafeEqual(providedHash, expectedHash);
}

/** Reads all aggregate integer counters from KV (handles KV pagination cleanly). */
async function readCounters(kv) {
  const keys = [];
  let cursor;
  do {
    const page = await kv.list({ limit: 1000, cursor });
    keys.push(...page.keys);
    cursor = page.list_complete ? undefined : page.cursor;
  } while (cursor);

  const dau = {};
  const mau = {};
  const versions = {};

  await Promise.all(
    keys.map(async ({ name }) => {
      const val = parseInt((await kv.get(name)) || "0", 10);
      if (!Number.isFinite(val)) return;
      if (name.startsWith("dau:")) dau[name.slice(4)] = val;
      else if (name.startsWith("mau:")) mau[name.slice(4)] = val;
      else if (name.startsWith("ver:")) versions[name.slice(4)] = val;
    })
  );

  return {
    dau,
    mau,
    versions,
    generated_at: new Date().toISOString(),
  };
}

export default {
  async fetch(request, env) {
    try {
      const url = new URL(request.url);

      // 0) CORS preflight for read-only stats endpoints
      if (request.method === "OPTIONS" && (url.pathname === "/public-stats" || url.pathname === "/stats")) {
        return new Response(null, {
          status: 204,
          headers: { ...PUBLIC_CORS_HEADERS, "Access-Control-Max-Age": "86400" },
        });
      }

      // 1) POST /ping — increment aggregate daily/monthly counts (no PII, no IP access)
      if (request.method === "POST" && url.pathname === "/ping") {
        let body;
        try {
          const text = await request.text();
          if (text.length > 128) return new Response("too large", { status: 413 });
          body = JSON.parse(text);
        } catch {
          return new Response("bad json", { status: 400 });
        }

        // Keep legacy daily-only clients, but never coerce unrecognized input into a count.
        if (!body || typeof body !== "object" || Array.isArray(body) ||
            Object.keys(body).some(key => !["d", "m", "v"].includes(key)) ||
            ("d" in body && typeof body.d !== "boolean") ||
            ("m" in body && typeof body.m !== "boolean") ||
            ("v" in body && (typeof body.v !== "string" || !VERSION_RE.test(body.v)))) {
          return new Response("invalid report", { status: 400 });
        }
        const d = body?.d === true;
        const m = body?.m === true;
        const v = typeof body?.v === "string" && VERSION_RE.test(body.v) ? body.v : null;
        if (!d && !m) return new Response("empty report", { status: 400 });

        const now = new Date();
        const day = now.toISOString().slice(0, 10);   // YYYY-MM-DD (UTC)
        const month = now.toISOString().slice(0, 7);  // YYYY-MM (UTC)

        const keys = [];
        if (d) keys.push(`dau:${day}`);
        if (m) keys.push(`mau:${month}`);
        if (m && v) keys.push(`ver:${month}:${v}`);
        const cutoff = new Date(now.getTime() - 89 * 86400000).toISOString().slice(0, 10);
        const result = await counterStub(env).fetch("https://counter.internal/increment", {
          method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ keys, cutoff }),
        });
        if (!result.ok) throw new Error("Counter increment failed");
        return new Response(null, { status: 204 });
      }

      // 2) GET /public-stats — read-only public aggregate counts (edge-cached 60s)
      if (request.method === "GET" && url.pathname === "/public-stats") {
        const payload = await combinedCounters(env);
        return new Response(JSON.stringify(payload, null, 2), {
          headers: {
            ...PUBLIC_CORS_HEADERS,
            "Content-Type": "application/json; charset=utf-8",
            "Cache-Control": "public, max-age=60, s-maxage=60",
          },
        });
      }

      // 3) GET /stats — uncached maintainer summary (constant-time Bearer token check)
      if (request.method === "GET" && url.pathname === "/stats") {
        const ok = await verifyBearerToken(request.headers.get("Authorization"), env.STATS_TOKEN || "");
        if (!ok) {
          return new Response("unauthorized", {
            status: 401,
            headers: PUBLIC_CORS_HEADERS,
          });
        }

        const payload = await combinedCounters(env);
        return new Response(JSON.stringify(payload, null, 2), {
          headers: {
            ...PUBLIC_CORS_HEADERS,
            "Content-Type": "application/json; charset=utf-8",
            "Cache-Control": "no-store",
          },
        });
      }

      return new Response("not found", { status: 404 });
    } catch {
      return Response.json({ error: "Internal server error" }, { status: 500 });
    }
  },
};
