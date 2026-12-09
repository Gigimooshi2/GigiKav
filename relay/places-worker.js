// Kav's Google Places relay (Cloudflare Worker). Holds the Places key as a secret so it never ships
// in the app, caps use per install and per day, and counts requests (never search text). A summary
// of the last two weeks is saved to KV (key "stats") every few minutes, readable with the
// Cloudflare API.
//
// Secrets: PLACES_KEY (Google Places API key). Vars: PER_INSTALL_DAY, GLOBAL_DAY.
// Bindings: USAGE (Durable Object, the counters), STATS (KV namespace, the summary).

const APP_HEADER = "kav-places-1";
const GOOGLE = "https://places.googleapis.com/v1/";
// The key is restricted to the Android app; requests are sent on its behalf.
const ANDROID_PKG = "uk.noammm.kav";
const ANDROID_CERT = "1703F30BE750EBBFAD109DCBAB9C16ACF9F159EA";

const json = (status, body) =>
  new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });

function today() { return new Date().toISOString().slice(0, 10); }

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    if (url.pathname === "/health") return json(200, { ok: true, configured: !!env.PLACES_KEY, feedback: !!env.FEEDBACK_KEY });
    if (url.pathname.startsWith("/v1/feedback")) return feedback(req, env, url);
    // The owner's usage widget: today's and this month's requests against the caps. Owner's key only.
    if (url.pathname === "/v1/usage") {
      if (!env.FEEDBACK_KEY || req.headers.get("x-kav-feedback") !== env.FEEDBACK_KEY) return json(403, { error: "no" });
      const usage = env.USAGE.get(env.USAGE.idFromName("usage"));
      const u = await (await usage.fetch("https://usage/usage", { method: "POST", body: JSON.stringify({ day: today() }) })).json();
      const next = new Date(); next.setUTCHours(24, 0, 0, 0);
      return json(200, {
        ...u, day: today(), resetsAt: next.toISOString(),
        limits: { day: +env.GLOBAL_DAY || 300, perInstall: +env.PER_INSTALL_DAY || 60, monthFree: 10000 },
      });
    }
    if (req.headers.get("x-kav-app") !== APP_HEADER) return json(403, { error: "not a Kav client" });
    const install = (req.headers.get("x-kav-install") || "").slice(0, 64);
    if (!/^[A-Za-z0-9-]{8,64}$/.test(install)) return json(400, { error: "missing install id" });

    let kind, upstream;
    if (url.pathname === "/v1/autocomplete" && req.method === "POST") {
      kind = "autocomplete";
      const b = await req.json().catch(() => null);
      if (!b || typeof b.input !== "string" || !b.input.trim() || b.input.length > 200) return json(400, { error: "bad input" });
      // Only the fields Kav sends, so the relay can't be used for anything else.
      const body = {
        input: b.input, sessionToken: b.sessionToken, languageCode: b.languageCode,
        includedRegionCodes: ["il"], locationBias: b.locationBias, origin: b.origin,
      };
      upstream = { url: GOOGLE + "places:autocomplete", init: { method: "POST", body: JSON.stringify(body), headers: { "content-type": "application/json" } } };
    } else if (url.pathname.startsWith("/v1/place/") && req.method === "GET") {
      kind = "details";
      const id = decodeURIComponent(url.pathname.slice("/v1/place/".length));
      if (!/^[A-Za-z0-9_-]{10,300}$/.test(id)) return json(400, { error: "bad place id" });
      const q = new URLSearchParams();
      if (url.searchParams.get("sessionToken")) q.set("sessionToken", url.searchParams.get("sessionToken"));
      q.set("languageCode", url.searchParams.get("languageCode") === "he" ? "he" : "en");
      upstream = { url: GOOGLE + "places/" + encodeURIComponent(id) + "?" + q, init: { method: "GET", headers: { "x-goog-fieldmask": "location,formattedAddress" } } };
    } else return json(404, { error: "not found" });

    if (!env.PLACES_KEY) return json(503, { error: "relay not configured" });

    const usage = env.USAGE.get(env.USAGE.idFromName("usage"));
    const call = (path, body) => usage.fetch("https://usage/" + path, { method: "POST", body: JSON.stringify(body) });
    const verdict = await (await call("hit", {
      day: today(), install, kind, perInstall: +env.PER_INSTALL_DAY || 60, global: +env.GLOBAL_DAY || 300,
    })).json();
    if (!verdict.allowed) return json(429, { error: verdict.reason });

    const headers = new Headers(upstream.init.headers);
    headers.set("x-goog-api-key", env.PLACES_KEY);
    headers.set("x-android-package", ANDROID_PKG);
    headers.set("x-android-cert", ANDROID_CERT);
    const res = await fetch(upstream.url, { ...upstream.init, headers });
    if (!res.ok) await call("result", { day: today(), install, kind, outcome: "google_" + res.status });
    return new Response(res.body, { status: res.status, headers: { "content-type": "application/json" } });
  },
};

