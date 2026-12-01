import { context, propagation, ROOT_CONTEXT, trace, type Context, type Span, SpanKind } from '@opentelemetry/api';

export function extrairContexto(cabecalhos: Record<string, unknown> | undefined): Context {
  return propagation.extract(ROOT_CONTEXT, cabecalhos ?? {});
}

export function iniciarSpanConsumo(nome: string, ctx: Context): Span {
  return trace.getTracer('notification').startSpan(nome, { kind: SpanKind.CONSUMER }, ctx);
}

export { context, trace };
