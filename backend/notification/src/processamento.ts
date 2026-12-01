import { readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { createRequire } from 'node:module';
import type { DataSource } from 'typeorm';
import { config } from './config.js';
import { esperar } from './segredos.js';

// ajv e ajv-formats são CommonJS
const require = createRequire(import.meta.url);
const Ajv2020 = require('ajv/dist/2020').default;
const addFormats = require('ajv-formats').default ?? require('ajv-formats');

export interface Envelope {
  messageId: string;
  correlationId: string;
  type: string;
  version: number;
  occurredAt: string;
  payload: Record<string, any>;
}

export class MensagemInvalida extends Error {}

const TIPOS = [
  'AgendamentoConfirmado',
  'AgendamentoCancelado',
  'AgendamentoExpirado',
  'EntradaRegistrada',
  'SaidaRegistrada',
] as const;

type Validador = ((dado: unknown) => boolean) & { errors?: unknown };
let validadores: Map<string, Validador> | undefined;

/** Carrega os schemas de contracts/ (Ajv, JSON Schema 2020-12). */
export function carregarContratos(dir = config.contratos): void {
  const ajv = new Ajv2020({ allErrors: true, strict: false });
  addFormats(ajv);
  ajv.addSchema(JSON.parse(readFileSync(join(dir, 'envelope.schema.json'), 'utf8')));
  const mapa = new Map<string, Validador>();
  for (const arq of readdirSync(join(dir, 'eventos'))) {
    const schema = JSON.parse(readFileSync(join(dir, 'eventos', arq), 'utf8'));
    const [tipo, versao] = arq.split('.'); // ex.: AgendamentoConfirmado.v2.schema.json
    if ((TIPOS as readonly string[]).includes(tipo)) mapa.set(`${tipo}.${versao}`, ajv.compile(schema));
  }
  validadores = mapa;
}

/** Valida envelope e payload pelos contratos. Inválida → MensagemInvalida (nack com requeue). */
export function validar(corpo: Buffer): Envelope {
  if (!validadores) carregarContratos();
  let msg: any;
  try {
    msg = JSON.parse(corpo.toString('utf8'));
  } catch (e) {
    throw new MensagemInvalida(`JSON malformado: ${(e as Error).message}`);
  }
  const v = validadores!.get(`${msg?.type}.v${msg?.version}`);
  if (!v) throw new MensagemInvalida(`tipo/versão sem contrato: ${msg?.type} v${msg?.version}`);
  if (!v(msg)) throw new MensagemInvalida(`fora do contrato: ${JSON.stringify(v.errors)}`);
  return msg as Envelope;
}

const horaLocal = (iso: string) =>
  new Date(iso).toLocaleString('pt-BR', { timeZone: config.fuso, dateStyle: 'short', timeStyle: 'short' });

export function texto(m: Envelope): string {
  const p = m.payload;
  switch (m.type) {
    case 'AgendamentoConfirmado':
      // v1 não traz o valor; v2 traz (versionamento de eventos)
      return `Pagamento${m.version >= 2 ? ` de R$ ${Number(p.valor).toFixed(2).replace('.', ',')}` : ''} aprovado. `
        + `Sua vaga para ${horaLocal(p.inicio)} está confirmada; o QR code já está disponível.`;
    case 'AgendamentoCancelado':
      return p.motivo === 'PAGAMENTO_RECUSADO'
        ? 'O pagamento foi recusado e o agendamento foi cancelado. Nenhum valor foi cobrado.'
        : `Agendamento cancelado (${p.motivo}). Reembolso de ${Math.round(p.percentualReembolso * 100)}%.`;
    case 'AgendamentoExpirado':
      return 'O pagamento não foi confirmado no prazo e o agendamento expirou.';
    case 'EntradaRegistrada':
      return p.origem === 'OPERADOR'
        ? `Entrada liberada manualmente pelo operador (${p.motivo}).`
        : 'Entrada registrada. Bom estacionamento!';
    case 'SaidaRegistrada':
      return 'Saída registrada. Obrigado!';
    default:
      return m.type;
  }
}

/** RF-19 / RN-18: notificações mais antigas que a retenção e registros técnicos (mensagens processadas). */
export async function limpar(ds: DataSource): Promise<{ notificacoes: number; processadas: number }> {
  const [, notificacoes] = await ds.query(
    `delete from notificacao where criada_em < now() - make_interval(days => $1)`, [config.retencaoNotificacoesDias]);
  const [, processadas] = await ds.query(
    `delete from mensagem_processada where processada_em < now() - make_interval(days => $1)`,
    [config.retencaoTecnicaDias]);
  return { notificacoes, processadas };
}

/**
 * R1: insere o messageId e a notificação na mesma transação. Retorna false se duplicada.
 * A2: o atraso acontece antes do commit; um docker kill nesse intervalo desfaz tudo e a
 * mensagem (sem ack) é reentregue a outra réplica.
 */
export async function processar(ds: DataSource, m: Envelope, atrasoMs = config.atrasoMs): Promise<boolean> {
  return ds.transaction(async (em) => {
    const r = await em.query(
      `insert into mensagem_processada(message_id, tipo) values ($1, $2) on conflict do nothing returning message_id`,
      [m.messageId, m.type],
    );
    if (r.length === 0) return false;
    await em.query(
      `insert into notificacao(usuario_id, agendamento_id, tipo, mensagem, message_id, replica)
       values ($1, $2, $3, $4, $5, $6)`,
      [m.payload.usuarioId, m.payload.agendamentoId ?? null, m.type, texto(m), m.messageId, config.replica],
    );
    if (atrasoMs > 0) await esperar(atrasoMs);
    return true;
  });
}
