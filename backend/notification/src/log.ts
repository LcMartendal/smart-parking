import { config } from './config.js';

export interface Ids {
  correlationId?: string | null;
  messageId?: string | null;
  type?: string | null;
}

export function log(msg: string, ids: Ids = {}, extras: Record<string, unknown> = {}): void {
  const resto = Object.entries(extras)
    .map(([k, v]) => `${k}=${v}`)
    .join(' ');
  const linha =
    `${new Date().toISOString()} INFO service=${config.servico} replica=${config.replica} ` +
    `correlationId=${ids.correlationId ?? '-'} messageId=${ids.messageId ?? '-'} type=${ids.type ?? '-'} ` +
    `msg="${msg.replace(/\s*[\r\n]+\s*/g, ' ')}"${resto ? ' ' + resto : ''}`;
  console.log(linha);
}
