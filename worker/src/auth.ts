/**
 * Chi sta chiamando.
 *
 * Quattro strade per lo stesso risultato — un `ownerId` — e nessuna passa da una password:
 *
 *  - un **token di sessione** emesso da qui (`POST /v1/auth/pampa` o legacy `POST /v1/auth/google`):
 *    l'app apre una sessione durevole per dispositivo e la revoca su logout o scollegamento;
 *  - un **JWT Account Pampa** emesso da `account.pampa-apps.com` (`EdDSA` / `Ed25519`, `typ = "at+jwt"`,
 *    `aud = "notes"`, `azp = "dev.pampa.pampanotes"`, `scope` separato da spazi): verificato contro
 *    il service binding RPC `ACCOUNT_KEYS.jwks()` o fallback HTTPS `/.well-known/jwks.json`.
 *    L'`ownerId` nativo e' `pampa:<sub>`, oppure un alias `google:<sub>` registrato in `owner_aliases`;
 *  - un **ID token di Google** (solo retrocompatibilita' server per client 1.4.x se `GOOGLE_CLIENT_ID` e' impostato);
 *  - un **token di sviluppo** dalla configurazione (`AUTH_DEV_TOKENS`), per girare in locale.
 */

export interface AccountKeysBinding {
  jwks(): Promise<{ keys: JsonWebKey[] }>;
}

export interface Env {
  DB: D1Database;
  AUDIO?: R2Bucket;
  AUTH_DEV_TOKENS?: string;
  GOOGLE_CLIENT_ID?: string;
  ACCOUNT_KEYS?: AccountKeysBinding;
  PAMPA_ACCOUNT_ISSUER?: string;
  PAMPA_ACCOUNT_JWKS_URL?: string;
  PAMPA_ACCOUNT_ALLOWED_AZP?: string;
  PAMPA_ALLOW_DEV_AZP?: string;
  TOMBSTONE_RETENTION_DAYS?: string;
  PROTOCOL_VERSION?: string;
  /** L'origine con cui si costruiscono i link condivisi, se diversa da quella della richiesta (un dominio davanti al Worker). */
  PUBLIC_ORIGIN?: string;
  /**
   * La chiave con cui si cifra il token del computer di casa (`computer.ts`): 32 byte in base64.
   * Un segreto (`wrangler secret put COMPUTER_KEY`, in locale `.dev.vars`), mai in wrangler.toml.
   */
  COMPUTER_KEY?: string;
}

export type PampaScope = "notes.sync" | "notes.share" | "notes.relay" | "notes.computer";

export class Unauthorized extends Error {}
export class AuthConflict extends Error {}

const GOOGLE_JWKS = "https://www.googleapis.com/oauth2/v3/certs";
const GOOGLE_ISSUERS = new Set(["https://accounts.google.com", "accounts.google.com"]);

const DEFAULT_PAMPA_ISSUER = "https://account.pampa-apps.com";
const DEFAULT_PAMPA_JWKS = "https://account.pampa-apps.com/.well-known/jwks.json";
const DEFAULT_PAMPA_AZP = "dev.pampa.pampanotes";
const PAMPA_AUDIENCE = "notes";
const JWT_SKEW_S = 60;
const JWKS_TTL_MS = 3_600_000;
const JWKS_RETRY_COOLDOWN_MS = 60_000;

/** Le chiavi di Google, tenute per un'ora. */
let googleJwksCache: { keys: JsonWebKey[]; fetchedAt: number } | null = null;

/** Le chiavi di Account Pampa per fonte (service binding o URL JWKS), tenute per un'ora. */
const pampaJwksCache = new Map<string, { keys: JsonWebKey[]; fetchedAt: number }>();
/** Richieste JWKS in corso per fonte: evita tempeste di fetch concorrenti su rotazione chiavi. */
const pampaJwksInFlight = new Map<string, Promise<JsonWebKey[]>>();
/** Cooldown per singolo `kid` sconosciuto, cosi' una rotazione chiave rinfresca subito una volta. */
const pampaUnknownKidCooldown = new Map<string, number>();

/** Database D1 gia' verificati per le colonne aggiunte in Fase 4 (`sessions.scopes`, `owner_aliases.legacyEmail`). */
const migratedDbs = new WeakSet<object>();

/**
 * Rete di sicurezza per D1 aggiornati da 1.4.x senza aver ancora eseguito `migrations/001_pampa_account.sql`:
 * crea idempotentemente le tabelle di Account Pampa/revoca e aggiunge `sessions.scopes` e
 * `owner_aliases.legacyEmail` una sola volta per isolato.
 */
