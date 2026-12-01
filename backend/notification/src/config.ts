import { hostname } from 'node:os';

function env(nome: string, padrao: string): string {
  const v = process.env[nome];
  return v === undefined || v === '' ? padrao : v;
}

export const config = {
  servico: 'notification',
  replica: hostname(),
  porta: Number(env('PORT', '3000')),

  awsEndpoint: env('AWS_ENDPOINT_URL', 'http://ministack:4566'),
  awsRegiao: env('AWS_DEFAULT_REGION', 'sa-east-1'),
  segredoJwt: env('SECRET_JWT_KEY', 'estacionamento/jwt-key'),
  segredoDb: env('SECRET_DB_PASSWORD', 'estacionamento/notification-db-password'),

  dbHost: env('DB_HOST', 'notification-db'),
  dbPorta: Number(env('DB_PORT', '5432')),
  dbNome: env('DB_NAME', 'notification'),
  dbUsuario: env('DB_USER', 'notification'),

  rabbitUrl: env('RABBITMQ_URL', 'amqp://guest:guest@rabbitmq:5672'),
  filas: env('FILAS', 'notification.agendamentos,notification.acessos').split(',').map((s) => s.trim()),
  prefetch: Number(env('RABBITMQ_PREFETCH', '10')),
  // A2: espera antes do commit, só para abrir a janela do F2
  atrasoMs: Number(env('NOTIFICATION_ATRASO_MS', '0')),
  contratos: env('CONTRATOS_DIR', '/contracts'),
  fuso: env('FUSO_LOCAL', 'America/Sao_Paulo'),
  retencaoNotificacoesDias: Number(env('RETENCAO_NOTIFICACOES_DIAS', '30')),
  retencaoTecnicaDias: Number(env('RETENCAO_TECNICA_DIAS', '7')),
};
