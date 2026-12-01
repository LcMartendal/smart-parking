package br.furb.estacionamento.control.infra;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class Telemetria {

    @Bean
    OpenTelemetry openTelemetry(@Value("${OTEL_EXPORTER_OTLP_ENDPOINT:http://jaeger:4318}") String endpoint,
                                @Value("${OTEL_SERVICE_NAME:parking-control}") String servico) {
        Resource recurso = Resource.getDefault().merge(
                Resource.builder().put(AttributeKey.stringKey("service.name"), servico).build());
        SdkTracerProvider provedor = SdkTracerProvider.builder()
                .setResource(recurso)
                .addSpanProcessor(BatchSpanProcessor.builder(
                        OtlpHttpSpanExporter.builder().setEndpoint(endpoint + "/v1/traces").build()).build())
                .build();
        OpenTelemetry otel = OpenTelemetrySdk.builder()
                .setTracerProvider(provedor)
                .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
                .build();
        Trace.instalar(otel);
        return otel;
    }
}
