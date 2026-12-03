package br.furb.estacionamento.parking.infra;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.Context;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class TracingFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        Span span = Trace.tracer().spanBuilder(req.getMethod() + " " + req.getRequestURI())
                .setParent(Trace.contexto(req.getHeader("traceparent")))
                .setSpanKind(SpanKind.SERVER)
                .startSpan();
        res.setHeader("X-Trace-Id", span.getSpanContext().getTraceId());
        try (Scope s = span.storeInContext(Context.current()).makeCurrent()) {
            chain.doFilter(req, res);
            span.setAttribute("http.status_code", res.getStatus());
        } finally {
            span.end();
        }
    }
}