// One counter object for everything: requests per day, install, kind and outcome.
export class Usage {
  constructor(state, env) {
    this.env = env;
    this.sql = state.storage.sql;
    this.sql.exec(`CREATE TABLE IF NOT EXISTS hits (day TEXT, install TEXT, kind TEXT, outcome TEXT, n INTEGER,
      PRIMARY KEY (day, install, kind, outcome))`);
    this.snapAt = 0;
  }
  add(day, install, kind, outcome) {
    this.sql.exec(`INSERT INTO hits VALUES (?, ?, ?, ?, 1)
      ON CONFLICT(day, install, kind, outcome) DO UPDATE SET n = n + 1`, day, install, kind, outcome);
  }
  async fetch(req) {
    const path = new URL(req.url).pathname;
    const b = await req.json();
    if (path === "/result") { this.add(b.day, b.install, b.kind, b.outcome); return Response.json({}); }
    if (path === "/usage") {
      // Requests that went to Google (what the caps and Google's bill count), today and this month.
      const went = "outcome = 'sent'";
      const kinds = (rows) => { const o = { autocomplete: 0, details: 0 }; for (const r of rows) o[r.kind] = r.n; return o; };
      const t = kinds(this.sql.exec(`SELECT kind, SUM(n) AS n FROM hits WHERE day = ? AND ${went} GROUP BY kind`, b.day));
      const m = kinds(this.sql.exec(`SELECT kind, SUM(n) AS n FROM hits WHERE day >= ? AND ${went} GROUP BY kind`, b.day.slice(0, 8) + "01"));
      const capped = this.sql.exec("SELECT COALESCE(SUM(n),0) AS n FROM hits WHERE day = ? AND outcome IN ('daily limit', 'install limit')", b.day).one().n;
      const errors = this.sql.exec("SELECT COALESCE(SUM(n),0) AS n FROM hits WHERE day = ? AND outcome LIKE 'google_%'", b.day).one().n;
      const installs = this.sql.exec(`SELECT COUNT(DISTINCT install) AS n FROM hits WHERE day = ? AND ${went}`, b.day).one().n;
      return Response.json({
        today: { total: t.autocomplete + t.details, ...t, capped, errors, installs },
        month: { total: m.autocomplete + m.details, ...m },
      });
    }
    // Counted against the caps: every request that went to Google.
    const sent = "outcome NOT IN ('daily limit', 'install limit')";
    const total = this.sql.exec(`SELECT COALESCE(SUM(n),0) AS n FROM hits WHERE day = ? AND ${sent}`, b.day).one().n;
    const mine = this.sql.exec(`SELECT COALESCE(SUM(n),0) AS n FROM hits WHERE day = ? AND install = ? AND ${sent}`, b.day, b.install).one().n;
    let verdict;
    if (total >= b.global) verdict = { allowed: false, reason: "daily limit" };
    else if (mine >= b.perInstall) verdict = { allowed: false, reason: "install limit" };
    else verdict = { allowed: true };
    this.add(b.day, b.install, b.kind, verdict.allowed ? "sent" : verdict.reason);
    this.sql.exec("DELETE FROM hits WHERE day < ?", new Date(Date.now() - 31 * 86400e3).toISOString().slice(0, 10));
    if (Date.now() - this.snapAt > 5 * 60e3) { this.snapAt = Date.now(); await this.snapshot(); }
    return Response.json(verdict);
  }
  // Last 14 days for the KV summary: totals by kind and outcome, installs, the busiest installs.
  async snapshot() {
    const since = new Date(Date.now() - 14 * 86400e3).toISOString().slice(0, 10);
    const days = {};
    for (const r of this.sql.exec("SELECT day, kind, outcome, SUM(n) AS n, COUNT(DISTINCT install) AS installs FROM hits WHERE day >= ? GROUP BY day, kind, outcome", since)) {
      const d = days[r.day] ??= { requests: {}, installs: 0, top: [] };
      d.requests[r.kind + ":" + r.outcome] = r.n;
    }
    for (const r of this.sql.exec("SELECT day, COUNT(DISTINCT install) AS installs FROM hits WHERE day >= ? GROUP BY day", since)) days[r.day].installs = r.installs;
    for (const r of this.sql.exec(`SELECT day, install, SUM(n) AS n FROM hits WHERE day >= ? AND outcome = 'sent'
        GROUP BY day, install ORDER BY n DESC`, since)) {
      if (days[r.day].top.length < 5) days[r.day].top.push([r.install.slice(0, 8), r.n]);
    }
    await this.env.STATS.put("stats", JSON.stringify({ updated: new Date().toISOString(), days }));
  }
}

