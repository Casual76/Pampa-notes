import assert from "node:assert/strict";
import { existsSync } from "node:fs";
import { readFile } from "node:fs/promises";
import { createServer } from "node:http";
import { registerHooks } from "node:module";
import { DatabaseSync } from "node:sqlite";
import { after, before, test } from "node:test";
import { fileURLToPath } from "node:url";

// Consente a Node di risolvere gli import relativi senza estensione (`./guests`, `./sync`) nei sorgenti TS del Worker.
registerHooks({
  resolve(specifier, context, nextResolve) {
    if (
      context.parentURL &&
      (specifier.startsWith("./") || specifier.startsWith("../")) &&
      !/\.[a-z0-9]+$/i.test(specifier)
    ) {
      const candidate = new URL(`${specifier}.ts`, context.parentURL);
      if (existsSync(fileURLToPath(candidate))) {
        return nextResolve(`${specifier}.ts`, context);
      }
    }
    return nextResolve(specifier, context);
  },
});

const {
  AuthConflict,
  Unauthorized,
  linkPampaAccount,
  loginWithGoogle,
  loginWithPampa,
  ownerOf,
  resetJwksCachesForTest,
  verifyPampaJwt,
} = await import("../src/auth.ts");
const { handleAccountDeleted, handleAppDisconnected } = await import("../src/admin.ts");
const { issueTicket, verifyTicket } = await import("../src/computer.ts");
const { ownerMatches } = await import("../src/guests.ts");
const { NotFound, putAudio } = await import("../src/shares.ts");
const { push } = await import("../src/sync.ts");

/** Adattatore minimale D1 sopra `node:sqlite` reale per eseguire `schema.sql` vero senza Miniflare. */
function createSqliteD1(schemaSql) {
  const sqlite = new DatabaseSync(":memory:");
  sqlite.exec(schemaSql);

  return {
    sqlite,
    prepare(sql) {
      const stmt = sqlite.prepare(sql);
      const makeBound = (params) => ({
        _sql: sql,
        _stmt: stmt,
        _params: params,
        async first() {
          const row = stmt.get(...params);
          return row === undefined ? null : row;
        },
        async all() {
          return { results: stmt.all(...params) };
        },
        async run() {
          const info = stmt.run(...params);
          return { meta: { changes: Number(info.changes ?? 0) } };
        },
      });
      return {
        bind(...params) {
          return makeBound(params);
        },
        first() {
          return makeBound([]).first();
        },
        all() {
          return makeBound([]).all();
        },
        run() {
          return makeBound([]).run();
        },
      };
    },
    async batch(statements) {
      sqlite.exec("BEGIN");
      try {
        const out = [];
        for (const item of statements) {
          const returnsRows = /^\s*SELECT\b/i.test(item._sql) || /\bRETURNING\b/i.test(item._sql);
          if (returnsRows) {
            const results = item._stmt.all(...item._params);
            out.push({ results, meta: { changes: results.length } });
          } else {
            const info = item._stmt.run(...item._params);
            out.push({ results: [], meta: { changes: Number(info.changes ?? 0) } });
          }
        }
        sqlite.exec("COMMIT");
        return out;
      } catch (err) {
        sqlite.exec("ROLLBACK");
        throw err;
      }
    },
  };
}

function createMemoryR2() {
  const store = new Map();
  return {
    store,
    async put(key, value) {
      store.set(key, value);
    },
    async list({ prefix = "" } = {}) {
      const objects = Array.from(store.keys())
        .filter((k) => k.startsWith(prefix))
        .map((key) => ({ key }));
      return { objects, truncated: false, cursor: undefined };
    },
    async delete(keys) {
      for (const k of Array.isArray(keys) ? keys : [keys]) store.delete(k);
    },
  };
}

