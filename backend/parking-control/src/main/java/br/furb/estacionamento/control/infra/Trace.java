package br.furb.estacionamento.control.infra;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.opentelemetry.context.propagation.TextMapPropagator;
import java.util.HashMap;
import java.util.Map;

public final class Trace {

    private static volatile OpenTelemetry otel = OpenTelemetry.noop();

    private static final TextMapGetter<Map<String, String>> GETTER = new TextMapGetter<>() {
        @Override
        public Iterable<String> keys(Map<String, String> carrier) {
            return carrier.keySet();
        }

        @Override
        public String get(Map<String, String> carrier, String key) {
            return carrier == null ? null : carrier.get(key);
        }
    };

    private Trace() {}

    public static void instalar(OpenTelemetry o) {
        otel = o;
    }

    public static Tracer tracer() {
        return otel.getTracer("parking-control");
    }

    private static TextMapPropagator propagador() {
        return otel.getPropagators().getTextMapPropagator();
    }

    public static String traceparentAtual() {
        if (!Span.current().getSpanContext().isValid()) {
            return null;
        }
        Map<String, String> cab = new HashMap<>();
        propagador().inject(Context.current(), cab, (carrier, chave, valor) -> carrier.put(chave, valor));
        return cab.get("traceparent");
    }

    public static Context contexto(String traceparent) {
        if (traceparent == null || traceparent.isBlank()) {
            return Context.root();
        }
        return propagador().extract(Context.root(), Map.of("traceparent", traceparent), GETTER);
    }
}
