/**
 * Operazioni di amministrazione chiamate dal Worker `pampa-account` via service binding (`NotesAdmin`).
 *
 * `accountId` e' il `sub` grezzo dell'Account Pampa (`acc_...`, senza prefisso `pampa:`).
 * Ogni operazione risolve `owner_aliases` e agisce sia su `pampa:<accountId>` sia sull'eventuale
 * `ownerId` legacy (`google:<sub>`) collegato.
 */

import { ensurePampaSchema, type Env } from "./auth";

const RELAY_PREFIX = "__relay/v1/";

async function ownersForAccount(env: Env, accountId: string): Promise<string[]> {
  const trimmed = accountId.trim();
  if (!trimmed) return [];
  const owners = new Set<string>([`pampa:${trimmed}`]);
  try {
    const alias = await env.DB.prepare("SELECT ownerId FROM owner_aliases WHERE accountId = ?")
      .bind(trimmed)
      .first<{ ownerId: string }>();
    if (alias?.ownerId) owners.add(alias.ownerId);
  } catch (error) {
    if (!isMissingTable(error)) throw error;
  }
  return Array.from(owners);
}

async function deleteR2Prefix(bucket: R2Bucket | undefined, prefix: string): Promise<void> {
  if (!bucket) return;
  let cursor: string | undefined;
  do {
    const page = await bucket.list({ prefix, cursor, limit: 128 });
    if (page.objects.length) {
      await bucket.delete(page.objects.map((o) => o.key));
    }
    cursor = page.truncated ? page.cursor : undefined;
  } while (cursor);
}

/**
 * Eliminazione definitiva dell'Account Pampa: cancella tutte le righe D1 e tutti gli oggetti R2
 * (audio condivisi + relay temporaneo) sia sotto `pampa:<accountId>` sia sotto l'eventuale alias.
 */
export async function handleAccountDeleted(env: Env, accountId: string): Promise<void> {
  const trimmed = accountId.trim();
  if (!trimmed) return;
  await ensurePampaSchema(env);
  const now = Date.now();
  const revokedBeforeSec = Math.floor(now / 1000);
  const ticketRevokedBefore = now + 1;

  // 1) Prima di tutto registra la cancellazione in `account_revocations`: impedisce sia nuovi
  //    login sia la creazione concorrente di nuovi `owner_aliases` prima di leggere gli owner.
  await env.DB.prepare(
    `INSERT INTO account_revocations (accountId, revokedBefore, deletedAt) VALUES (?, ?, ?)
     ON CONFLICT(accountId) DO UPDATE SET
       revokedBefore = MAX(account_revocations.revokedBefore, excluded.revokedBefore),
       deletedAt = COALESCE(account_revocations.deletedAt, excluded.deletedAt)`,
  ).bind(trimmed, revokedBeforeSec, now).run();

  const owners = await ownersForAccount(env, trimmed);
  if (!owners.length) return;

  for (const ownerId of owners) {
    await env.DB.prepare("UPDATE sessions SET revokedAt = ? WHERE ownerId = ? AND revokedAt IS NULL")
      .bind(now, ownerId)
      .run();
    await env.DB.prepare("UPDATE guests SET revokedAt = ? WHERE ownerId = ? AND revokedAt IS NULL")
      .bind(now, ownerId)
      .run();
    await env.DB.prepare("UPDATE computers SET tokenCipher = NULL WHERE ownerId = ?")
      .bind(ownerId)
      .run();
    // Chiude subito anche condivisioni e trasferimenti relay attivi: eventuali upload in volo
    // vedono la revoca/stato `deleting` e annullano/puliscono l'oggetto scritto in R2.
    await env.DB.prepare("UPDATE shares SET revokedAt = ? WHERE ownerId = ? AND revokedAt IS NULL")
      .bind(now, ownerId)
      .run();
    try {
      await env.DB.prepare("UPDATE relay_transfers SET state = 'deleting' WHERE ownerId = ? AND state != 'deleting'")
        .bind(ownerId)
        .run();
    } catch (error) {
      if (!isMissingTable(error)) throw error;
    }
    // Conserviamo la revoca dei biglietti PC e il segno di eliminazione dell'owner (NON li
    // cancelliamo): un biglietto ancora non scaduto non torna valido e un `push` gia' autenticato
    // in volo non puo' ricreare righe in D1 dopo la fine di `handleAccountDeleted`.
    await env.DB.prepare(
      `INSERT INTO deleted_owners (ownerId, deletedAt) VALUES (?, ?)
       ON CONFLICT(ownerId) DO UPDATE SET deletedAt = MIN(deleted_owners.deletedAt, excluded.deletedAt)`,
    ).bind(ownerId, now).run();
    await env.DB.prepare(
      `INSERT INTO ticket_revocations (ownerId, revokedBefore) VALUES (?, ?)
       ON CONFLICT(ownerId) DO UPDATE SET revokedBefore = MAX(ticket_revocations.revokedBefore, excluded.revokedBefore)`,
    ).bind(ownerId, ticketRevokedBefore).run();
  }

  // 2) Elimina gli oggetti R2 (relay + audio condivisi) PRIMA di cancellare `relay_transfers` e
  //    `owner_aliases` da D1: se R2 fallisce a meta', un retry di `accountDeleted` ritrova tutti i
  //    prefissi relay e l'eventuale alias Google senza lasciare orfani.
  const transferIdsByOwner = new Map<string, string[]>();
  for (const ownerId of owners) {
    const ids: string[] = [];
    try {
      const transfers = await env.DB.prepare(
        "SELECT transferId, expiresAt FROM relay_transfers WHERE ownerId = ?",
      ).bind(ownerId).all<{ transferId: string; expiresAt: number }>();
      for (const row of transfers.results ?? []) {
        ids.push(row.transferId);
        await deleteR2Prefix(env.AUDIO, `${RELAY_PREFIX}${row.expiresAt}/${row.transferId}/`);
      }
    } catch (error) {
      if (!isMissingTable(error)) throw error;
    }
    transferIdsByOwner.set(ownerId, ids);
    await deleteR2Prefix(env.AUDIO, `${ownerId}/`);
  }

  // 3) R2 e' pulito: ora cancella tutte le righe D1 (eccetto i segni di revoca e `owner_aliases`,
  //    che resta fino al termine dello sweep finale R2 cosi' un retry non perde il prefisso Google).
  const dataTables = [
    "relay_transfers",
    "shares",
    "sessions",
    "guests",
    "computers",
    "batches",
    "devices",
    "segment_chunks",
    "state",
    "owners",
  ];
  for (const ownerId of owners) {
    for (const transferId of transferIdsByOwner.get(ownerId) ?? []) {
      try {
        await env.DB.prepare("DELETE FROM relay_chunks WHERE transferId = ?").bind(transferId).run();
      } catch (error) {
        if (!isMissingTable(error)) throw error;
      }
    }
    for (const table of dataTables) {
      try {
        await env.DB.prepare(`DELETE FROM ${table} WHERE ownerId = ?`).bind(ownerId).run();
      } catch (error) {
        if (!isMissingTable(error)) throw error;
      }
    }
  }

  // 4) Passata finale su R2 PRIMA di cancellare `owner_aliases`: se questo sweep fallisce su R2,
  //    il retry ritrova ancora l'alias Google e completa la pulizia.
  for (const ownerId of owners) {
    await deleteR2Prefix(env.AUDIO, `${ownerId}/`);
  }

  // 5) Solo a pulizia R2 completamente riuscita elimina `owner_aliases`.
  await env.DB.prepare("DELETE FROM owner_aliases WHERE accountId = ?").bind(trimmed).run();
}

