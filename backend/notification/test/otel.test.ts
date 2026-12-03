import { test } from 'node:test';
import * as assert from 'node:assert/strict';
import { propagation, trace, SpanKind } from '@opentelemetry/api';
import { W3CTraceContextPropagator } from '@opentelemetry/core';
import { BasicTracerProvider, InMemorySpanExporter, SimpleSpanProcessor } from '@opentelemetry/sdk-trace-base';
import { extrairContexto, iniciarSpanConsumo } from '../src/contexto.js';

const memoria = new InMemorySpanExporter();
const provedor = new BasicTracerProvider();
provedor.addSpanProcessor(new SimpleSpanProcessor(memoria));
trace.setGlobalTracerProvider(provedor);
propagation.setGlobalPropagator(new W3CTraceContextPropagator());

test('o consumo continua o trace que chegou no header traceparent', () => {
  const traceId = '4bf92f3577b34da6a3ce929d0e0e4736';
  const paiId = '00f067aa0ba902b7';
  const span = iniciarSpanConsumo('consumir AgendamentoConfirmado', extrairContexto({ traceparent: `00-${traceId}-${paiId}-01` }));
  span.end();
  const [s] = memoria.getFinishedSpans().slice(-1);
  assert.equal(s.spanContext().traceId, traceId, 'mesmo trace_id do produtor');
  assert.equal(s.parentSpanId, paiId, 'filho do span que publicou');
  assert.equal(s.kind, SpanKind.CONSUMER);
});

test('sem header traceparent, o consumo começa um trace novo', () => {
  memoria.reset();
  const span = iniciarSpanConsumo('consumir EntradaRegistrada', extrairContexto({}));
  span.end();
  const [s] = memoria.getFinishedSpans();
  assert.equal(s.parentSpanId, undefined, 'sem pai: raiz de um trace novo');
  assert.match(s.spanContext().traceId, /^[0-9a-f]{32}$/);
});
