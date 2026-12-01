import { createHash } from 'node:crypto';
import type amqp from 'amqplib';
import { log } from './log.js';
import { esperar } from './segredos.js';

/**
 * A3 + F4: limite de 3 tentativas antes da DLQ.
 *
 * No RabbitMQ 4, um basic.nack com requeue=true (AMQP 0.9.1) NÃO incrementa o x-delivery-count
 * da fila quorum; o broker só conta quando o consumidor cai com a mensagem pendente. Sozinho, o
 * x-delivery-limit=3 nunca dispararia para uma mensagem venenosa. Por isso o consumidor conta as
 * tentativas (por messageId, ou hash do corpo) e, na terceira, faz nack sem requeue: a fila
 * quorum faz o dead-letter para estacionamento.dlx e a mensagem cai na .dlq. O x-delivery-limit
 * continua valendo para o caso de uma réplica morrer no meio (F2).
 */
export const LIMITE = 3;
const MAX_CHAVES = 10_000;
const contagem = new Map<string, number>();

function chave(m: amqp.ConsumeMessage): string {
  return m.properties.messageId || `sha256:${createHash('sha256').update(m.content).digest('hex')}`;
}

export function concluir(m: amqp.ConsumeMessage): void {
  contagem.delete(chave(m));
}

export async function rejeitar(
  canal: amqp.Channel,
  m: amqp.ConsumeMessage,
  motivo: string,
  ids: { correlationId?: string; messageId?: string; type?: string } = {},
): Promise<void> {
  const k = chave(m);
  const doBroker = Number(m.properties.headers?.['x-delivery-count'] ?? 0) || 0;
  const n = Math.max((contagem.get(k) ?? 0) + 1, doBroker + 1);
  contagem.delete(k);
  const campos = { messageId: m.properties.messageId, ...ids };
  if (n >= LIMITE) {
    log(`${motivo}; limite atingido, nack sem requeue (DLQ)`, campos, { tentativa: `${n}/${LIMITE}` });
    nack(canal, m, false);
    return;
  }
  contagem.set(k, n);
  if (contagem.size > MAX_CHAVES) contagem.delete(contagem.keys().next().value as string);
  log(`${motivo}; nack com requeue`, campos, { tentativa: `${n}/${LIMITE}` });
  await esperar(200 * n); // evita um laço quente de reentregas
  nack(canal, m, true);
}

function nack(canal: amqp.Channel, m: amqp.ConsumeMessage, requeue: boolean): void {
  try {
    canal.nack(m, false, requeue);
  } catch {
    // canal já fechado: a mensagem volta para a fila sozinha
  }
}
