/**
 * Distortion — Zero-ID Anonymous Active-User Counter (Cloudflare Worker)
 * License: GPL-3.0 (see LICENSE.md)
 *
 * Privacy guarantee (auditable right here in the repository):
 * - NEVER reads, logs, hashes, or stores IP addresses, headers, User-Agent, or cookies.
 * - Accepts ONLY `{ "d": boolean, "m": boolean, "v": "major.minor" }` (~28 bytes).
 * - Stores ONLY aggregate integer counters in Cloudflare KV (`COUNTER_KV`):
 *     - `dau:YYYY-MM-DD`
 *     - `mau:YYYY-MM`
 *     - `ver:YYYY-MM:<major.minor>`
 *
 * Bindings required in Cloudflare Workers:
 * - KV Namespace: `COUNTER_KV`
 * - Secret (optional, for reading /stats): `STATS_TOKEN`
 */

const VERSION_RE = /^\d{1,3}\.\d{1,3}$/;

async function increment(kv, key, ttlSeconds) {
  const current = parseInt((await kv.get(key)) || "0", 10);
  const next = Number.isFinite(current) ? current + 1 : 1;
  await kv.put(key, String(next), ttlSeconds ? { expirationTtl: ttlSeconds } : undefined);
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);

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

      const d = body?.d === true;
      const m = body?.m === true;
      const v = typeof body?.v === "string" && VERSION_RE.test(body.v) ? body.v : null;
      if (!d && !m) return new Response(null, { status: 204 });

      const now = new Date();
      const day = now.toISOString().slice(0, 10);   // YYYY-MM-DD (UTC)
      const month = now.toISOString().slice(0, 7);  // YYYY-MM (UTC)

      const ops = [];
      // Keep daily keys for 90 days; monthly keys indefinitely.
      if (d) ops.push(increment(env.COUNTER_KV, `dau:${day}`, 90 * 86400));
      if (m) ops.push(increment(env.COUNTER_KV, `mau:${month}`));
      if (m && v) ops.push(increment(env.COUNTER_KV, `ver:${month}:${v}`));

      await Promise.all(ops);
      return new Response(null, { status: 204 });
    }

    // 2) GET /stats — maintainer-only summary (Bearer token protected)
    if (request.method === "GET" && url.pathname === "/stats") {
      const token = env.STATS_TOKEN || "";
      const auth = request.headers.get("Authorization") || "";
      if (!token || auth !== `Bearer ${token}`) {
        return new Response("unauthorized", { status: 401 });
      }

      const list = await env.COUNTER_KV.list({ limit: 1000 });
      const dau = {};
      const mau = {};
      const versions = {};

      await Promise.all(
        list.keys.map(async ({ name }) => {
          const val = parseInt((await env.COUNTER_KV.get(name)) || "0", 10);
          if (name.startsWith("dau:")) dau[name.slice(4)] = val;
          else if (name.startsWith("mau:")) mau[name.slice(4)] = val;
          else if (name.startsWith("ver:")) versions[name.slice(4)] = val;
        })
      );

      return new Response(JSON.stringify({ dau, mau, versions }, null, 2), {
        headers: { "Content-Type": "application/json; charset=utf-8" },
      });
    }

    return new Response("not found", { status: 404 });
  },
};
