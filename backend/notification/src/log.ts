import { config } from './config.js';

export interface Ids {
  correlationId?: string | null;
  messageId?: string | null;
  type?: string | null;
}

/** A6: toda linha tem service, replica, correlationId, messageId e type. */
export function log(msg: string, ids: Ids = {}, extras: Record<string, unknown> = {}): void {
  const resto = Object.entries(extras)
    .map(([k, v]) => `${k}=${v}`)
    .join(' ');
  const linha =
    `${new Date().toISOString()} INFO service=${config.servico} replica=${config.replica} ` +
    `correlationId=${ids.correlationId ?? '-'} messageId=${ids.messageId ?? '-'} type=${ids.type ?? '-'} ` +
    `msg="${msg.replace(/\s*[\r\n]+\s*/g, ' ')}"${resto ? ' ' + resto : ''}`; // uma linha por evento
  console.log(linha);
}
