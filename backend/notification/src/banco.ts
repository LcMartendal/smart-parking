import { DataSource } from 'typeorm';
import { config } from './config.js';
import { log } from './log.js';
import { Inicial1732100000000 } from './migrations/1732100000000-Inicial.js';
import { esperar, obterSegredo } from './segredos.js';

export async function criarBanco(senha?: string): Promise<DataSource> {
  const ds = new DataSource({
    type: 'postgres',
    host: config.dbHost,
    port: config.dbPorta,
    database: config.dbNome,
    username: config.dbUsuario,
    password: senha ?? (await obterSegredo(config.segredoDb)),
    synchronize: false,
    migrations: [Inicial1732100000000],
    migrationsTableName: 'migracoes',

    extra: { max: 20, connectionTimeoutMillis: 2000 },
  });
  let espera = 1000;
  for (;;) {
    try {
      await ds.initialize();
      break;
    } catch (e) {
      log(`banco indisponível (${(e as Error).message}); nova tentativa em ${espera} ms`);
      await esperar(espera);
      espera = Math.min(espera * 2, 10_000);
    }
  }

  const trava = ds.createQueryRunner();
  await trava.connect();
  await trava.query(`select pg_advisory_lock(424242)`);
  try {
    const feitas = await ds.runMigrations({ transaction: 'each' });
    if (feitas.length) log(`migrations aplicadas: ${feitas.map((m) => m.name).join(', ')}`);
  } finally {
    await trava.query(`select pg_advisory_unlock(424242)`);
    await trava.release();
  }
  return ds;
}
