-- PRD v5 (D-11): o pagamento é interno ao Parking. O Payment e as filas de pagamento saíram.

create table cobranca (
    id              uuid primary key,             -- também é a chave de idempotência no banco (RN-15)
    agendamento_id  uuid not null unique references agendamento(id),
    valor           numeric(10, 2) not null,
    status          text not null check (status in ('PENDENTE', 'ENVIADA_AO_BANCO', 'APROVADA', 'RECUSADA',
                        'ESTORNO_PENDENTE', 'ESTORNADA')),
    valor_estorno   numeric(10, 2),
    motivo_estorno  text,
    enviada_em      timestamptz,                  -- quando o worker entregou ao banco (recuperação)
    criada_em       timestamptz not null default now(),
    atualizada_em   timestamptz not null default now()
);
create index ix_cobranca_fila on cobranca(atualizada_em) where status in ('PENDENTE', 'ENVIADA_AO_BANCO', 'ESTORNO_PENDENTE');

-- Banco simulado: uma linha por chamada, pela chave de idempotência
create table transacao_banco (
    chave      uuid primary key,
    tipo       text not null check (tipo in ('COBRANCA', 'ESTORNO')),
    valor      numeric(10, 2) not null,
    aprovada   boolean not null,
    criada_em  timestamptz not null default now()
);

-- O Parking não consome mais filas
drop table mensagem_processada;