/**
 * Scollegamento dell'app Pampa Notes dall'Account Pampa: revoca i JWT emessi finora, sessioni,
 * ospiti e tutti i biglietti PC emessi fino a questo momento (e azzera il token custodito del companion).
 */
export async function handleAppDisconnected(env: Env, accountId: string): Promise<void> {
  const trimmed = accountId.trim();
  if (!trimmed) return;
  await ensurePampaSchema(env);
  const now = Date.now();
  const revokedBeforeSec = Math.floor(now / 1000);
  const ticketRevokedBefore = now + 1;

  // Prima di leggere `owner_aliases`, registra la revoca in `account_revocations`: impedisce a
  // un login concorrente con JWT precedente allo scollegamento di collegare un alias `google:...`
  // e aprire una sessione che sfuggirebbe al ciclo di revoca qui sotto.
  await env.DB.prepare(
    `INSERT INTO account_revocations (accountId, revokedBefore, deletedAt) VALUES (?, ?, NULL)
     ON CONFLICT(accountId) DO UPDATE SET
       revokedBefore = MAX(account_revocations.revokedBefore, excluded.revokedBefore)`,
  ).bind(trimmed, revokedBeforeSec).run();

  const owners = await ownersForAccount(env, trimmed);
  if (!owners.length) return;

  for (const ownerId of owners) {
    await env.DB.prepare("UPDATE sessions SET revokedAt = ? WHERE ownerId = ? AND revokedAt IS NULL")
      .bind(now, ownerId)
      .run();
    await env.DB.prepare("UPDATE guests SET revokedAt = ? WHERE ownerId = ? AND revokedAt IS NULL")
      .bind(now, ownerId)
      .run();
    await env.DB.prepare("UPDATE computers SET tokenCipher = NULL WHERE ownerId = ?")
      .bind(ownerId)
      .run();
    await env.DB.prepare(
      `INSERT INTO ticket_revocations (ownerId, revokedBefore) VALUES (?, ?)
       ON CONFLICT(ownerId) DO UPDATE SET revokedBefore = MAX(ticket_revocations.revokedBefore, excluded.revokedBefore)`,
    ).bind(ownerId, ticketRevokedBefore).run();
  }
}

function isMissingTable(error: unknown): boolean {
  const msg = error instanceof Error ? error.message : String(error);
  return msg.toLowerCase().includes("no such table");
}
