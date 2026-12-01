import { Controller, Get, Headers, HttpException, HttpStatus, Inject, Module, Res } from '@nestjs/common';
import type { Response } from 'express';
import type { DataSource } from 'typeorm';
import { config } from './config.js';
import { BANCO, Consumidor } from './consumidor.js';
import { verificarJwt } from './jwt.js';

export const CHAVE_JWT = 'CHAVE_JWT';

@Controller()
export class NotificacoesController {
  constructor(
    @Inject(BANCO) private readonly ds: DataSource,
    @Inject(CHAVE_JWT) private readonly chaveJwt: string,
    @Inject(Consumidor) private readonly consumidor: Consumidor,
  ) {}

  /** RF-15: o usuário vê só as próprias notificações. */
  @Get('/api/notificacoes')
  async listar(@Headers('authorization') auth?: string) {
    const u = verificarJwt(auth, this.chaveJwt);
    if (u.perfil !== 'USUARIO') throw new HttpException('perfil sem permissão', HttpStatus.FORBIDDEN);
    const linhas = await this.ds.query(
      `select id, agendamento_id as "agendamentoId", tipo, mensagem, criada_em as "criadaEm"
         from notificacao where usuario_id = $1 order by criada_em desc limit 200`,
      [u.id],
    );
    return linhas;
  }

  @Get('/health')
  async health(@Res({ passthrough: true }) res: Response) {
    let db = 'UP';
    try {
      await this.ds.query('select 1');
    } catch {
      db = 'DOWN';
    }
    if (db !== 'UP') res.status(503);
    return {
      status: db,
      db,
      broker: this.consumidor.conectado ? 'UP' : 'DOWN',
      service: config.servico,
      replica: config.replica,
    };
  }
}

export function criarModulo(ds: DataSource, chaveJwt: string) {
  @Module({
    controllers: [NotificacoesController],
    providers: [
      { provide: BANCO, useValue: ds },
      { provide: CHAVE_JWT, useValue: chaveJwt },
      Consumidor,
    ],
  })
  class AppModule {}
  return AppModule;
}
