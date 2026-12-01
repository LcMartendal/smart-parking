-- Projeção de acesso (pré-autorização, RN-17) alimentada por agendamento.*
create table agendamento_projetado (
    agendamento_id  uuid primary key,
    usuario_id      uuid not null,
    correlation_id  uuid,
    inicio          timestamptz,
    fim             timestamptz,
    status          text not null check (status in ('PENDENTE', 'CONFIRMADO', 'CANCELADO', 'EXPIRADO')),
    atualizado_em   timestamptz not null default now()
);
create index ix_projetado_inicio on agendamento_projetado(inicio);

create table sessao (
    id              uuid primary key,
    agendamento_id  uuid not null,
    usuario_id      uuid not null,
    status          text not null check (status in ('ABERTA', 'FECHADA')),
    origem          text not null check (origem in ('QR', 'OPERADOR')),
    motivo          text,
    operador_id     uuid,
    entrada_em      timestamptz not null,
    saida_em        timestamptz
);
-- R2 / RN-07: no máximo uma sessão aberta por agendamento
create unique index ux_sessao_aberta on sessao(agendamento_id) where status = 'ABERTA';
create index ix_sessao_entrada on sessao(entrada_em);

create table nota (
    id              uuid primary key,
    sessao_id       uuid not null references sessao(id) on delete cascade,
    agendamento_id  uuid not null,
    usuario_id      uuid not null,
    foto_key        text,
    foto_status     text not null check (foto_status in ('OK', 'PENDENTE_FOTO', 'SEM_FOTO')),
    criada_em       timestamptz not null
);
create index ix_nota_usuario on nota(usuario_id);
create index ix_nota_criada on nota(criada_em);

create table outbox (
    id            bigserial primary key,
    message_id    uuid not null unique,
    routing_key   text not null,
    tipo          text not null,
    envelope      jsonb not null,
    criado_em     timestamptz not null default now(),
    publicado_em  timestamptz
);
create index ix_outbox_pendente on outbox(id) where publicado_em is null;

-- R1: idempotência do consumidor
create table mensagem_processada (
    message_id     uuid primary key,
    tipo           text not null,
    processada_em  timestamptz not null default now()
);