// Kav Beta's Claude button. The phone sends a report (what you want, the last 15 s of Kav's screen,
// where you tapped, the log); a GitHub workflow polls for it, has Claude change the beta, and reports
// back; the phone asks for the outcome. Kept in KV for 3 days at most. One key (the beta's private log
// topic) for the phone and the workflow; FEEDBACK_KEY is a Worker secret.
const FB_TTL = 3 * 86400;
const FB_KEEP = 30;

async function fbQueue(env) { return JSON.parse((await env.STATS.get("fb:queue")) || "[]"); }
async function fbSave(env, q) { await env.STATS.put("fb:queue", JSON.stringify(q.slice(-FB_KEEP))); }

async function feedback(req, env, url) {
  if (!env.FEEDBACK_KEY || req.headers.get("x-kav-feedback") !== env.FEEDBACK_KEY) return json(403, { error: "no" });
  const path = url.pathname.slice("/v1/feedback".length);
  if (path === "" && req.method === "POST") {
    const body = await req.text();
    if (body.length > 8_000_000) return json(413, { error: "too big" });
    let text = "";
    try { text = String(JSON.parse(body).text || "").slice(0, 300); } catch { return json(400, { error: "bad json" }); }
    const id = Date.now().toString(36) + Math.random().toString(36).slice(2, 6);
    await env.STATS.put("fb:" + id, body, { expirationTtl: FB_TTL });
    const q = await fbQueue(env);
    q.push({ id, status: "queued", at: new Date().toISOString(), text });
    await fbSave(env, q);
    return json(200, { id });
  }
  if (path === "/status" && req.method === "GET") {
    return json(200, { items: (await fbQueue(env)).map(({ id, status, at, summary }) => ({ id, status, at, summary })) });
  }
  if (path === "/next" && req.method === "GET") {
    const q = await fbQueue(env);
    // A report left "working" for over 90 min (a run that died) is offered again.
    const stale = Date.now() - 90 * 60e3;
    const item = q.find((i) => i.status === "queued" || (i.status === "working" && Date.parse(i.started || 0) < stale));
    if (!item) return json(200, {});
    item.status = "working"; item.started = new Date().toISOString();
    await fbSave(env, q);
    return json(200, { id: item.id });
  }
  const m = path.match(/^\/item\/([a-z0-9]+)(\/done)?$/);
  if (m && !m[2] && req.method === "GET") {
    const body = await env.STATS.get("fb:" + m[1]);
    return body ? new Response(body, { headers: { "content-type": "application/json" } }) : json(404, { error: "gone" });
  }
  if (m && m[2] && req.method === "POST") {
    const r = await req.json().catch(() => ({}));
    const q = await fbQueue(env);
    const item = q.find((i) => i.id === m[1]);
    if (item) {
      item.status = r.ok ? "done" : "failed";
      item.summary = String(r.summary || "").slice(0, 600);
      item.finished = new Date().toISOString();
      await fbSave(env, q);
    }
    await env.STATS.delete("fb:" + m[1]);
    return json(200, { ok: true });
  }
  return json(404, { error: "not found" });
}
