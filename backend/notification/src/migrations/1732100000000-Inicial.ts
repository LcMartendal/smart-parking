import type { MigrationInterface, QueryRunner } from 'typeorm';

export class Inicial1732100000000 implements MigrationInterface {
  name = 'Inicial1732100000000';

  async up(q: QueryRunner): Promise<void> {
    await q.query(`
      create table notificacao (
        id              uuid primary key default gen_random_uuid(),
        usuario_id      uuid not null,
        agendamento_id  uuid,
        tipo            text not null,
        mensagem        text not null,
        message_id      uuid not null,
        replica         text not null,
        criada_em       timestamptz not null default now()
      )`);
    await q.query(`create index ix_notificacao_usuario on notificacao(usuario_id, criada_em desc)`);
    // R1: uma linha por messageId, gravada na mesma transação da notificação
    await q.query(`
      create table mensagem_processada (
        message_id     uuid primary key,
        tipo           text not null,
        processada_em  timestamptz not null default now()
      )`);
  }

  async down(q: QueryRunner): Promise<void> {
    await q.query(`drop table mensagem_processada`);
    await q.query(`drop table notificacao`);
  }
}
