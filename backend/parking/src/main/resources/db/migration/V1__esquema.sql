create table usuario (
    id          uuid primary key,
    nome        text not null,
    email       text not null unique,
    senha_hash  text not null,
    perfil      text not null check (perfil in ('USUARIO', 'OPERADOR', 'ADMIN')),
    criado_em   timestamptz not null default now()
);

-- R2: a capacidade é garantida pelo UPDATE condicional e pelo check
create table janela (
    inicio      timestamptz primary key,
    capacidade  int not null,
    ocupadas    int not null default 0,
    constraint janela_capacidade check (ocupadas >= 0 and ocupadas <= capacidade)
);

create table agendamento (
    id                    uuid primary key,
    usuario_id            uuid not null references usuario(id),
    correlation_id        uuid not null,
    inicio                timestamptz not null references janela(inicio),
    fim                   timestamptz not null,
    status                text not null check (status in ('AGUARDANDO_PAGAMENTO', 'CONFIRMADO',
                              'CANCELAMENTO_SOLICITADO', 'CANCELADO', 'EXPIRADO')),
    valor                 numeric(10, 2) not null,
    criado_em             timestamptz not null default now(),
    expira_em             timestamptz not null,
    confirmado_em         timestamptz,
    cancelado_em          timestamptz,
    motivo                text,
    percentual_reembolso  numeric(4, 3),
    pagamento_id          uuid,
    versao                int not null default 0   -- controle otimista
);
create index ix_agendamento_usuario on agendamento(usuario_id);
create index ix_agendamento_inicio on agendamento(inicio);
create index ix_agendamento_pendente on agendamento(expira_em) where status = 'AGUARDANDO_PAGAMENTO';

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