export async function ensurePampaSchema(env: Env): Promise<void> {
  if (migratedDbs.has(env.DB as object)) return;
  const createStatements = [
    `CREATE TABLE IF NOT EXISTS owner_aliases (
       accountId   TEXT    PRIMARY KEY,
       ownerId     TEXT    NOT NULL UNIQUE,
       linkedAt    INTEGER NOT NULL,
       legacyEmail TEXT
     )`,
    "CREATE INDEX IF NOT EXISTS owner_aliases_owner ON owner_aliases(ownerId)",
    `CREATE TABLE IF NOT EXISTS account_revocations (
       accountId     TEXT    PRIMARY KEY,
       revokedBefore INTEGER NOT NULL,
       deletedAt     INTEGER
     )`,
    `CREATE TABLE IF NOT EXISTS ticket_revocations (
       ownerId       TEXT    PRIMARY KEY,
       revokedBefore INTEGER NOT NULL
     )`,
    `CREATE TABLE IF NOT EXISTS deleted_owners (
       ownerId   TEXT    PRIMARY KEY,
       deletedAt INTEGER NOT NULL
     )`,
  ];
  for (const sql of createStatements) {
    await env.DB.prepare(sql).run();
  }
  for (const sql of [
    "ALTER TABLE sessions ADD COLUMN scopes TEXT",
    "ALTER TABLE owner_aliases ADD COLUMN legacyEmail TEXT",
  ]) {
    try {
      await env.DB.prepare(sql).run();
    } catch (error) {
      const msg = (error instanceof Error ? error.message : String(error)).toLowerCase();
      if (!msg.includes("duplicate column") && !msg.includes("no such table")) throw error;
    }
  }
  migratedDbs.add(env.DB as object);
}

/** Solo per i test unitari: azzera le cache JWKS in memoria. */
export function resetJwksCachesForTest(): void {
  googleJwksCache = null;
  pampaJwksCache.clear();
  pampaJwksInFlight.clear();
  pampaUnknownKidCooldown.clear();
}

export function bearerOf(request: Request): string {
  const header = request.headers.get("authorization") ?? "";
  return header.startsWith("Bearer ") ? header.slice(7).trim() : "";
}

export async function ownerOf(request: Request, env: Env, requiredScope?: PampaScope): Promise<string> {
  const token = bearerOf(request);
  if (!token) throw new Unauthorized("manca il token");

  const dev = devOwner(token, env.AUTH_DEV_TOKENS ?? "");
  if (dev) return dev;

  const session = await sessionOwner(env, token, requiredScope);
  if (session) return session;

  const algHint = peekJwtHeader(token);
  if (algHint && (algHint.alg === "EdDSA" || algHint.typ === "at+jwt")) {
    const claims = await verifyPampaJwt(token, env, requiredScope);
    return await resolvePampaOwner(env, claims.sub);
  }

  if (!env.GOOGLE_CLIENT_ID) throw new Unauthorized("token non riconosciuto");
  return (await googleIdentity(token, env.GOOGLE_CLIENT_ID)).ownerId;
}

function peekJwtHeader(token: string): { alg?: string; typ?: string } | null {
  const parts = token.split(".");
  if (parts.length !== 3) return null;
  try {
    const parsed: unknown = JSON.parse(base64UrlDecodeText(parts[0]));
    if (!isPlainObject(parsed)) return null;
    return {
      alg: typeof parsed.alg === "string" ? parsed.alg : undefined,
      typ: typeof parsed.typ === "string" ? parsed.typ : undefined,
    };
  } catch {
    return null;
  }
}

function devOwner(token: string, table: string): string | null {
  for (const pair of table.split(",")) {
    // Si divide al primo `:` e basta: un ownerId come `google:123` ne ha un altro dentro, e
    // tagliarlo li' darebbe a un token di sviluppo il proprietario `google`, che non e' nessuno.
    const at = pair.indexOf(":");
    if (at < 0) continue;
    const t = pair.slice(0, at).trim();
    const owner = pair.slice(at + 1).trim();
    if (t && owner && timingSafeEqual(t, token)) return owner;
  }
  return null;
}

