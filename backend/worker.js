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
  const b = await crypto.subtle.deriveBits({ name: "PBKDF2", salt: enc.encode(salt), iterations: 100000, hash: "SHA-256" }, key, 256);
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
  if (password.length < 8 || password.length > 128) return json({ error: "Password must be 8–128 characters" }, 400);
  if (register) {
    const id = crypto.randomUUID(), salt = token(16), now = Math.floor(Date.now() / 1000);
    const passwordHash = await hashPassword(password, salt);
    try {
      await env.DB.prepare("INSERT INTO users (id,email,password_hash,password_salt,created_at) VALUES (?,?,?,?,?)")
        .bind(id, email, passwordHash, salt, now).run();
    } catch (error) {
      const message = String(error?.message || error);
      console.error("AURI registration database error:", message);
      if (/unique constraint|already exists/i.test(message)) {
        return json({ error: "Account already exists" }, 409);
      }
      return json({ error: "Registration database error. Please try again later." }, 500);
    }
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
    if (request.method === "POST" && (path === "/v1/auth/register" || path === "/v1/auth/login")) {
      try {
        return await auth(request, env, path === "/v1/auth/register");
      } catch (error) {
        const message = String(error?.stack || error?.message || error);
        console.error("AURI authentication failure:", message);
        return json({ error: "Server error: " + String(error?.message || error).slice(0, 180) }, 500);
      }
    }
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
    return json({ error: "Not found" }, 404);
  }
};