function b64url(input) {
  const buf = typeof input === "string" ? Buffer.from(input, "utf8") : Buffer.from(input);
  return buf.toString("base64").replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

async function generateEd25519Jwk(kid) {
  const pair = await crypto.subtle.generateKey({ name: "Ed25519" }, true, ["sign", "verify"]);
  const pub = await crypto.subtle.exportKey("jwk", pair.publicKey);
  return {
    privateKey: pair.privateKey,
    publicJwk: { kty: "OKP", crv: "Ed25519", x: pub.x, kid, alg: "EdDSA", use: "sig" },
  };
}

async function signPampaJwt(privateKey, headerOverrides, claimOverrides) {
  const now = Math.floor(Date.now() / 1000);
  const header = { alg: "EdDSA", typ: "at+jwt", kid: "k1", ...headerOverrides };
  const payload = {
    iss: "https://account.pampa-apps.com",
    sub: "acc_0123456789abcdef",
    aud: "notes",
    azp: "dev.pampa.pampanotes",
    scope: "notes.sync notes.share notes.relay notes.computer",
    sid: "dev_0123456789abcdef",
    iat: now,
    exp: now + 900,
    jti: "jti_0123456789abcdef",
    ...claimOverrides,
  };
  const signingInput = `${b64url(JSON.stringify(header))}.${b64url(JSON.stringify(payload))}`;
  const sig = new Uint8Array(
    await crypto.subtle.sign("Ed25519", privateKey, new TextEncoder().encode(signingInput)),
  );
  return `${signingInput}.${b64url(sig)}`;
}

let schemaSql = "";
let key1;
let key2;
let jwksServer;
let jwksUrl = "";
let servedKeys = [];

before(async () => {
  schemaSql = await readFile(new URL("../schema.sql", import.meta.url), "utf8");
  key1 = await generateEd25519Jwk("k1");
  key2 = await generateEd25519Jwk("k2");
  servedKeys = [key1.publicJwk];

  jwksServer = createServer((req, res) => {
    if (req.url === "/.well-known/jwks.json") {
      res.writeHead(200, { "content-type": "application/json" });
      res.end(JSON.stringify({ keys: servedKeys }));
      return;
    }
    res.writeHead(404).end();
  });
  await new Promise((resolve) => jwksServer.listen(0, "127.0.0.1", resolve));
  jwksUrl = `http://127.0.0.1:${jwksServer.address().port}/.well-known/jwks.json`;
});

after(async () => {
  await new Promise((resolve) => jwksServer.close(resolve));
});

test("Account Pampa JWT: verifica EdDSA/Ed25519 via RPC ACCOUNT_KEYS e HTTPS JWKS fallback", async () => {
  resetJwksCachesForTest();
  const db = createSqliteD1(schemaSql);
  const jwt = await signPampaJwt(key1.privateKey, {}, {});

  // 1) Service binding RPC `ACCOUNT_KEYS.jwks()`
  let rpcCalls = 0;
  const envRpc = {
    DB: db,
    ACCOUNT_KEYS: {
      async jwks() {
        rpcCalls += 1;
        return { keys: [key1.publicJwk] };
      },
    },
  };
  const claims = await verifyPampaJwt(jwt, envRpc, "notes.sync");
  assert.equal(claims.sub, "acc_0123456789abcdef");
  assert.equal(claims.azp, "dev.pampa.pampanotes");
  assert.equal(rpcCalls, 1);

  const req = new Request("https://worker.test/v1/sync/status", {
    headers: { authorization: `Bearer ${jwt}` },
  });
  assert.equal(await ownerOf(req, envRpc, "notes.sync"), "pampa:acc_0123456789abcdef");
  assert.equal(rpcCalls, 1, "JWKS deve restare in cache 1h");

  // 2) Fallback HTTPS JWKS
  resetJwksCachesForTest();
  const envHttp = { DB: db, PAMPA_ACCOUNT_JWKS_URL: jwksUrl };
  assert.equal(await ownerOf(req, envHttp, "notes.share"), "pampa:acc_0123456789abcdef");
});

test("Account Pampa JWT: rifiuta typ, aud, iss, azp (.debug in prod), scope mancante, scadenza e firma", async () => {
  resetJwksCachesForTest();
  const db = createSqliteD1(schemaSql);
  const env = { DB: db, ACCOUNT_KEYS: { async jwks() { return { keys: [key1.publicJwk] }; } } };

  const badTyp = await signPampaJwt(key1.privateKey, { typ: "JWT" }, {});
  await assert.rejects(() => verifyPampaJwt(badTyp, env, "notes.sync"), Unauthorized);

  const badAud = await signPampaJwt(key1.privateKey, {}, { aud: "mail" });
  await assert.rejects(() => verifyPampaJwt(badAud, env, "notes.sync"), Unauthorized);

  const badIss = await signPampaJwt(key1.privateKey, {}, { iss: "https://evil.example" });
  await assert.rejects(() => verifyPampaJwt(badIss, env, "notes.sync"), Unauthorized);

  // `.debug` rifiutato in prod, ammesso solo con `PAMPA_ALLOW_DEV_AZP="1"`
  const debugAzp = await signPampaJwt(key1.privateKey, {}, { azp: "dev.pampa.pampanotes.debug" });
  await assert.rejects(() => verifyPampaJwt(debugAzp, env, "notes.sync"), Unauthorized);
  const devEnv = { ...env, PAMPA_ALLOW_DEV_AZP: "1" };
  assert.equal((await verifyPampaJwt(debugAzp, devEnv, "notes.sync")).azp, "dev.pampa.pampanotes.debug");

  // Scope mancante rifiutato
  const syncOnly = await signPampaJwt(key1.privateKey, {}, { scope: "notes.sync" });
  await verifyPampaJwt(syncOnly, env, "notes.sync");
  await assert.rejects(() => verifyPampaJwt(syncOnly, env, "notes.relay"), Unauthorized);

  // Scaduto oltre clock skew 60s rifiutato; entro 60s accettato
  const now = Math.floor(Date.now() / 1000);
  const withinSkew = await signPampaJwt(key1.privateKey, {}, { iat: now - 930, exp: now - 30 });
  await verifyPampaJwt(withinSkew, env, "notes.sync");
  const expired = await signPampaJwt(key1.privateKey, {}, { iat: now - 1000, exp: now - 120 });
  await assert.rejects(() => verifyPampaJwt(expired, env, "notes.sync"), Unauthorized);

  // Firma con chiave diversa rifiutata
  const wrongKey = await signPampaJwt(key2.privateKey, { kid: "k1" }, {});
  await assert.rejects(() => verifyPampaJwt(wrongKey, env, "notes.sync"), Unauthorized);
});

test("Migrazione seamless google:<sub> -> Account Pampa via owner_aliases + conflitti", async () => {
  resetJwksCachesForTest();
  const db = createSqliteD1(schemaSql);
  const env = { DB: db, ACCOUNT_KEYS: { async jwks() { return { keys: [key1.publicJwk] }; } } };
  const legacySession = "L".repeat(44);
  const now = Date.now();
  await db.prepare(
    "INSERT INTO sessions (token, ownerId, deviceId, deviceName, email, createdAt, lastSeenAt, revokedAt) VALUES (?, ?, ?, ?, ?, ?, ?, NULL)",
  ).bind(legacySession, "google:104999888", "dev-old", "Tab S9", "utente@example.com", now, now).run();

  const pampaJwt = await signPampaJwt(key1.privateKey, {}, { sub: "acc_migrated_1" });
  const login = await loginWithPampa(env, pampaJwt, "dev-new", "Tab S9", legacySession);

  assert.equal(login.ownerId, "google:104999888", "Deve preservare l'ownerId legacy senza spostare dati D1/R2");
  assert.ok(login.token.length >= 40);

  // La vecchia sessione Google e' stata revocata; il nuovo JWT e la nuova sessione risolvono google:104999888
  const legacyReq = new Request("https://worker.test/v1/sync/status", { headers: { authorization: `Bearer ${legacySession}` } });
  await assert.rejects(() => ownerOf(legacyReq, env, "notes.sync"), Unauthorized);

  const newSessionReq = new Request("https://worker.test/v1/sync/status", { headers: { authorization: `Bearer ${login.token}` } });
  assert.equal(await ownerOf(newSessionReq, env, "notes.sync"), "google:104999888");

  const directJwtReq = new Request("https://worker.test/v1/sync/status", { headers: { authorization: `Bearer ${pampaJwt}` } });
  assert.equal(await ownerOf(directJwtReq, env, "notes.sync"), "google:104999888");

  // Un secondo Account Pampa NON puo' rubare lo stesso archivio google:104999888
  const legacySession2 = "M".repeat(44);
  await db.prepare(
    "INSERT INTO sessions (token, ownerId, deviceId, deviceName, email, createdAt, lastSeenAt, revokedAt) VALUES (?, ?, ?, ?, ?, ?, ?, NULL)",
  ).bind(legacySession2, "google:104999888", "dev-2", "Phone", "utente@example.com", now, now).run();
  const otherJwt = await signPampaJwt(key1.privateKey, {}, { sub: "acc_other_2" });
  await assert.rejects(() => linkPampaAccount(env, otherJwt, legacySession2), AuthConflict);
});

test("NotesAdmin: appDisconnected revoca sessioni/ospiti/biglietti e accountDeleted elimina D1 + R2", async () => {
  resetJwksCachesForTest();
  const db = createSqliteD1(schemaSql);
  const r2 = createMemoryR2();
  const env = { DB: db, AUDIO: r2, ACCOUNT_KEYS: { async jwks() { return { keys: [key1.publicJwk] }; } } };
  const now = Date.now();

  await db.prepare("INSERT INTO owner_aliases (accountId, ownerId, linkedAt) VALUES (?, ?, ?)")
    .bind("acc_del_1", "google:legacy77", now).run();
  await db.prepare("INSERT INTO sessions (token, ownerId, deviceId, deviceName, email, createdAt, lastSeenAt, revokedAt) VALUES (?, ?, ?, ?, ?, ?, ?, NULL)")
    .bind("S".repeat(44), "google:legacy77", "d1", "Tab", null, now, now).run();
  await db.prepare("INSERT INTO guests (ownerId, guestId, name, token, createdAt) VALUES (?, ?, ?, ?, ?)")
    .bind("google:legacy77", "g1", "Amico", "pg_12345", now).run();
  await db.prepare("INSERT INTO computers (ownerId, url, remoteUrl, name, model, tokenCipher, updatedAt, deviceId) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
    .bind("google:legacy77", "http://192.168.1.5", "", "PC", "large", "v1.iv.cipher", now, "d1").run();
  await db.prepare("INSERT INTO state (ownerId, tbl, rowId, op, updatedAt, hash, deviceId, receivedAt, payload, seq) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
    .bind("google:legacy77", "notes", "n1", "U", now, "h1", "d1", now, "{}", 1).run();
  await db.prepare("INSERT INTO relay_transfers (transferId, ownerId, requestId, requestedAt, kind, entityId, sha256, bytes, mime, originalName, deviceId, deviceName, createdAt, expiresAt, state) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
    .bind("tr1", "google:legacy77", "req1", now, "audio", "e1", "aa", 10, "audio/mp4", "a.m4a", "d1", "Tab", now, now + 600000, "ready").run();
  await r2.put("google:legacy77/share1/part1", "audio-bytes");
  await r2.put(`__relay/v1/${now + 600000}/tr1/0-aa`, "relay-bytes");
  await r2.put("pampa:acc_other/share2/part1", "keep-me");

  // 1) appDisconnected
  await handleAppDisconnected(env, "acc_del_1");
  const sess = await db.prepare("SELECT revokedAt FROM sessions WHERE token = ?").bind("S".repeat(44)).first();
  assert.ok(sess.revokedAt != null, "La sessione deve risultare revocata");
  const guest = await db.prepare("SELECT revokedAt FROM guests WHERE guestId = 'g1'").first();
  assert.ok(guest.revokedAt != null, "L'ospite deve risultare revocato");
  const comp = await db.prepare("SELECT tokenCipher FROM computers WHERE ownerId = 'google:legacy77'").first();
  assert.equal(comp.tokenCipher, null, "Il token cifrato del computer deve essere azzerato");
  const rev = await db.prepare("SELECT revokedBefore FROM ticket_revocations WHERE ownerId = 'google:legacy77'").first();
  assert.ok(rev && rev.revokedBefore >= now, "I biglietti PC preesistenti devono risultare revocati");

  // 2) accountDeleted
  await handleAccountDeleted(env, "acc_del_1");
  assert.equal(await db.prepare("SELECT count(*) AS n FROM state WHERE ownerId = 'google:legacy77'").first().then((r) => r.n), 0);
  assert.equal(await db.prepare("SELECT count(*) AS n FROM owner_aliases WHERE accountId = 'acc_del_1'").first().then((r) => r.n), 0);
  assert.equal(r2.store.has("google:legacy77/share1/part1"), false);
  assert.equal(r2.store.has(`__relay/v1/${now + 600000}/tr1/0-aa`), false);
  assert.equal(r2.store.has("pampa:acc_other/share2/part1"), true, "I file di altri utenti non vanno toccati");
});

test("Sessioni Pampa rispettano gli ambiti concessi per rotta (nessun bypass scope)", async () => {
  resetJwksCachesForTest();
  const db = createSqliteD1(schemaSql);
  const env = { DB: db, ACCOUNT_KEYS: { async jwks() { return { keys: [key1.publicJwk] }; } } };

  const syncOnlyJwt = await signPampaJwt(key1.privateKey, {}, { sub: "acc_scoped_1", scope: "notes.sync" });
  const login = await loginWithPampa(env, syncOnlyJwt, "d1", "Phone");
  const req = new Request("https://worker.test/v1/shares", { headers: { authorization: `Bearer ${login.token}` } });

  assert.equal(await ownerOf(req, env, "notes.sync"), "pampa:acc_scoped_1");
  await assert.rejects(() => ownerOf(req, env, "notes.share"), Unauthorized);
  await assert.rejects(() => ownerOf(req, env, "notes.relay"), Unauthorized);
  await assert.rejects(() => ownerOf(req, env, "notes.computer"), Unauthorized);
});

test("JWT revocati su appDisconnected/accountDeleted e biglietti PC bloccati anche dopo accountDeleted", async () => {
  resetJwksCachesForTest();
  const db = createSqliteD1(schemaSql);
  const computerKey = Buffer.alloc(32, 7).toString("base64");
  const env = {
    DB: db,
    COMPUTER_KEY: computerKey,
    ACCOUNT_KEYS: { async jwks() { return { keys: [key1.publicJwk] }; } },
  };
  const nowSec = Math.floor(Date.now() / 1000);
  const oldJwt = await signPampaJwt(key1.privateKey, {}, { sub: "acc_rev_1", iat: nowSec - 10, exp: nowSec + 800 });
  const login = await loginWithPampa(env, oldJwt, "d1", "Tab");
  const ticket = await issueTicket(env, login.ownerId);
  assert.ok(ticket && (await verifyTicket(env, ticket.ticket, login.ownerId)) !== null);

  // Scollegamento app: il vecchio JWT non puo' piu' essere usato ne' aprire nuove sessioni
  await handleAppDisconnected(env, "acc_rev_1");
  await assert.rejects(() => verifyPampaJwt(oldJwt, env, "notes.sync"), Unauthorized);
  await assert.rejects(() => loginWithPampa(env, oldJwt, "d2", "Tab2"), Unauthorized);
  assert.equal(await verifyTicket(env, ticket.ticket, login.ownerId), null);

  // Un nuovo JWT emesso dopo lo scollegamento torna valido
  const freshJwt = await signPampaJwt(key1.privateKey, {}, { sub: "acc_rev_1", iat: nowSec + 5, exp: nowSec + 900 });
  const relogin = await loginWithPampa(env, freshJwt, "d2", "Tab2");
  const freshTicket = await issueTicket(env, relogin.ownerId);
  assert.ok(freshTicket && (await verifyTicket(env, freshTicket.ticket, relogin.ownerId)) !== null);

  // Eliminazione account: revoca permanentemente sia nuovi JWT sia biglietti PC gia' emessi
  await handleAccountDeleted(env, "acc_rev_1");
  await assert.rejects(() => verifyPampaJwt(freshJwt, env, "notes.sync"), Unauthorized);
  const laterJwt = await signPampaJwt(key1.privateKey, {}, { sub: "acc_rev_1", iat: nowSec + 30, exp: nowSec + 900 });
  await assert.rejects(() => verifyPampaJwt(laterJwt, env, "notes.sync"), Unauthorized);
  assert.equal(
    await verifyTicket(env, freshTicket.ticket, relogin.ownerId),
    null,
    "ticket_revocations non va cancellata su accountDeleted",
  );
});

test("Migrazione strict 401/409 + conservazione legacyEmail per companion gia' configurati", async () => {
  resetJwksCachesForTest();
  const db = createSqliteD1(schemaSql);
  const env = { DB: db, ACCOUNT_KEYS: { async jwks() { return { keys: [key1.publicJwk] }; } } };
  const now = Date.now();

  // Prova legacy non valida su loginWithPampa -> 401 (mai fallback silenzioso a pampa:<sub>)
  const jwtBadLegacy = await signPampaJwt(key1.privateKey, {}, { sub: "acc_strict_1" });
  await assert.rejects(() => loginWithPampa(env, jwtBadLegacy, "d1", "Phone", "X".repeat(44)), Unauthorized);

  // Conflitto su pampa:<sub> con dati esistenti (es. computer) -> 409 e sessione Google lasciata viva
  const legacySess = "G".repeat(44);
  await db.prepare(
    "INSERT INTO sessions (token, ownerId, deviceId, deviceName, email, createdAt, lastSeenAt, revokedAt) VALUES (?, ?, ?, ?, ?, ?, ?, NULL)",
  ).bind(legacySess, "google:legacy55", "d1", "Tab", "mario@example.com", now, now).run();
  await db.prepare(
    "INSERT INTO computers (ownerId, url, remoteUrl, name, model, tokenCipher, updatedAt, deviceId) VALUES (?, ?, ?, ?, ?, NULL, ?, ?)",
  ).bind("pampa:acc_conflict_1", "http://192.168.1.9", "", "PC", "large", now, "d2").run();
  const jwtConflict = await signPampaJwt(key1.privateKey, {}, { sub: "acc_conflict_1" });
  await assert.rejects(() => loginWithPampa(env, jwtConflict, "d1", "Tab", legacySess), AuthConflict);
  const stillAlive = await db.prepare("SELECT revokedAt FROM sessions WHERE token = ?").bind(legacySess).first();
  assert.equal(stillAlive.revokedAt, null, "Su conflitto 409 la sessione Google precedente non va revocata");

  // Migrazione riuscita: legacyEmail resta valida per ownerMatches finche' c'e' una sessione attiva
  const jwtOk = await signPampaJwt(key1.privateKey, {}, { sub: "acc_clean_1" });
  const login = await loginWithPampa(env, jwtOk, "d1", "Tab", legacySess);
  assert.equal(login.ownerId, "google:legacy55");
  assert.equal(await ownerMatches(env, "google:legacy55", "mario@example.com"), true);
  await handleAppDisconnected(env, "acc_clean_1");
  assert.equal(await ownerMatches(env, "google:legacy55", "mario@example.com"), false);
});

test("JWT malformati, nbf futuro, errore RPC JWKS -> 401 (mai 500) + rotazione immediata kid", async () => {
  resetJwksCachesForTest();
  const db = createSqliteD1(schemaSql);
  let activeKeys = [key1.publicJwk];
  let jwksCalls = 0;
  const env = {
    DB: db,
    ACCOUNT_KEYS: {
      async jwks() {
        jwksCalls += 1;
        return { keys: activeKeys };
      },
    },
  };

  // Header/payload JSON `null` o primitivo -> 401
  const nullJwt = `${b64url("null")}.${b64url("null")}.${b64url("sig")}`;
  await assert.rejects(() => verifyPampaJwt(nullJwt, env, "notes.sync"), Unauthorized);

  // Firma con base64url malformato -> 401
  const validJwt = await signPampaJwt(key1.privateKey, {}, {});
  const [h, p] = validJwt.split(".");
  await assert.rejects(() => verifyPampaJwt(`${h}.${p}.@@@not_base64@@@`, env, "notes.sync"), Unauthorized);

  // `nbf` nel futuro oltre skew 60s -> 401
  const nowSec = Math.floor(Date.now() / 1000);
  const futureNbf = await signPampaJwt(key1.privateKey, {}, { nbf: nowSec + 180 });
  await assert.rejects(() => verifyPampaJwt(futureNbf, env, "notes.sync"), Unauthorized);

  // Rotazione chiave: verifica k1 (1 fetch), poi arriva k2 subito dopo -> rinfresca subito una volta e accetta
  await verifyPampaJwt(validJwt, env, "notes.sync");
  assert.equal(jwksCalls, 1);
  activeKeys = [key1.publicJwk, key2.publicJwk];
  const rotatedJwt = await signPampaJwt(key2.privateKey, { kid: "k2" }, {});
  await verifyPampaJwt(rotatedJwt, env, "notes.sync");
  assert.equal(jwksCalls, 2);

  // Errore RPC JWKS -> Unauthorized (401), mai errore interno 500
  resetJwksCachesForTest();
  const failingEnv = {
    DB: db,
    ACCOUNT_KEYS: {
      async jwks() {
        throw new Error("rpc down");
      },
    },
  };
  await assert.rejects(() => verifyPampaJwt(validJwt, failingEnv, "notes.sync"), Unauthorized);
});

test("Upgrade D1 da schema 1.4.x puro (senza tabelle Fase 4 ne' sessions.scopes) + retry migrazione + JWKS concorrente", async () => {
  resetJwksCachesForTest();
  // 1) Simula un D1 1.4.x PURO in produzione (SENZA applicare lo schema nuovo ne' migrations/001):
  //    mancano `sessions.scopes`, `owner_aliases`, `account_revocations` e `ticket_revocations`.
  const pureLegacySchema = `
    CREATE TABLE state (ownerId TEXT NOT NULL, tbl TEXT NOT NULL, rowId TEXT NOT NULL, op TEXT NOT NULL, updatedAt INTEGER NOT NULL, hash TEXT NOT NULL DEFAULT '', deviceId TEXT NOT NULL, receivedAt INTEGER NOT NULL DEFAULT 0, payload TEXT, seq INTEGER NOT NULL, PRIMARY KEY (ownerId, tbl, rowId));
    CREATE TABLE segment_chunks (ownerId TEXT NOT NULL, transcriptId TEXT NOT NULL, chunk INTEGER NOT NULL, payload TEXT NOT NULL, PRIMARY KEY (ownerId, transcriptId, chunk));
    CREATE TABLE owners (ownerId TEXT PRIMARY KEY, seq INTEGER NOT NULL DEFAULT 0, prunedSeq INTEGER NOT NULL DEFAULT 0);
    CREATE TABLE devices (ownerId TEXT NOT NULL, deviceId TEXT NOT NULL, name TEXT, lastSeenAt INTEGER NOT NULL, PRIMARY KEY (ownerId, deviceId));
    CREATE TABLE batches (ownerId TEXT NOT NULL, batchId TEXT NOT NULL, seq INTEGER NOT NULL, result TEXT NOT NULL, at INTEGER NOT NULL, PRIMARY KEY (ownerId, batchId));
    CREATE TABLE shares (ownerId TEXT NOT NULL, shareId TEXT NOT NULL, token TEXT NOT NULL, noteId TEXT NOT NULL, title TEXT NOT NULL, createdAt INTEGER NOT NULL, revokedAt INTEGER, openedAt INTEGER, opens INTEGER NOT NULL DEFAULT 0, audioBytes INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (ownerId, shareId));
    CREATE TABLE sessions (token TEXT PRIMARY KEY, ownerId TEXT NOT NULL, deviceId TEXT NOT NULL DEFAULT '', deviceName TEXT NOT NULL DEFAULT '', email TEXT, createdAt INTEGER NOT NULL, lastSeenAt INTEGER NOT NULL, revokedAt INTEGER);
    CREATE TABLE guests (ownerId TEXT NOT NULL, guestId TEXT NOT NULL, name TEXT NOT NULL, token TEXT NOT NULL, createdAt INTEGER NOT NULL, revokedAt INTEGER, lastUsedAt INTEGER, jobs INTEGER NOT NULL DEFAULT 0, seconds INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (ownerId, guestId));
    CREATE TABLE computers (ownerId TEXT PRIMARY KEY, url TEXT NOT NULL DEFAULT '', remoteUrl TEXT NOT NULL DEFAULT '', name TEXT NOT NULL DEFAULT '', model TEXT NOT NULL DEFAULT '', tokenCipher TEXT, updatedAt INTEGER NOT NULL, deviceId TEXT NOT NULL DEFAULT '');
    CREATE TABLE relay_transfers (transferId TEXT PRIMARY KEY, ownerId TEXT NOT NULL, requestId TEXT NOT NULL, requestedAt INTEGER NOT NULL, kind TEXT NOT NULL, entityId TEXT NOT NULL, sha256 TEXT NOT NULL, bytes INTEGER NOT NULL, mime TEXT NOT NULL, originalName TEXT NOT NULL, deviceId TEXT NOT NULL, deviceName TEXT NOT NULL, createdAt INTEGER NOT NULL, expiresAt INTEGER NOT NULL, state TEXT NOT NULL, cleanupAttempts INTEGER NOT NULL DEFAULT 0, nextCleanupAt INTEGER NOT NULL DEFAULT 0);
    CREATE TABLE relay_chunks (transferId TEXT NOT NULL, chunkIndex INTEGER NOT NULL, bytes INTEGER NOT NULL, sha256 TEXT NOT NULL, uploaded INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (transferId, chunkIndex));
  `;
  const upgradedDb = createSqliteD1(pureLegacySchema);
  const now = Date.now();
  const legacyToken = "Z".repeat(44);
  await upgradedDb.prepare(
    "INSERT INTO sessions (token, ownerId, deviceId, deviceName, email, createdAt, lastSeenAt, revokedAt) VALUES (?, ?, ?, ?, ?, ?, ?, NULL)",
  ).bind(legacyToken, "google:prod99", "d-old", "Phone", "prod@example.com", now, now).run();

  const env = { DB: upgradedDb, ACCOUNT_KEYS: { async jwks() { return { keys: [key1.publicJwk] }; } } };
  const scopedJwt = await signPampaJwt(key1.privateKey, {}, { sub: "acc_prod_1", scope: "notes.sync" });

  // `loginWithPampa` su D1 1.4.x puro deve creare tutte le tabelle + `sessions.scopes`, migrare l'alias e far rispettare gli scope!
  const firstLogin = await loginWithPampa(env, scopedJwt, "d1", "Phone", legacyToken);
  assert.equal(firstLogin.ownerId, "google:prod99");
  const reqShare = new Request("https://worker.test/v1/shares", { headers: { authorization: `Bearer ${firstLogin.token}` } });
  await assert.rejects(() => ownerOf(reqShare, env, "notes.share"), Unauthorized);

  // `handleAppDisconnected` sul D1 1.4.x puro registra davvero la revoca in `account_revocations`!
  const revJwt = await signPampaJwt(key1.privateKey, {}, { sub: "acc_legacy_rev", iat: Math.floor(Date.now() / 1000) - 5 });
  await handleAppDisconnected(env, "acc_legacy_rev");
  await assert.rejects(() => verifyPampaJwt(revJwt, env, "notes.sync"), Unauthorized);

  // 2) Retry dopo risposta HTTP persa: ripresentando lo stesso `legacyToken` (ora revocato) per lo STESSO
  //    `acc_prod_1` il login deve riuscire idempotentemente; per un altro account resta 401.
  const retryLogin = await loginWithPampa(env, scopedJwt, "d1", "Phone", legacyToken);
  assert.equal(retryLogin.ownerId, "google:prod99");
  const otherJwt = await signPampaJwt(key1.privateKey, {}, { sub: "acc_other_99", scope: "notes.sync" });
  await assert.rejects(() => loginWithPampa(env, otherJwt, "d2", "Other", legacyToken), Unauthorized);

  // 3) Rotazione chiave JWKS concorrente: due chiamate parallele sul nuovo `kid: "k2"` devono
  //    condividere l'unico refresh in volo e riuscire entrambe (nessun 401 spurio da cooldown).
  resetJwksCachesForTest();
  let activeKeys = [key1.publicJwk];
  let rpcCount = 0;
  const slowEnv = {
    DB: upgradedDb,
    ACCOUNT_KEYS: {
      async jwks() {
        rpcCount += 1;
        await new Promise((r) => setTimeout(r, 25));
        return { keys: activeKeys };
      },
    },
  };
  const jwtK1 = await signPampaJwt(key1.privateKey, { kid: "k1" }, { sub: "acc_rot_1" });
  await verifyPampaJwt(jwtK1, slowEnv, "notes.sync");
  assert.equal(rpcCount, 1);

  activeKeys = [key1.publicJwk, key2.publicJwk];
  const jwtK2 = await signPampaJwt(key2.privateKey, { kid: "k2" }, { sub: "acc_rot_1" });
  const [c1, c2] = await Promise.all([
    verifyPampaJwt(jwtK2, slowEnv, "notes.sync"),
    verifyPampaJwt(jwtK2, slowEnv, "notes.sync"),
  ]);
  assert.equal(c1.sub, "acc_rot_1");
  assert.equal(c2.sub, "acc_rot_1");
  assert.equal(rpcCount, 2, "Le due richieste concorrenti devono coalizzarsi in un solo refresh");
});

test("handleAccountDeleted: retry sicuro dopo guasto R2 + putAudio in volo non lascia orfani R2", async () => {
  resetJwksCachesForTest();
  const db = createSqliteD1(schemaSql);
  const r2 = createMemoryR2();
  let failDeleteOnce = true;
  const flakyR2 = {
    ...r2,
    async delete(keys) {
      if (failDeleteOnce) {
        failDeleteOnce = false;
        throw new Error("R2 transient outage");
      }
      return r2.delete(keys);
    },
  };
  const now = Date.now();
  const env = { DB: db, AUDIO: flakyR2, ACCOUNT_KEYS: { async jwks() { return { keys: [key1.publicJwk] }; } } };

  await db.prepare("INSERT INTO owner_aliases (accountId, ownerId, linkedAt, legacyEmail) VALUES (?, ?, ?, ?)")
    .bind("acc_retry_del", "google:legacy88", now, "u@example.com").run();
  await db.prepare("INSERT INTO relay_transfers (transferId, ownerId, requestId, requestedAt, kind, entityId, sha256, bytes, mime, originalName, deviceId, deviceName, createdAt, expiresAt, state) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
    .bind("tr-r", "google:legacy88", "req-r", now, "audio", "e1", "aa", 10, "audio/mp4", "a.m4a", "d1", "Tab", now, now + 600000, "ready").run();
  await r2.put("google:legacy88/sh1/p1", "share-audio");
  await r2.put(`__relay/v1/${now + 600000}/tr-r/0-aa`, "relay-audio");

  // Primo tentativo fallisce su R2: D1 deve conservare i riferimenti per il retry ma gli accessi sono gia' bloccati
  await assert.rejects(() => handleAccountDeleted(env, "acc_retry_del"), /R2 transient outage/);
  const aliasStillThere = await db.prepare("SELECT ownerId FROM owner_aliases WHERE accountId = 'acc_retry_del'").first();
  assert.equal(aliasStillThere?.ownerId, "google:legacy88", "owner_aliases deve restare finche' R2 non e' pulito");

  // Secondo tentativo: ora pulisce tutto in R2 e poi rimuove le righe D1
  await handleAccountDeleted(env, "acc_retry_del");
  assert.equal(r2.store.size, 0, "Nessun oggetto R2 deve restare dopo il retry");
  assert.equal(await db.prepare("SELECT count(*) AS n FROM owner_aliases WHERE accountId = 'acc_retry_del'").first().then((r) => r.n), 0);

  // Upload `putAudio` che corre con la revoca della condivisione -> l'oggetto R2 appena scritto va rimosso subito
  const shareR2 = createMemoryR2();
  const shareEnv = {
    DB: db,
    AUDIO: {
      ...shareR2,
      async head(key) {
        return shareR2.store.has(key) ? { size: shareR2.store.get(key).length } : null;
      },
      async put(key, value) {
        await shareR2.put(key, value);
        // Simula revoca/accountDeleted arrivata mentre l'upload R2 era in volo
        await db.prepare("UPDATE shares SET revokedAt = ? WHERE shareId = 'sh-race'").bind(Date.now()).run();
        return { size: 5 };
      },
    },
  };
  await db.prepare("INSERT INTO state (ownerId, tbl, rowId, op, updatedAt, hash, deviceId, receivedAt, payload, seq) VALUES (?, 'notes', 'n1', 'U', ?, 'h', 'd', ?, '{}', 1)")
    .bind("pampa:acc_sh", now, now).run();
  await db.prepare("INSERT INTO state (ownerId, tbl, rowId, op, updatedAt, hash, deviceId, receivedAt, payload, seq) VALUES (?, 'sessions', 's1', 'U', ?, 'h', 'd', ?, '{\"noteId\":\"n1\"}', 2)")
    .bind("pampa:acc_sh", now, now).run();
  await db.prepare("INSERT INTO state (ownerId, tbl, rowId, op, updatedAt, hash, deviceId, receivedAt, payload, seq) VALUES (?, 'audio_parts', 'p1', 'U', ?, 'h', 'd', ?, '{\"sessionId\":\"s1\"}', 3)")
    .bind("pampa:acc_sh", now, now).run();
  await db.prepare("INSERT INTO shares (ownerId, shareId, token, noteId, title, createdAt, revokedAt, opens, audioBytes) VALUES (?, 'sh-race', 'tok1234567890123456789012', 'n1', 'T', ?, NULL, 0, 0)")
    .bind("pampa:acc_sh", now).run();

  const uploadReq = new Request("https://worker.test/v1/shares/sh-race/audio/p1", {
    method: "PUT",
    headers: { "content-type": "audio/mp4" },
    body: "bytes",
  });
  await assert.rejects(() => putAudio(shareEnv, "pampa:acc_sh", "sh-race", "p1", uploadReq), NotFound);
  assert.equal(shareR2.store.size, 0, "Un putAudio revocato in volo non deve lasciare orfani in R2");
});

test("corse reali: handleAccountDeleted a meta' push (writeGroup e batch finale) + appDisconnected prima di attachLegacyAlias", async () => {
  resetJwksCachesForTest();
  const now = Date.now();

  // Helper per iniettare un evento amministrativo in un punto preciso della sequenza SQL/batch
  function wrapDb(baseDb, { onBeforeBatch, onBeforePrepareRun }) {
    return {
      sqlite: baseDb.sqlite,
      prepare(sql) {
        const prepared = baseDb.prepare(sql);
        const wrapBound = (bound) => ({
          ...bound,
          async run() {
            if (onBeforePrepareRun) await onBeforePrepareRun(sql);
            return bound.run();
          },
        });
        return {
          bind(...params) {
            return wrapBound(prepared.bind(...params));
          },
          first: () => prepared.first(),
          all: () => prepared.all(),
          async run() {
            if (onBeforePrepareRun) await onBeforePrepareRun(sql);
            return prepared.run();
          },
        };
      },
      async batch(statements) {
        if (onBeforeBatch) await onBeforeBatch(statements);
        return baseDb.batch(statements);
      },
    };
  }

  // 1) Corsa su `writeGroup`: `push` supera il controllo iniziale (owner vivo), poi
  //    `handleAccountDeleted` scatta subito prima del batch di `writeGroup`.
  {
    const db = createSqliteD1(schemaSql);
    const r2 = createMemoryR2();
    const baseEnv = { DB: db, AUDIO: r2, ACCOUNT_KEYS: { async jwks() { return { keys: [key1.publicJwk] }; } } };
    await db.prepare("INSERT INTO owner_aliases (accountId, ownerId, linkedAt, legacyEmail) VALUES (?, ?, ?, ?)")
      .bind("acc_race_wg", "google:legacy_wg", now, "wg@example.com").run();
    await db.prepare("INSERT INTO owners (ownerId, seq, prunedSeq) VALUES (?, 0, 0)").bind("google:legacy_wg").run();

    let fired = false;
    const raceEnv = {
      ...baseEnv,
      DB: wrapDb(db, {
        async onBeforeBatch(stmts) {
          if (!fired && stmts[0]?._sql?.includes("UPDATE owners SET seq")) {
            fired = true;
            await handleAccountDeleted(baseEnv, "acc_race_wg");
          }
        },
      }),
    };
    await assert.rejects(
      () => push(raceEnv, "google:legacy_wg", {
        deviceId: "dev-1",
        batchId: "batch-wg",
        changes: [{ tbl: "notes", id: "n-wg", op: "U", updatedAt: now, hash: "hwg", payload: { id: "n-wg", title: "Race" } }],
      }),
      Unauthorized,
    );
    assert.equal(fired, true, "L'hook su writeGroup deve essere effettivamente scattato");
    for (const table of ["owners", "state", "devices", "batches"]) {
      const count = await db.prepare(`SELECT count(*) AS n FROM ${table}`).first();
      assert.equal(count.n, 0, `Tabella ${table} deve restare vuota dopo race su writeGroup`);
    }
  }

  // 2) Corsa sul batch finale (`devices`/`batches`): `push` supera anche `writeGroup`, poi
  //    `handleAccountDeleted` scatta subito prima del batch finale.
  {
    const db = createSqliteD1(schemaSql);
    const r2 = createMemoryR2();
    const baseEnv = { DB: db, AUDIO: r2, ACCOUNT_KEYS: { async jwks() { return { keys: [key1.publicJwk] }; } } };
    await db.prepare("INSERT INTO owners (ownerId, seq, prunedSeq) VALUES (?, 0, 0)").bind("pampa:acc_race_fin").run();

    let fired = false;
    const raceEnv = {
      ...baseEnv,
      DB: wrapDb(db, {
        async onBeforeBatch(stmts) {
          if (!fired && stmts[0]?._sql?.includes("SELECT 1 AS alive FROM owners")) {
            fired = true;
            await handleAccountDeleted(baseEnv, "acc_race_fin");
          }
        },
      }),
    };
    await assert.rejects(
      () => push(raceEnv, "pampa:acc_race_fin", {
        deviceId: "dev-1",
        batchId: "batch-fin",
        changes: [{ tbl: "notes", id: "n-fin", op: "U", updatedAt: now, hash: "hfin", payload: { id: "n-fin", title: "Fin" } }],
      }),
      Unauthorized,
    );
    assert.equal(fired, true, "L'hook sul batch finale deve essere effettivamente scattato");
    for (const table of ["owners", "state", "devices", "batches"]) {
      const count = await db.prepare(`SELECT count(*) AS n FROM ${table}`).first();
      assert.equal(count.n, 0, `Tabella ${table} deve restare vuota dopo race sul batch finale`);
    }
  }

  // 3) Corsa su `attachLegacyAlias`: `loginWithPampa` supera `verifyPampaJwt` con un JWT valido,
  //    poi `handleAppDisconnected` scatta subito prima dell'INSERT in `owner_aliases`.
  {
    const db = createSqliteD1(schemaSql);
    const baseEnv = { DB: db, ACCOUNT_KEYS: { async jwks() { return { keys: [key1.publicJwk] }; } } };
    const jwt = await signPampaJwt(key1.privateKey, {}, { sub: "acc_disc_mid", iat: Math.floor(Date.now() / 1000) });
    await db.prepare("INSERT INTO sessions (token, ownerId, deviceId, deviceName, email, createdAt, lastSeenAt, revokedAt) VALUES (?, ?, 'd1', 'Tab', 'a@b.c', ?, ?, NULL)")
      .bind("legacy_tok_for_disc_race_12345678901234567890", "google:sub_disc_mid", now, now).run();

    let fired = false;
    const raceEnv = {
      ...baseEnv,
      DB: wrapDb(db, {
        async onBeforePrepareRun(sql) {
          if (!fired && sql.includes("INSERT OR IGNORE INTO owner_aliases")) {
            fired = true;
            await handleAppDisconnected(baseEnv, "acc_disc_mid");
          }
        },
      }),
    };
    await assert.rejects(
      () => loginWithPampa(raceEnv, jwt, "dev-new", "Phone", "legacy_tok_for_disc_race_12345678901234567890"),
      Unauthorized,
    );
    assert.equal(fired, true, "L'hook su attachLegacyAlias deve essere effettivamente scattato");
    const aliasCount = await db.prepare("SELECT count(*) AS n FROM owner_aliases WHERE accountId = 'acc_disc_mid'").first();
    assert.equal(aliasCount.n, 0, "Nessun alias deve essere collegato dopo appDisconnected concorrente");
    const pampaSessions = await db.prepare("SELECT count(*) AS n FROM sessions WHERE deviceId = 'dev-new'").first();
    assert.equal(pampaSessions.n, 0, "Nessuna sessione nuova deve essere creata dopo appDisconnected concorrente");
  }

  // 4) Percorsi reali su un alias Google in `deleted_owners`:
  //    a) `loginWithGoogle` reale (RS256 ID token verificato via JWKS) rifiuta con `Unauthorized`
  //    b) `linkPampaAccount` / `loginWithPampa` da un ALTRO Account Pampa non puo' collegare l'alias eliminato
  {
    const db = createSqliteD1(schemaSql);
    const rsa = await crypto.subtle.generateKey(
      { name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" },
      true,
      ["sign", "verify"],
    );
    const rsaPubJwk = { ...(await crypto.subtle.exportKey("jwk", rsa.publicKey)), kid: "g-kid-1", alg: "RS256", use: "sig" };
    const signGoogleIdToken = async (sub, email) => {
      const iat = Math.floor(Date.now() / 1000);
      const hdr = b64url(JSON.stringify({ alg: "RS256", typ: "JWT", kid: "g-kid-1" }));
      const pay = b64url(JSON.stringify({
        iss: "https://accounts.google.com",
        aud: "test-google-client-id",
        sub,
        email,
        name: "Utente",
        iat,
        exp: iat + 3600,
      }));
      const sig = new Uint8Array(
        await crypto.subtle.sign("RSASSA-PKCS1-v1_5", rsa.privateKey, new TextEncoder().encode(`${hdr}.${pay}`)),
      );
      return `${hdr}.${pay}.${b64url(sig)}`;
    };

    const baseEnv = {
      DB: db,
      GOOGLE_CLIENT_ID: "test-google-client-id",
      ACCOUNT_KEYS: { async jwks() { return { keys: [key1.publicJwk] }; } },
    };
    await db.prepare("INSERT INTO owner_aliases (accountId, ownerId, linkedAt, legacyEmail) VALUES (?, ?, ?, ?)")
      .bind("acc_del_g", "google:deleted_g", now, "g@example.com").run();
    await handleAccountDeleted(baseEnv, "acc_del_g");

    const realFetch = globalThis.fetch;
    globalThis.fetch = async (input, init) => {
      if (String(input).startsWith("https://www.googleapis.com/oauth2/v3/certs")) {
        return new Response(JSON.stringify({ keys: [rsaPubJwk] }), {
          status: 200,
          headers: { "content-type": "application/json" },
        });
      }
      return realFetch(input, init);
    };
    try {
      const googleToken = await signGoogleIdToken("deleted_g", "g@example.com");
      await assert.rejects(
        () => loginWithGoogle(baseEnv, googleToken, "dev-g", "OldPhone"),
        Unauthorized,
      );
      const otherPampaJwt = await signPampaJwt(key1.privateKey, {}, { sub: "acc_other_clean" });
      await assert.rejects(
        () => linkPampaAccount(baseEnv, otherPampaJwt, undefined, googleToken),
        Unauthorized,
      );
      await assert.rejects(
        () => loginWithPampa(baseEnv, otherPampaJwt, "dev-other", "OtherPhone", undefined, googleToken),
        Unauthorized,
      );
      const aliasCount = await db.prepare("SELECT count(*) AS n FROM owner_aliases WHERE ownerId = 'google:deleted_g'").first();
      assert.equal(aliasCount.n, 0, "Un alias eliminato non deve poter essere ricollegato a un altro Account Pampa");
      const sessionCount = await db.prepare("SELECT count(*) AS n FROM sessions WHERE ownerId = 'google:deleted_g'").first();
      assert.equal(sessionCount.n, 0, "Nessuna sessione deve essere aperta su un ownerId eliminato");
    } finally {
      globalThis.fetch = realFetch;
    }
  }
});
