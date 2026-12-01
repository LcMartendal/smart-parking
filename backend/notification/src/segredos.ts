import { GetSecretValueCommand, SecretsManagerClient } from '@aws-sdk/client-secrets-manager';
import { config } from './config.js';
import { log } from './log.js';

const cache = new Map<string, string>();

export const esperar = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));

/** Lê um segredo do Secrets Manager (MiniStack), com retry e backoff até ele responder. */
export async function obterSegredo(nome: string, tentativas = 60): Promise<string> {
  const emCache = cache.get(nome);
  if (emCache) return emCache;
  const cliente = new SecretsManagerClient({ endpoint: config.awsEndpoint, region: config.awsRegiao });
  let espera = 1000;
  for (let i = 1; i <= tentativas; i++) {
    try {
      const r = await cliente.send(new GetSecretValueCommand({ SecretId: nome }));
      if (!r.SecretString) throw new Error('segredo vazio');
      cache.set(nome, r.SecretString);
      return r.SecretString;
    } catch (e) {
      log(`segredo ${nome} indisponível (${(e as Error).name}), tentativa ${i}`);
      await esperar(espera);
      espera = Math.min(espera * 2, 10_000);
    }
  }
  throw new Error(`não foi possível ler o segredo ${nome}`);
}
