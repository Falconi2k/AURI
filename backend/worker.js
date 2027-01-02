const CORS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Allow-Headers": "Authorization, Content-Type",
  "Access-Control-Max-Age": "86400"
};
const json = (data, status = 200) => new Response(JSON.stringify(data), {
  status, headers: { ...CORS, "Content-Type": "application/json; charset=utf-8", "Cache-Control": "no-store" }
});
const enc = new TextEncoder();
function token(bytes = 32) {
  const b = new Uint8Array(bytes); crypto.getRandomValues(b);
  return btoa(String.fromCharCode(...b)).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}
async function digest(value) {
  const b = await crypto.subtle.digest("SHA-256", enc.encode(value));
  return [...new Uint8Array(b)].map(x => x.toString(16).padStart(2, "0")).join("");
}
async function hashPassword(password, salt) {
  const key = await crypto.subtle.importKey("raw", enc.encode(password), "PBKDF2", false, ["deriveBits"]);
  const b = await crypto.subtle.deriveBits({ name: "PBKDF2", salt: enc.encode(salt), iterations: 210000, hash: "SHA-256" }, key, 256);
  return [...new Uint8Array(b)].map(x => x.toString(16).padStart(2, "0")).join("");
}
async function issueSession(env, userId) {
  const value = token(), now = Math.floor(Date.now() / 1000);
  await env.DB.prepare("INSERT INTO sessions VALUES (?,?,?,?,?)")
    .bind(await digest(value), userId, now, now + 2592000, now).run();
  return value;
}
async function currentUser(request, env) {
  const bearer = (request.headers.get("Authorization") || "").match(/^Bearer\s+(.+)$/i);
  if (!bearer) return null;
  const key = await digest(bearer[1]), now = Math.floor(Date.now() / 1000);
  const user = await env.DB.prepare(
    "SELECT u.id,u.email,u.monthly_limit_chars FROM sessions s JOIN users u ON u.id=s.user_id WHERE s.token_hash=? AND s.expires_at>? AND u.disabled=0"
  ).bind(key, now).first();
  if (user) await env.DB.prepare("UPDATE sessions SET last_used_at=? WHERE token_hash=?").bind(now, key).run();
  return user;
}
async function auth(request, env, register) {
  let b;
  try { b = await request.json(); } catch { return json({ error: "Invalid JSON" }, 400); }
  const email = typeof b.email === "string" ? b.email.trim().toLowerCase() : "";
  const password = typeof b.password === "string" ? b.password : "";
  if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email) || email.length > 254) return json({ error: "Invalid email" }, 400);
  if (password.length < 10 || password.length > 128) return json({ error: "Password must be 10–128 characters" }, 400);
  if (register) {
    const id = crypto.randomUUID(), salt = token(16), now = Math.floor(Date.now() / 1000);
    try {
      await env.DB.prepare("INSERT INTO users (id,email,password_hash,password_salt,created_at) VALUES (?,?,?,?,?)")
        .bind(id, email, await hashPassword(password, salt), salt, now).run();
    } catch { return json({ error: "Account already exists" }, 409); }
    return json({ token: await issueSession(env, id), user: { id, email, monthlyLimitChars: 10000 } }, 201);
  }
  const u = await env.DB.prepare("SELECT * FROM users WHERE email=? COLLATE NOCASE AND disabled=0").bind(email).first();
  if (!u || await hashPassword(password, u.password_salt) !== u.password_hash) return json({ error: "Email or password is incorrect" }, 401);
  return json({ token: await issueSession(env, u.id), user: { id: u.id, email: u.email, monthlyLimitChars: u.monthly_limit_chars } });
}
export default {
  async fetch(request, env) {
    const url = new URL(request.url), path = url.pathname;
    if (request.method === "OPTIONS") return new Response(null, { status: 204, headers: CORS });
    if (request.method === "GET" && path === "/health") return json({ status: "ok", service: "AURI" });
    if (!env.DB && path.startsWith("/v1/")) return json({ error: "Account service is not configured" }, 503);
    if (request.method === "POST" && path === "/v1/auth/register") return auth(request, env, true);
    if (request.method === "POST" && path === "/v1/auth/login") return auth(request, env, false);
    if (request.method === "GET" && path === "/v1/settings") {
      const u = await currentUser(request, env);
      if (!u) return json({ error: "Authentication required" }, 401);
      await env.DB.prepare("CREATE TABLE IF NOT EXISTS user_settings (user_id TEXT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE, settings_json TEXT NOT NULL DEFAULT '{}', updated_at INTEGER NOT NULL)").run();
      const row = await env.DB.prepare("SELECT settings_json,updated_at FROM user_settings WHERE user_id=?").bind(u.id).first();
      let settings = {};
      try { settings = row ? JSON.parse(row.settings_json) : {}; } catch {}
      return json({ settings, updatedAt: row?.updated_at || null });
    }
    if (request.method === "PUT" && path === "/v1/settings") {
      const u = await currentUser(request, env);
      if (!u) return json({ error: "Authentication required" }, 401);
      let b;
      try { b = await request.json(); } catch { return json({ error: "Invalid JSON" }, 400); }
      if (!b.settings || typeof b.settings !== "object" || Array.isArray(b.settings)) return json({ error: "Settings object required" }, 400);
      const settingsJson = JSON.stringify(b.settings);
      if (settingsJson.length > 16000) return json({ error: "Settings are too large" }, 413);
      await env.DB.prepare("CREATE TABLE IF NOT EXISTS user_settings (user_id TEXT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE, settings_json TEXT NOT NULL DEFAULT '{}', updated_at INTEGER NOT NULL)").run();
      const now = Math.floor(Date.now() / 1000);
      await env.DB.prepare("INSERT INTO user_settings (user_id,settings_json,updated_at) VALUES (?,?,?) ON CONFLICT(user_id) DO UPDATE SET settings_json=excluded.settings_json,updated_at=excluded.updated_at").bind(u.id, settingsJson, now).run();
      return json({ saved: true, updatedAt: now });
    }
    if (request.method === "GET" && path === "/v1/me") {
      const u = await currentUser(request, env);
      if (!u) return json({ error: "Authentication required" }, 401);
      const period = new Date().toISOString().slice(0, 7);
      const usage = await env.DB.prepare("SELECT characters,requests FROM usage_monthly WHERE user_id=? AND period=?").bind(u.id, period).first();
      return json({ user: { id: u.id, email: u.email }, usage: {
        period, characters: usage?.characters || 0, requests: usage?.requests || 0, monthlyLimitChars: u.monthly_limit_chars
      }});
    }
    if (request.method === "POST" && path === "/v1/tts") {
      const u = await currentUser(request, env);
      if (!u) return json({ error: "Authentication required" }, 401);
      if (!env.ELEVENLABS_API_KEY || (!env.ELEVENLABS_MALE_VOICE_ID && !env.ELEVENLABS_VOICE_ID)) return json({ error: "Neural voice is not configured yet" }, 503);
      let b;
      try { b = await request.json(); } catch { return json({ error: "Invalid JSON" }, 400); }
      const text = typeof b.text === "string" ? b.text.trim() : "";
      if (!text) return json({ error: "Text is required" }, 400);
      if (text.length > 500) return json({ error: "Maximum 500 characters" }, 413);
      const speaker = b.speaker === "female" ? "female" : "male";
      const voiceId = speaker === "female"
        ? (env.ELEVENLABS_FEMALE_VOICE_ID || env.ELEVENLABS_MALE_VOICE_ID || env.ELEVENLABS_VOICE_ID)
        : (env.ELEVENLABS_MALE_VOICE_ID || env.ELEVENLABS_VOICE_ID);
      if (!voiceId) return json({ error: "Requested neural voice is not configured" }, 503);
      const period = new Date().toISOString().slice(0, 7);
      const reservation = await env.DB.prepare(
        "INSERT INTO usage_monthly (user_id,period,characters,requests) SELECT ?,?,?,1 WHERE ? <= (SELECT monthly_limit_chars FROM users WHERE id=?) ON CONFLICT(user_id,period) DO UPDATE SET characters=characters+excluded.characters,requests=requests+1 WHERE characters+excluded.characters <= (SELECT monthly_limit_chars FROM users WHERE id=?) RETURNING characters"
      ).bind(u.id, period, text.length, text.length, u.id, u.id).first();
      if (!reservation) return json({ error: "Monthly character limit reached", code: "QUOTA_EXCEEDED" }, 429);
      try {
        const model = env.ELEVENLABS_MODEL_ID || "eleven_v4";
        const upstream = await fetch("https://api.elevenlabs.io/v1/text-to-speech/" + encodeURIComponent(voiceId) + "/stream?output_format=mp3_44100_128&optimize_streaming_latency=2", {
          method: "POST",
          headers: { "xi-api-key": env.ELEVENLABS_API_KEY, "Content-Type": "application/json", "Accept": "audio/mpeg" },
          body: JSON.stringify({ text, model_id: model, voice_settings: { stability: 0.45, similarity_boost: 0.8, style: 0.15, use_speaker_boost: true } }),
          signal: AbortSignal.timeout(30000)
        });
        if (!upstream.ok) {
          console.error("ElevenLabs upstream error", upstream.status, (await upstream.text()).slice(0, 250));
          await env.DB.prepare("UPDATE usage_monthly SET characters=MAX(0,characters-?),requests=MAX(0,requests-1) WHERE user_id=? AND period=?").bind(text.length, u.id, period).run();
          return json({ error: "Neural speech provider error", providerStatus: upstream.status }, upstream.status >= 500 ? 502 : upstream.status);
        }
        return new Response(upstream.body, { status: 200, headers: {
          ...CORS, "Content-Type": upstream.headers.get("Content-Type") || "audio/mpeg",
          "Cache-Control": "no-store", "X-AURI-Characters": String(text.length)
        }});
      } catch (e) {
        await env.DB.prepare("UPDATE usage_monthly SET characters=MAX(0,characters-?),requests=MAX(0,requests-1) WHERE user_id=? AND period=?").bind(text.length, u.id, period).run();
        console.error("ElevenLabs request failed", e?.name || "Error");
        return json({ error: "Neural speech request failed" }, 502);
      }
    }
    return json({ error: "Not found" }, 404);
  }
};