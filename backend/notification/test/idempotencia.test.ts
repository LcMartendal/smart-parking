/**
 * Teste de integração (node:test) contra o notification-db real.
 * Rodar: docker compose run --rm --no-deps notification npm test
 */
import 'reflect-metadata';
import { randomUUID } from 'node:crypto';
import { after, before, test } from 'node:test';
import assert from 'node:assert/strict';
import type { DataSource } from 'typeorm';
import { criarBanco } from '../src/banco.js';
import { MensagemInvalida, carregarContratos, processar, texto, validar } from '../src/processamento.js';

let ds: DataSource;

before(async () => {
  carregarContratos();
  ds = await criarBanco();
});

after(async () => {
  await ds.destroy();
});

function evento(messageId = randomUUID()) {
  return {
    messageId,
    correlationId: randomUUID(),
    type: 'AgendamentoConfirmado',
    version: 1,
    occurredAt: new Date().toISOString(),
    payload: {
      agendamentoId: randomUUID(),
      usuarioId: randomUUID(),
      inicio: '2027-01-01T10:00:00Z',
      fim: '2027-01-01T11:00:00Z',
      confirmadoEm: new Date().toISOString(),
    },
  };
}

test('mesmo messageId duas vezes gera uma única notificação (R1)', async () => {
  const e = evento();
  const msg = validar(Buffer.from(JSON.stringify(e)));
  assert.equal(await processar(ds, msg, 0), true);
  assert.equal(await processar(ds, msg, 0), false);
  const [{ n }] = await ds.query(`select count(*)::int as n from notificacao where message_id = $1`, [e.messageId]);
  assert.equal(n, 1);
});

test('processamento concorrente do mesmo messageId gera uma única notificação (R4)', async () => {
  const e = evento();
  const msg = validar(Buffer.from(JSON.stringify(e)));
  const r = await Promise.allSettled(Array.from({ length: 5 }, () => processar(ds, msg, 0)));
  const sucessos = r.filter((x) => x.status === 'fulfilled' && x.value === true).length;
  assert.equal(sucessos, 1);
  const [{ n }] = await ds.query(`select count(*)::int as n from notificacao where message_id = $1`, [e.messageId]);
  assert.equal(n, 1);
});

test('mensagem fora do contrato é rejeitada (F4)', () => {
  const e: any = evento();
  delete e.payload.usuarioId;
  assert.throws(() => validar(Buffer.from(JSON.stringify(e))), MensagemInvalida);
  assert.throws(() => validar(Buffer.from('{nao e json')), MensagemInvalida);
});

test('confirmação mostra o horário local da vaga, não UTC', () => {
  const t = texto(validar(Buffer.from(JSON.stringify(evento()))));
  assert.match(t, /01\/01\/2027,? 07:00/); // 10:00Z = 07:00 em São Paulo
  assert.doesNotMatch(t, /T10:00:00Z/);
});

test('versionamento: v1 e v2 de AgendamentoConfirmado convivem', () => {
  const v1 = evento();
  const v2: any = { ...evento(), version: 2 };
  v2.payload.valor = 10;
  assert.doesNotMatch(texto(validar(Buffer.from(JSON.stringify(v1)))), /R\$/);
  assert.match(texto(validar(Buffer.from(JSON.stringify(v2)))), /R\$ 10,00/);
  const v2SemValor: any = { ...evento(), version: 2 };
  assert.throws(() => validar(Buffer.from(JSON.stringify(v2SemValor))), MensagemInvalida); // v2 exige valor
  assert.throws(() => validar(Buffer.from(JSON.stringify({ ...evento(), version: 9 }))), MensagemInvalida);
});
