package clinica.gateway.resiliencia;

import clinica.gateway.config.AppProperties;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.function.Supplier;

/**
 * Executa chamadas gRPC com circuit breaker por serviço de destino e, dentro dele, retry
 * apenas de falhas transitórias. Tentativas e mudanças de estado do circuito vão para o log.
 */
@Component
public class ClienteResiliente {

    private static final Logger log = LoggerFactory.getLogger(ClienteResiliente.class);

    /** Trailer enviado pela agenda quando a falha é do serviço do qual ela depende (pacientes). */
    public static final Metadata.Key<String> FALHA_DEPENDENCIA =
            Metadata.Key.of("falha-dependencia", Metadata.ASCII_STRING_MARSHALLER);

    private static final Map<String, String> NOMES = Map.of(
            "pacientes", "Serviço de pacientes",
            "agenda", "Serviço de agenda");

    private final RetryRegistry retries = RetryRegistry.ofDefaults();
    private final RetryConfig configLeitura;
    private final RetryConfig configEscrita;
    private final CircuitBreakerRegistry circuitos;
    private final long segundosAberto;

    public ClienteResiliente(AppProperties.Resiliencia props) {
        segundosAberto = props.circuito().tempoAberto().toSeconds();
        configLeitura = configRetry(props, true);
        configEscrita = configRetry(props, false);
        retries.getEventPublisher().onEntryAdded(e -> registrarLogs(e.getAddedEntry()));
        circuitos = CircuitBreakerRegistry.of(configCircuito(props.circuito()));
        circuitos.getEventPublisher().onEntryAdded(e -> registrarLogs(e.getAddedEntry()));
    }

    /** Leitura: repete em UNAVAILABLE e DEADLINE_EXCEEDED. */
    public <T> T leitura(String destino, String rpc, Supplier<T> chamada) {
        return executar(destino, rpc, configLeitura, chamada);
    }

    /** Escrita: repete só em UNAVAILABLE (a requisição não chegou a ser processada). */
    public <T> T escrita(String destino, String rpc, Supplier<T> chamada) {
        return executar(destino, rpc, configEscrita, chamada);
    }

    public static boolean falhaDeDependencia(StatusRuntimeException e) {
        return e.getTrailers() != null && e.getTrailers().containsKey(FALHA_DEPENDENCIA);
    }

    private <T> T executar(String destino, String rpc, RetryConfig config, Supplier<T> chamada) {
        Retry retry = retries.retry(destino + "." + rpc, config);
        CircuitBreaker circuito = circuitos.circuitBreaker(destino);
        try {
            return circuito.executeSupplier(Retry.decorateSupplier(retry, chamada));
        } catch (CallNotPermittedException e) {
            throw new ServicoIndisponivelException(NOMES.get(destino));
        } catch (StatusRuntimeException e) {
            if (e.getStatus().getCode() == Status.Code.UNAVAILABLE && !falhaDeDependencia(e)) {
                throw new ServicoIndisponivelException(NOMES.get(destino));
            }
            throw e;
        }
    }

    private static RetryConfig configRetry(AppProperties.Resiliencia props, boolean leitura) {
        return RetryConfig.custom()
                .maxAttempts(props.tentativas())
                .intervalFunction(IntervalFunction.ofExponentialBackoff(props.esperaInicial(), props.multiplicador()))
                .retryOnException(t -> transitoria(t) && (leitura || codigoDe(t) == Status.Code.UNAVAILABLE))
                .build();
    }

    // Só falhas do próprio destino abrem o circuito; erros de negócio contam como sucesso
    // e erros vindos da dependência da agenda são ignorados.
    private static CircuitBreakerConfig configCircuito(AppProperties.Resiliencia.Circuito c) {
        return CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(c.janela())
                .minimumNumberOfCalls(c.minimoChamadas())
                .failureRateThreshold(c.taxaFalha())
                .waitDurationInOpenState(c.tempoAberto())
                .permittedNumberOfCallsInHalfOpenState(c.chamadasMeioAberto())
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                .recordException(ClienteResiliente::transitoria)
                .ignoreException(t -> t instanceof StatusRuntimeException e && falhaDeDependencia(e))
                .build();
    }

    private static boolean transitoria(Throwable t) {
        if (!(t instanceof StatusRuntimeException e) || falhaDeDependencia(e)) {
            return false;
        }
        Status.Code codigo = e.getStatus().getCode();
        return codigo == Status.Code.UNAVAILABLE || codigo == Status.Code.DEADLINE_EXCEEDED;
    }

    private static Status.Code codigoDe(Throwable t) {
        return t instanceof StatusRuntimeException e ? e.getStatus().getCode() : Status.Code.UNKNOWN;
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
