package clinica.gateway.resiliencia;

import clinica.gateway.config.AppProperties;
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

import java.util.function.Supplier;

/** Executa chamadas gRPC repetindo apenas falhas transitórias, com log de cada tentativa. */
@Component
public class ClienteResiliente {

    private static final Logger log = LoggerFactory.getLogger(ClienteResiliente.class);

    /** Trailer enviado pela agenda quando a falha é do serviço do qual ela depende (pacientes). */
    public static final Metadata.Key<String> FALHA_DEPENDENCIA =
            Metadata.Key.of("falha-dependencia", Metadata.ASCII_STRING_MARSHALLER);

    private final RetryRegistry retries = RetryRegistry.ofDefaults();
    private final RetryConfig configLeitura;
    private final RetryConfig configEscrita;

    public ClienteResiliente(AppProperties.Resiliencia props) {
        configLeitura = configRetry(props, true);
        configEscrita = configRetry(props, false);
        retries.getEventPublisher().onEntryAdded(e -> registrarLogs(e.getAddedEntry()));
    }

    /** Leitura: repete em UNAVAILABLE e DEADLINE_EXCEEDED. */
    public <T> T leitura(String destino, String rpc, Supplier<T> chamada) {
        return retries.retry(destino + "." + rpc, configLeitura).executeSupplier(chamada);
    }

    /** Escrita: repete só em UNAVAILABLE (a requisição não chegou a ser processada). */
    public <T> T escrita(String destino, String rpc, Supplier<T> chamada) {
        return retries.retry(destino + "." + rpc, configEscrita).executeSupplier(chamada);
    }

    public static boolean falhaDeDependencia(StatusRuntimeException e) {
        return e.getTrailers() != null && e.getTrailers().containsKey(FALHA_DEPENDENCIA);
    }

    private static RetryConfig configRetry(AppProperties.Resiliencia props, boolean leitura) {
        return RetryConfig.custom()
                .maxAttempts(props.tentativas())
                .intervalFunction(IntervalFunction.ofExponentialBackoff(props.esperaInicial(), props.multiplicador()))
                .retryOnException(t -> deveRepetir(t, leitura))
                .build();
    }

    private static boolean deveRepetir(Throwable t, boolean leitura) {
        if (!(t instanceof StatusRuntimeException e) || falhaDeDependencia(e)) {
            return false;
        }
        Status.Code codigo = e.getStatus().getCode();
        return codigo == Status.Code.UNAVAILABLE || (leitura && codigo == Status.Code.DEADLINE_EXCEEDED);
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

    private static String codigo(Throwable t) {
        return t instanceof StatusRuntimeException e ? e.getStatus().getCode().name() : t.getClass().getSimpleName();
    }
}