/** Un confronto che non esce al primo carattere diverso: quanto ci mette direbbe quanti erano giusti. */
function timingSafeEqual(a: string, b: string): boolean {
  if (a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}

// ---------------------------------------------------------------------------------------------
// Le sessioni e gli alias Account Pampa <-> legacy Google
// ---------------------------------------------------------------------------------------------

interface SessionRow {
  token: string;
  ownerId: string;
  email?: string | null;
  scopes?: string | null;
  lastSeenAt: number;
}

async function sessionOwner(env: Env, token: string, requiredScope?: PampaScope): Promise<string | null> {
  // Un token di sessione e' lungo e senza punti: un JWT ha due punti, un token di sviluppo e' corto.
  if (token.length < 40 || token.includes(".")) return null;
  const row = await env.DB.prepare("SELECT * FROM sessions WHERE token = ? AND revokedAt IS NULL").bind(token).first<SessionRow>();
  if (!row) return null;
  if (requiredScope && typeof row.scopes === "string") {
    const granted = new Set(row.scopes.trim().split(/\s+/).filter(Boolean));
    if (!granted.has(requiredScope)) {
      throw new Unauthorized(`ambito richiesto mancante: ${requiredScope}`);
    }
  }
  // «Visto l'ultima volta» si aggiorna al massimo una volta all'ora: e' un'informazione per il
  // pannello, non una scrittura per richiesta.
  if (Date.now() - row.lastSeenAt > 3_600_000) {
    await env.DB.prepare("UPDATE sessions SET lastSeenAt = ? WHERE token = ?").bind(Date.now(), token).run();
  }
  return row.ownerId;
}

export async function resolvePampaOwner(env: Env, accountId: string): Promise<string> {
  try {
    const alias = await env.DB.prepare("SELECT ownerId FROM owner_aliases WHERE accountId = ?")
      .bind(accountId)
      .first<{ ownerId: string }>();
    if (alias?.ownerId) return alias.ownerId;
  } catch (error) {
    if (!isMissingTableError(error)) throw error;
  }
  return `pampa:${accountId}`;
}

export interface LoginResult {
  token: string;
  ownerId: string;
  email: string | null;
  name: string | null;
}

export interface LinkResult {
  ownerId: string;
  linked: boolean;
}

/**
 * Apre una sessione da un JWT Account Pampa (`aud = "notes"`, almeno `notes.sync`).
 * Se arriva anche un `legacySessionToken` (o `legacyGoogleIdToken`) valido appartenente a un
 * vecchio account `google:<sub>`, collega l'alias in `owner_aliases` prima di emettere la nuova
 * sessione, cosi' tutti i dati D1/R2 esistenti restano accessibili senza spostare nulla.
 */
export async function loginWithPampa(
  env: Env,
  pampaJwt: string,
  deviceId: string,
  deviceName: string,
  legacySessionToken?: string,
  legacyGoogleIdToken?: string,
): Promise<LoginResult> {
  await ensurePampaSchema(env);
  const claims = await verifyPampaJwt(pampaJwt, env, "notes.sync");
  const hasLegacyProof = Boolean(legacySessionToken?.trim() || legacyGoogleIdToken?.trim());
  let legacyToRevoke: string | null = null;
  if (hasLegacyProof) {
    const legacy = await resolveLegacyGoogleProof(env, claims.sub, legacySessionToken, legacyGoogleIdToken);
    if (!legacy) {
      throw new Unauthorized("prova account Google precedente mancante o non valida");
    }
    await attachLegacyAlias(env, claims.sub, legacy.ownerId, legacy.email, claims.iat);
    legacyToRevoke = legacy.sessionTokenToRevoke;
  }
  const ownerId = await resolvePampaOwner(env, claims.sub);
  const token = newSessionToken();
  const now = Date.now();
  const normalizedScopes = Array.from(claims.scopes).sort().join(" ");
  // Inserimento condizionato contro revoca concorrente (`appDisconnected` / `accountDeleted`
  // arrivata fra `verifyPampaJwt` e questo INSERT).
  const inserted = await insertPampaSessionGuarded(
    env,
    token,
    ownerId,
    deviceId || "",
    deviceName || "",
    normalizedScopes,
    now,
    claims.sub,
    claims.iat,
  );
  if (!inserted) {
    throw new Unauthorized("app scollegata");
  }
  // Revoca della vecchia sessione Google SOLO dopo che la nuova sessione Pampa e' scritta in D1:
  // se l'INSERT fallisce o se la risposta HTTP si perde e il client riprova, la migrazione e' ripetibile.
  if (legacyToRevoke) await logout(env, legacyToRevoke);
  return { token, ownerId, email: null, name: null };
}

async function insertPampaSessionGuarded(
  env: Env,
  token: string,
  ownerId: string,
  deviceId: string,
  deviceName: string,
  scopes: string,
  now: number,
  accountId: string,
  iatSec: number,
): Promise<boolean> {
  try {
    const res = await env.DB.prepare(
      `INSERT INTO sessions (token, ownerId, deviceId, deviceName, email, scopes, createdAt, lastSeenAt, revokedAt)
       SELECT ?, ?, ?, ?, NULL, ?, ?, ?, NULL
       WHERE NOT EXISTS (
         SELECT 1 FROM account_revocations
         WHERE accountId = ? AND (deletedAt IS NOT NULL OR ? <= revokedBefore)
       )
         AND NOT EXISTS (
           SELECT 1 FROM deleted_owners WHERE ownerId = ?
         )`,
    ).bind(token, ownerId, deviceId, deviceName, scopes, now, now, accountId, iatSec, ownerId).run();
    return (res.meta.changes ?? 0) > 0;
  } catch (error) {
    if (!isMissingTableError(error)) throw error;
    const res = await env.DB.prepare(
      "INSERT INTO sessions (token, ownerId, deviceId, deviceName, email, scopes, createdAt, lastSeenAt, revokedAt) VALUES (?, ?, ?, ?, NULL, ?, ?, ?, NULL)",
    ).bind(token, ownerId, deviceId, deviceName, scopes, now, now).run();
    return (res.meta.changes ?? 0) > 0;
  }
}

/**
 * Endpoint esplicito di collegamento fra Account Pampa e un vecchio account `google:<sub>`:
 * richiede una prova valida su entrambi i lati e fallisce con 401/409 in caso di prova invalida o conflitto.
 */
export async function linkPampaAccount(
  env: Env,
  pampaJwt: string,
  legacySessionToken?: string,
  legacyGoogleIdToken?: string,
): Promise<LinkResult> {
  await ensurePampaSchema(env);
  const claims = await verifyPampaJwt(pampaJwt, env, "notes.sync");
  const legacy = await resolveLegacyGoogleProof(env, claims.sub, legacySessionToken, legacyGoogleIdToken);
  if (!legacy) throw new Unauthorized("prova account Google precedente mancante o non valida");
  const linked = await attachLegacyAlias(env, claims.sub, legacy.ownerId, legacy.email, claims.iat);
  if (legacy.sessionTokenToRevoke) await logout(env, legacy.sessionTokenToRevoke);
  return { ownerId: legacy.ownerId, linked };
}

async function resolveLegacyGoogleProof(
  env: Env,
  accountId: string,
  legacySessionToken?: string,
  legacyGoogleIdToken?: string,
): Promise<{ ownerId: string; email: string | null; sessionTokenToRevoke: string | null } | null> {
  const sess = legacySessionToken?.trim() ?? "";
  if (sess && sess.length >= 40 && !sess.includes(".")) {
    const row = await env.DB.prepare("SELECT ownerId, email, revokedAt FROM sessions WHERE token = ?")
      .bind(sess)
      .first<{ ownerId: string; email: string | null; revokedAt: number | null }>();
    if (row && row.ownerId.startsWith("google:")) {
      if (row.revokedAt === null || row.revokedAt === undefined) {
        const email = row.email?.trim() || (await latestEmailForOwner(env, row.ownerId));
        return { ownerId: row.ownerId, email, sessionTokenToRevoke: sess };
      }
      // Ripetizione idempotente dopo una risposta HTTP persa: se l'alias fra questo esatto
      // `accountId` e `row.ownerId` e' gia' registrato, la vecchia sessione era gia' stata
      // revocata dalla migrazione precedente e il client puo' completare il login senza 401.
      try {
        const alias = await env.DB.prepare("SELECT ownerId FROM owner_aliases WHERE accountId = ?")
          .bind(accountId)
          .first<{ ownerId: string }>();
        if (alias?.ownerId === row.ownerId) {
          const email = row.email?.trim() || (await latestEmailForOwner(env, row.ownerId));
          return { ownerId: row.ownerId, email, sessionTokenToRevoke: null };
        }
      } catch (error) {
        if (!isMissingTableError(error)) throw error;
      }
    }
  }
  const idToken = legacyGoogleIdToken?.trim() ?? "";
  if (idToken && env.GOOGLE_CLIENT_ID) {
    try {
      const id = await googleIdentity(idToken, env.GOOGLE_CLIENT_ID);
      if (id.ownerId.startsWith("google:")) {
        const email = id.email?.trim() || (await latestEmailForOwner(env, id.ownerId));
        return { ownerId: id.ownerId, email, sessionTokenToRevoke: null };
      }
    } catch {
      return null;
    }
  }
  return null;
}

async function latestEmailForOwner(env: Env, ownerId: string): Promise<string | null> {
  const row = await env.DB.prepare(
    "SELECT email FROM sessions WHERE ownerId = ? AND email IS NOT NULL AND email != '' ORDER BY lastSeenAt DESC LIMIT 1",
  ).bind(ownerId).first<{ email: string }>();
  return row?.email?.trim() || null;
}

async function attachLegacyAlias(
  env: Env,
  accountId: string,
  legacyOwnerId: string,
  legacyEmail: string | null,
  iatSec: number,
): Promise<boolean> {
  const nativeOwnerId = `pampa:${accountId}`;
  const now = Date.now();
  // Un solo statement condizionato: evita corse TOCTOU fra il controllo di dati nativi su
  // `pampa:<accountId>`, l'eventuale scollegamento/eliminazione concorrente (`account_revocations`)
  // e la creazione dell'alias, controllando tutte le tabelle dati.
  const inserted = await env.DB.prepare(
    `INSERT OR IGNORE INTO owner_aliases (accountId, ownerId, linkedAt, legacyEmail)
     SELECT ?, ?, ?, ?
     WHERE NOT EXISTS (
       SELECT 1 FROM account_revocations
       WHERE accountId = ? AND (deletedAt IS NOT NULL OR ? <= revokedBefore)
     )
       AND NOT EXISTS (SELECT 1 FROM deleted_owners WHERE ownerId = ?)
       AND NOT EXISTS (SELECT 1 FROM state WHERE ownerId = ?)
       AND NOT EXISTS (SELECT 1 FROM shares WHERE ownerId = ?)
       AND NOT EXISTS (SELECT 1 FROM computers WHERE ownerId = ?)
       AND NOT EXISTS (SELECT 1 FROM guests WHERE ownerId = ?)
       AND NOT EXISTS (SELECT 1 FROM relay_transfers WHERE ownerId = ?)
       AND NOT EXISTS (SELECT 1 FROM owner_aliases WHERE accountId = ? OR ownerId = ?)`,
  ).bind(
    accountId,
    legacyOwnerId,
    now,
    legacyEmail,
    accountId,
    iatSec,
    legacyOwnerId,
    nativeOwnerId,
    nativeOwnerId,
    nativeOwnerId,
    nativeOwnerId,
    nativeOwnerId,
    accountId,
    legacyOwnerId,
  ).run();

  const changed = (inserted.meta.changes ?? 0) > 0;
  if (!changed) {
    const rev = await env.DB.prepare(
      "SELECT deletedAt, revokedBefore FROM account_revocations WHERE accountId = ? LIMIT 1",
    ).bind(accountId).first<{ deletedAt: number | null; revokedBefore: number }>();
    if (rev?.deletedAt !== null && rev?.deletedAt !== undefined) {
      throw new Unauthorized("account eliminato");
    }
    if (rev && iatSec <= rev.revokedBefore) {
      throw new Unauthorized("app scollegata");
    }
    const deletedLegacy = await env.DB.prepare(
      "SELECT 1 AS hit FROM deleted_owners WHERE ownerId = ? LIMIT 1",
    ).bind(legacyOwnerId).first<{ hit: number }>();
    if (deletedLegacy) {
      throw new Unauthorized("account eliminato");
    }

    const existingByAccount = await env.DB.prepare("SELECT ownerId, legacyEmail FROM owner_aliases WHERE accountId = ?")
      .bind(accountId)
      .first<{ ownerId: string; legacyEmail: string | null }>();
    if (existingByAccount) {
      if (existingByAccount.ownerId === legacyOwnerId) {
        if (!existingByAccount.legacyEmail && legacyEmail) {
          await env.DB.prepare("UPDATE owner_aliases SET legacyEmail = ? WHERE accountId = ? AND legacyEmail IS NULL")
            .bind(legacyEmail, accountId)
            .run();
        }
        return false;
      }
      throw new AuthConflict("questo Account Pampa e' gia' collegato a un altro archivio");
    }

    const existingByOwner = await env.DB.prepare("SELECT accountId FROM owner_aliases WHERE ownerId = ?")
      .bind(legacyOwnerId)
      .first<{ accountId: string }>();
    if (existingByOwner && existingByOwner.accountId !== accountId) {
      throw new AuthConflict("questo archivio Google e' gia' collegato a un altro Account Pampa");
    }

    throw new AuthConflict("l'Account Pampa ha gia' dati propri: usa l'adozione dall'app");
  }

  return true;
}

/**
 * Apre una sessione da un ID token di Google (retrocompatibilita' client 1.4.x).
 */
export async function loginWithGoogle(env: Env, idToken: string, deviceId: string, deviceName: string): Promise<LoginResult> {
  if (!env.GOOGLE_CLIENT_ID) throw new Unauthorized("accesso Google non configurato sul server");
  await ensurePampaSchema(env);
  const identity = await googleIdentity(idToken, env.GOOGLE_CLIENT_ID);
  const token = newSessionToken();
  const now = Date.now();
  const inserted = await env.DB.prepare(
    `INSERT INTO sessions (token, ownerId, deviceId, deviceName, email, createdAt, lastSeenAt, revokedAt)
     SELECT ?, ?, ?, ?, ?, ?, ?, NULL
     WHERE NOT EXISTS (SELECT 1 FROM deleted_owners WHERE ownerId = ?)`,
  ).bind(token, identity.ownerId, deviceId || "", deviceName || "", identity.email, now, now, identity.ownerId).run();
  if ((inserted.meta.changes ?? 0) === 0) {
    throw new Unauthorized("account eliminato");
  }
  return { token, ownerId: identity.ownerId, email: identity.email, name: identity.name };
}

/** Chiude la sessione del token presentato. Un token che non e' una sessione (dev, JWT) non ha niente da chiudere. */
export async function logout(env: Env, token: string): Promise<boolean> {
  if (!token) return false;
  const result = await env.DB.prepare("UPDATE sessions SET revokedAt = ? WHERE token = ? AND revokedAt IS NULL").bind(Date.now(), token).run();
  return (result.meta.changes ?? 0) > 0;
}

function newSessionToken(): string {
  const bytes = new Uint8Array(32);
  crypto.getRandomValues(bytes);
  let binary = "";
  for (const b of bytes) binary += String.fromCharCode(b);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

// ---------------------------------------------------------------------------------------------
// Account Pampa (`EdDSA` / `Ed25519`, `typ = "at+jwt"`, `aud = "notes"`)
// ---------------------------------------------------------------------------------------------

export interface PampaAccessClaims {
  iss: string;
  sub: string;
  aud: string;
  azp: string;
  scope: string;
  sid: string;
  iat: number;
  exp: number;
  jti: string;
  scopes: Set<string>;
}

function allowedAzpSet(env: Env): Set<string> {
  const raw = (env.PAMPA_ACCOUNT_ALLOWED_AZP ?? DEFAULT_PAMPA_AZP)
    .split(",")
    .map((s) => s.trim())
    .filter(Boolean);
  const set = new Set(raw.length ? raw : [DEFAULT_PAMPA_AZP]);
  if (env.PAMPA_ALLOW_DEV_AZP === "1" || env.PAMPA_ALLOW_DEV_AZP === "true") {
    set.add(`${DEFAULT_PAMPA_AZP}.debug`);
    set.add(`${DEFAULT_PAMPA_AZP}.dev`);
  }
  return set;
}

export async function verifyPampaJwt(
  token: string,
  env: Env,
  requiredScope?: PampaScope,
): Promise<PampaAccessClaims> {
  const parts = token.split(".");
  if (parts.length !== 3) throw new Unauthorized("non e' un JWT");
  let rawHeader: unknown;
  let rawClaims: unknown;
  try {
    rawHeader = JSON.parse(base64UrlDecodeText(parts[0]));
    rawClaims = JSON.parse(base64UrlDecodeText(parts[1]));
  } catch {
    throw new Unauthorized("JWT malformato");
  }
  if (!isPlainObject(rawHeader) || !isPlainObject(rawClaims)) {
    throw new Unauthorized("JWT malformato");
  }
  const header = rawHeader;
  const claims = rawClaims;

  if (header.alg !== "EdDSA") throw new Unauthorized("algoritmo inatteso");
  if (header.typ !== "at+jwt") throw new Unauthorized("tipo token inatteso");
  if (typeof header.kid !== "string" || !header.kid) throw new Unauthorized("kid mancante");

  const expectedIssuer = (env.PAMPA_ACCOUNT_ISSUER ?? DEFAULT_PAMPA_ISSUER).replace(/\/+$/, "");
  if (claims.iss !== expectedIssuer) throw new Unauthorized("emittente inatteso");
  if (claims.aud !== PAMPA_AUDIENCE) throw new Unauthorized("pubblico inatteso");
  if (typeof claims.sub !== "string" || !claims.sub) throw new Unauthorized("sub mancante");
  if (typeof claims.azp !== "string" || !allowedAzpSet(env).has(claims.azp)) {
    throw new Unauthorized("app chiamante non autorizzata");
  }
  if (typeof claims.scope !== "string") throw new Unauthorized("scope mancante");
  const scopes = new Set(claims.scope.trim().split(/\s+/).filter(Boolean));
  if (requiredScope && !scopes.has(requiredScope)) {
    throw new Unauthorized(`ambito richiesto mancante: ${requiredScope}`);
  }
  if (typeof claims.iat !== "number" || !Number.isFinite(claims.iat)) throw new Unauthorized("iat mancante");
  if (typeof claims.exp !== "number" || !Number.isFinite(claims.exp)) throw new Unauthorized("exp mancante");
  const nowSec = Math.floor(Date.now() / 1000);
  if (claims.exp + JWT_SKEW_S < nowSec) throw new Unauthorized("token scaduto");
  if (claims.iat - JWT_SKEW_S > nowSec) throw new Unauthorized("token non ancora valido");
  if (claims.nbf !== undefined) {
    if (typeof claims.nbf !== "number" || !Number.isFinite(claims.nbf)) throw new Unauthorized("nbf non valido");
    if (claims.nbf - JWT_SKEW_S > nowSec) throw new Unauthorized("token non ancora valido");
  }

  const jwk = await pampaKey(env, header.kid);
  if (jwk.kty !== "OKP" || jwk.crv !== "Ed25519" || typeof jwk.x !== "string" || !jwk.x) {
    throw new Unauthorized("chiave Account Pampa non valida");
  }
  let ok = false;
  try {
    const key = await crypto.subtle.importKey(
      "jwk",
      { kty: "OKP", crv: "Ed25519", x: jwk.x },
      { name: "Ed25519" },
      false,
      ["verify"],
    );
    const data = new TextEncoder().encode(`${parts[0]}.${parts[1]}`);
    const sig = base64UrlDecode(parts[2]);
    ok = await crypto.subtle.verify("Ed25519", key, sig, data);
  } catch {
    throw new Unauthorized("firma non valida");
  }
  if (!ok) throw new Unauthorized("firma non valida");

  await ensurePampaSchema(env);
  await assertAccountNotRevoked(env, claims.sub, claims.iat);

  return {
    iss: claims.iss,
    sub: claims.sub,
    aud: claims.aud,
    azp: claims.azp,
    scope: claims.scope,
    sid: typeof claims.sid === "string" ? claims.sid : "",
    iat: claims.iat,
    exp: claims.exp,
    jti: typeof claims.jti === "string" ? claims.jti : "",
    scopes,
  };
}

async function assertAccountNotRevoked(env: Env, accountId: string, iatSec: number): Promise<void> {
  try {
    const rev = await env.DB.prepare("SELECT revokedBefore, deletedAt FROM account_revocations WHERE accountId = ?")
      .bind(accountId)
      .first<{ revokedBefore: number; deletedAt: number | null }>();
    if (!rev) return;
    if (rev.deletedAt !== null && rev.deletedAt !== undefined) {
      throw new Unauthorized("account eliminato");
    }
    if (iatSec <= rev.revokedBefore) {
      throw new Unauthorized("app scollegata");
    }
  } catch (error) {
    if (error instanceof Unauthorized) throw error;
    if (!isMissingTableError(error)) throw error;
  }
}

async function fetchPampaKeys(env: Env, cacheKey: string): Promise<JsonWebKey[]> {
  const existing = pampaJwksInFlight.get(cacheKey);
  if (existing) return existing;

  const task = (async (): Promise<JsonWebKey[]> => {
    let keys: JsonWebKey[];
    try {
      if (env.ACCOUNT_KEYS) {
        const body = await env.ACCOUNT_KEYS.jwks();
        keys = Array.isArray(body?.keys) ? body.keys : [];
      } else {
        const jwksUrl = env.PAMPA_ACCOUNT_JWKS_URL?.trim() || DEFAULT_PAMPA_JWKS;
        const response = await fetch(jwksUrl);
        if (!response.ok) throw new Unauthorized("chiavi Account Pampa non disponibili");
        const body = (await response.json()) as { keys?: JsonWebKey[] };
        keys = Array.isArray(body?.keys) ? body.keys : [];
      }
    } catch (error) {
      if (error instanceof Unauthorized) throw error;
      throw new Unauthorized("chiavi Account Pampa non disponibili");
    }
    pampaJwksCache.set(cacheKey, { keys, fetchedAt: Date.now() });
    return keys;
  })();

  pampaJwksInFlight.set(cacheKey, task);
  try {
    return await task;
  } finally {
    pampaJwksInFlight.delete(cacheKey);
  }
}

async function pampaKey(env: Env, kid: string): Promise<JsonWebKey> {
  const cacheKey = env.ACCOUNT_KEYS ? "rpc:ACCOUNT_KEYS" : (env.PAMPA_ACCOUNT_JWKS_URL?.trim() || DEFAULT_PAMPA_JWKS);
  const find = (keys: JsonWebKey[]) => keys.find((k) => (k as { kid?: string }).kid === kid);
  const now = Date.now();
  const cached = pampaJwksCache.get(cacheKey);
  const fetchedFresh = !cached || now - cached.fetchedAt > JWKS_TTL_MS;
  const keys = fetchedFresh ? await fetchPampaKeys(env, cacheKey) : cached.keys;
  let key = find(keys);
  if (!key && !fetchedFresh) {
    // Se un'altra richiesta concorrente sta gia' rinfrescando il JWKS, si accoda a quella invece di
    // rimbalzare sul cooldown con 401 durante una rotazione chiave.
    const inFlight = pampaJwksInFlight.get(cacheKey);
    if (inFlight) {
      key = find(await inFlight);
    }
    if (!key) {
      const missKey = `${cacheKey}\u0000${kid}`;
      const lastMiss = pampaUnknownKidCooldown.get(missKey) ?? 0;
      if (now - lastMiss > JWKS_RETRY_COOLDOWN_MS) {
        pampaUnknownKidCooldown.set(missKey, now);
        if (pampaUnknownKidCooldown.size > 128) {
          const oldest = pampaUnknownKidCooldown.keys().next().value;
          if (oldest !== undefined) pampaUnknownKidCooldown.delete(oldest);
        }
        key = find(await fetchPampaKeys(env, cacheKey));
        if (key) pampaUnknownKidCooldown.delete(missKey);
      }
    }
  }
  if (!key) throw new Unauthorized("chiave sconosciuta");
  return key;
}

// ---------------------------------------------------------------------------------------------
// Google (retrocompatibilita' server per client 1.4.x)
// ---------------------------------------------------------------------------------------------

interface GoogleIdentity {
  ownerId: string;
  email: string | null;
  name: string | null;
}

async function googleIdentity(idToken: string, clientId: string): Promise<GoogleIdentity> {
  const parts = idToken.split(".");
  if (parts.length !== 3) throw new Unauthorized("non e' un JWT");
  let rawHeader: unknown;
  let rawClaims: unknown;
  try {
    rawHeader = JSON.parse(base64UrlDecodeText(parts[0]));
    rawClaims = JSON.parse(base64UrlDecodeText(parts[1]));
  } catch {
    throw new Unauthorized("JWT malformato");
  }
  if (!isPlainObject(rawHeader) || !isPlainObject(rawClaims)) {
    throw new Unauthorized("JWT malformato");
  }
  const header = rawHeader as { alg?: string; kid?: string };
  const claims = rawClaims as { iss?: string; aud?: string; exp?: number; sub?: string; email?: string; name?: string };

  if (header.alg !== "RS256") throw new Unauthorized("algoritmo inatteso");
  if (!claims.iss || !GOOGLE_ISSUERS.has(claims.iss)) throw new Unauthorized("emittente inatteso");
  if (claims.aud !== clientId) throw new Unauthorized("pubblico inatteso");
  if (typeof claims.exp !== "number" || claims.exp * 1000 < Date.now()) throw new Unauthorized("token scaduto");
  if (typeof claims.sub !== "string" || !claims.sub) throw new Unauthorized("manca il sub");

  const jwk = await googleKey(header.kid ?? "");
  let ok = false;
  try {
    const key = await crypto.subtle.importKey("jwk", jwk, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["verify"]);
    const data = new TextEncoder().encode(`${parts[0]}.${parts[1]}`);
    ok = await crypto.subtle.verify("RSASSA-PKCS1-v1_5", key, base64UrlDecode(parts[2]), data);
  } catch {
    throw new Unauthorized("firma non valida");
  }
  if (!ok) throw new Unauthorized("firma non valida");
  return { ownerId: `google:${claims.sub}`, email: typeof claims.email === "string" ? claims.email : null, name: typeof claims.name === "string" ? claims.name : null };
}

async function fetchGoogleKeys(): Promise<JsonWebKey[]> {
  const response = await fetch(GOOGLE_JWKS);
  if (!response.ok) throw new Unauthorized("chiavi di Google non disponibili");
  const body = (await response.json()) as { keys: JsonWebKey[] };
  googleJwksCache = { keys: body.keys, fetchedAt: Date.now() };
  return body.keys;
}

async function googleKey(kid: string): Promise<JsonWebKey> {
  const find = (keys: JsonWebKey[]) => keys.find((k) => (k as { kid?: string }).kid === kid);
  const keys = !googleJwksCache || Date.now() - googleJwksCache.fetchedAt > JWKS_TTL_MS ? await fetchGoogleKeys() : googleJwksCache.keys;
  let key = find(keys);
  if (!key && googleJwksCache && Date.now() - googleJwksCache.fetchedAt > JWKS_RETRY_COOLDOWN_MS) {
    key = find(await fetchGoogleKeys());
  }
  if (!key) throw new Unauthorized("chiave sconosciuta");
  return key;
}

function isPlainObject(value: unknown): value is Record<string, unknown> {
  return value !== null && typeof value === "object" && !Array.isArray(value);
}

function isMissingTableError(error: unknown): boolean {
  const msg = error instanceof Error ? error.message : String(error);
  return msg.toLowerCase().includes("no such table");
}

function base64UrlDecode(input: string): Uint8Array {
  const padded = input.replace(/-/g, "+").replace(/_/g, "/") + "=".repeat((4 - (input.length % 4)) % 4);
  const binary = atob(padded);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
  return bytes;
}

function base64UrlDecodeText(input: string): string {
  return new TextDecoder().decode(base64UrlDecode(input));
}
