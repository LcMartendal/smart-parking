import 'reflect-metadata';
import { NestFactory } from '@nestjs/core';
import { criarModulo } from './app.js';
import { criarBanco } from './banco.js';
import { config } from './config.js';
import { log } from './log.js';
import { carregarContratos, limpar } from './processamento.js';
import { obterSegredo } from './segredos.js';

async function main() {
  carregarContratos();
  const chaveJwt = await obterSegredo(config.segredoJwt);
  const ds = await criarBanco();
  const app = await NestFactory.create(criarModulo(ds, chaveJwt), { logger: ['error', 'warn'] });
  app.enableShutdownHooks();
  await app.listen(config.porta, '0.0.0.0');
  log(`notification pronto na porta ${config.porta} (atrasoMs=${config.atrasoMs})`);

  // RF-19: limpeza diária. Rodar em mais de uma réplica não causa problema (delete é idempotente).
  const limparAgora = () =>
    limpar(ds)
      .then((r) => log('limpeza diária', {}, r))
      .catch((e) => log(`limpeza diária falhou: ${(e as Error).message}`));
  setTimeout(limparAgora, 60_000);
  setInterval(limparAgora, 24 * 60 * 60 * 1000).unref();
}

main().catch((e) => {
  console.error(e);
  process.exit(1);
});
