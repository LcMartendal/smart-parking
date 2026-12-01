import { Inject, Injectable, OnApplicationShutdown, OnModuleInit } from '@nestjs/common';
import amqp from 'amqplib';
import type { DataSource } from 'typeorm';
import { config } from './config.js';
import { log } from './log.js';
import { MensagemInvalida, processar, validar } from './processamento.js';
import { esperar } from './segredos.js';
import * as tentativas from './tentativas.js';
import { context, trace } from '@opentelemetry/api';
import { extrairContexto, iniciarSpanConsumo } from './contexto.js';

export const BANCO = 'BANCO';

@Injectable()
export class Consumidor implements OnModuleInit, OnApplicationShutdown {
  conectado = false;
  private conexao?: amqp.ChannelModel;
  private encerrando = false;

  constructor(@Inject(BANCO) private readonly ds: DataSource) {}

  onModuleInit(): void {
    void this.conectarComBackoff();
  }

  async onApplicationShutdown(): Promise<void> {
    this.encerrando = true;
    await this.conexao?.close().catch(() => undefined);
  }

  private async conectarComBackoff(): Promise<void> {
    let espera = 1000;
    while (!this.encerrando) {
      try {
        await this.conectar();
        return;
      } catch (e) {
        this.conectado = false;
        log(`RabbitMQ indisponível (${(e as Error).message}); nova tentativa em ${espera} ms`);
        await esperar(espera);
        espera = Math.min(espera * 2, 30_000);
      }
    }
  }

  private async conectar(): Promise<void> {
    const conexao = await amqp.connect(config.rabbitUrl, {
      clientProperties: { connection_name: `${config.servico}@${config.replica}` },
    });
    conexao.on('error', (e) => log(`erro na conexão com o RabbitMQ: ${e.message}`));
    conexao.on('close', () => {
      this.conectado = false;
      if (this.encerrando) return;
      log('conexão com o RabbitMQ perdida; reconectando com backoff');
      void this.conectarComBackoff();
    });
    try {
      const canal = await conexao.createChannel();
      canal.on('error', (e) => log(`erro no canal: ${e.message}`));
      canal.on('close', () => {

        if (!this.encerrando && this.conectado) void conexao.close().catch(() => undefined);
      });
      await canal.prefetch(config.prefetch);
      for (const fila of config.filas) {
        await canal.checkQueue(fila);
        await canal.consume(fila, (m) => void this.receber(canal, m), { noAck: false });
      }
    } catch (e) {
      this.encerrando = true;
      await conexao.close().catch(() => undefined);
      this.encerrando = false;
      throw e;
    }
    this.conexao = conexao;
    this.conectado = true;
    log(`conectado ao RabbitMQ, consumindo ${config.filas.join(', ')} (prefetch=${config.prefetch})`);
  }

  private async receber(canal: amqp.Channel, m: amqp.ConsumeMessage | null): Promise<void> {
    if (!m) return;
    let msg;
    try {
      msg = validar(m.content);
    } catch (e) {
      if (e instanceof MensagemInvalida) {
        await tentativas.rejeitar(canal, m, `mensagem inválida: ${e.message}`);
        return;
      }
      throw e;
    }

    const ctx = extrairContexto(m.properties.headers);
    const span = iniciarSpanConsumo(`consumir ${msg.type}`, ctx);
    try {
      await context.with(trace.setSpan(ctx, span), () => this.processarMensagem(canal, m, msg));
    } finally {
      span.end();
    }
  }

  private async processarMensagem(canal: amqp.Channel, m: amqp.ConsumeMessage, msg: ReturnType<typeof validar>): Promise<void> {
    const ids = { correlationId: msg.correlationId, messageId: msg.messageId, type: msg.type };
    log('recebida', ids, { agendamentoId: msg.payload.agendamentoId });

    for (let espera = 500; ; espera = Math.min(espera * 2, 30_000)) {
      try {
        const nova = await processar(this.ds, msg);
        if (nova) {
          log(`AVISO enviado ao usuário ${msg.payload.usuarioId}`, ids, { agendamentoId: msg.payload.agendamentoId });
        } else {
          log('duplicada, ignorada', ids);
        }
        tentativas.concluir(m);
        canal.ack(m);
        return;
      } catch (e) {
        if (this.encerrando || !this.conectado) return;
        log(`erro transitório, nova tentativa em ${espera} ms (RN-16): ${(e as Error).message}`, ids);
        await esperar(espera);
      }
    }
  }
}
