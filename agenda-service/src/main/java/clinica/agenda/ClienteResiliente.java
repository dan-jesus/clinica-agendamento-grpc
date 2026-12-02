package clinica.agenda;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Executa chamadas gRPC de leitura com circuit breaker por serviço de destino e, dentro dele,
 * retry apenas de falhas transitórias. Tentativas e mudanças de estado do circuito vão para o log.
 */
@Component
public class ClienteResiliente {

    private static final Logger log = LoggerFactory.getLogger(ClienteResiliente.class);

    private final RetryRegistry retries = RetryRegistry.ofDefaults();
    private final RetryConfig configLeitura;
    private final CircuitBreakerRegistry circuitos;
    private final long segundosAberto;

    public ClienteResiliente(ResilienciaProperties props) {
        ResilienciaProperties.Circuito c = props.circuito();
        segundosAberto = c.tempoAberto().toSeconds();
        configLeitura = RetryConfig.custom()
                .maxAttempts(props.tentativas())
                .intervalFunction(IntervalFunction.ofExponentialBackoff(props.esperaInicial(), props.multiplicador()))
                .retryOnException(ClienteResiliente::transitoria)
                .build();
        retries.getEventPublisher().onEntryAdded(e -> registrarLogs(e.getAddedEntry()));
        circuitos = CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(c.janela())
                .minimumNumberOfCalls(c.minimoChamadas())
                .failureRateThreshold(c.taxaFalha())
                .waitDurationInOpenState(c.tempoAberto())
                .permittedNumberOfCallsInHalfOpenState(c.chamadasMeioAberto())
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                .recordException(ClienteResiliente::transitoria)
                .build());
        circuitos.getEventPublisher().onEntryAdded(e -> registrarLogs(e.getAddedEntry()));
    }

    /** Leitura: repete em UNAVAILABLE e DEADLINE_EXCEEDED; com o circuito aberto, falha na hora com UNAVAILABLE. */
    public <T> T leitura(String destino, String rpc, Supplier<T> chamada) {
        Retry retry = retries.retry(destino + "." + rpc, configLeitura);
        try {
            return circuitos.circuitBreaker(destino).executeSupplier(Retry.decorateSupplier(retry, chamada));
        } catch (CallNotPermittedException e) {
            throw Status.UNAVAILABLE.withDescription("Circuito " + destino + " aberto.").asRuntimeException();
        }
    }

    private static boolean transitoria(Throwable t) {
        if (!(t instanceof StatusRuntimeException e)) {
            return false;
        }
        Status.Code codigo = e.getStatus().getCode();
        return codigo == Status.Code.UNAVAILABLE || codigo == Status.Code.DEADLINE_EXCEEDED;
    }

    private static void registrarLogs(Retry retry) {
        int max = retry.getRetryConfig().getMaxAttempts();
        retry.getEventPublisher()
                .onRetry(e -> log.warn("[RESILIENCIA] {}: tentativa {}/{} falhou ({}); nova tentativa em {} ms",
                        e.getName(), e.getNumberOfRetryAttempts(), max, codigo(e.getLastThrowable()),
                        e.getWaitInterval().toMillis()))
                .onSuccess(e -> log.info("[RESILIENCIA] {}: sucesso na tentativa {}/{}",
                        e.getName(), e.getNumberOfRetryAttempts() + 1, max))
                .onError(e -> log.error("[RESILIENCIA] {}: falhou nas {} tentativas ({})",
                        e.getName(), e.getNumberOfRetryAttempts(), codigo(e.getLastThrowable())));
    }

    private void registrarLogs(CircuitBreaker circuito) {
        circuito.getEventPublisher()
                .onStateTransition(e -> {
                    CircuitBreaker.State para = e.getStateTransition().getToState();
                    String detalhe = switch (para) {
                        case OPEN -> String.format(" (taxa de falha %.0f%%; chamadas recusadas por %d s)",
                                circuito.getMetrics().getFailureRate(), segundosAberto);
                        case HALF_OPEN -> " (liberando chamadas de teste)";
                        case CLOSED -> " (serviço recuperado)";
                        default -> "";
                    };
                    log.warn("[RESILIENCIA] circuito {}: {} -> {}{}", e.getCircuitBreakerName(),
                            estado(e.getStateTransition().getFromState()), estado(para), detalhe);
                })
                .onCallNotPermitted(e -> log.warn("[RESILIENCIA] circuito {} ABERTO: chamada recusada sem contatar o serviço",
                        e.getCircuitBreakerName()));
    }

    private static String estado(CircuitBreaker.State s) {
        return switch (s) {
            case CLOSED -> "FECHADO";
            case OPEN -> "ABERTO";
            case HALF_OPEN -> "MEIO-ABERTO";
            default -> s.name();
        };
    }

    private static String codigo(Throwable t) {
        return t instanceof StatusRuntimeException e ? e.getStatus().getCode().name() : t.getClass().getSimpleName();
    }
}
