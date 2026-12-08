-- Migrazione una tantum per database D1 gia' esistenti (da M13 / v1.4.x) verso Account Pampa.
-- Su un D1 nuovo basta `schema.sql`; su un D1 gia' in produzione eseguire:
--   npx wrangler d1 execute pampa-notes --remote --file=./migrations/001_pampa_account.sql
--
-- Le nuove tabelle idempotenti (`CREATE TABLE IF NOT EXISTS`) vengono PRIMA dell'`ALTER TABLE`,
-- cosi' anche se il Worker ha gia' aggiunto `sessions.scopes` al primo avvio, le tabelle vengono
-- create prima di un eventuale errore innocuo `duplicate column`.

CREATE TABLE IF NOT EXISTS owner_aliases (
  accountId   TEXT    PRIMARY KEY,
  ownerId     TEXT    NOT NULL UNIQUE,
  linkedAt    INTEGER NOT NULL,
  legacyEmail TEXT
);
CREATE INDEX IF NOT EXISTS owner_aliases_owner ON owner_aliases(ownerId);

CREATE TABLE IF NOT EXISTS account_revocations (
  accountId     TEXT    PRIMARY KEY,
  revokedBefore INTEGER NOT NULL,
  deletedAt     INTEGER
);

CREATE TABLE IF NOT EXISTS ticket_revocations (
  ownerId       TEXT    PRIMARY KEY,
  revokedBefore INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS deleted_owners (
  ownerId   TEXT    PRIMARY KEY,
  deletedAt INTEGER NOT NULL
);

ALTER TABLE sessions ADD COLUMN scopes TEXT;
