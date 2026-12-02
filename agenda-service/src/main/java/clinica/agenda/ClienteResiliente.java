package clinica.agenda;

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

/** Executa chamadas gRPC de leitura repetindo apenas falhas transitórias, com log de cada tentativa. */
@Component
public class ClienteResiliente {

    private static final Logger log = LoggerFactory.getLogger(ClienteResiliente.class);

    private final RetryRegistry retries = RetryRegistry.ofDefaults();
    private final RetryConfig configLeitura;

    public ClienteResiliente(ResilienciaProperties props) {
        configLeitura = RetryConfig.custom()
                .maxAttempts(props.tentativas())
                .intervalFunction(IntervalFunction.ofExponentialBackoff(props.esperaInicial(), props.multiplicador()))
                .retryOnException(ClienteResiliente::transitoria)
                .build();
        retries.getEventPublisher().onEntryAdded(e -> registrarLogs(e.getAddedEntry()));
    }

    /** Leitura: repete em UNAVAILABLE e DEADLINE_EXCEEDED. */
    public <T> T leitura(String destino, String rpc, Supplier<T> chamada) {
        return retries.retry(destino + "." + rpc, configLeitura).executeSupplier(chamada);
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

    private static String codigo(Throwable t) {
        return t instanceof StatusRuntimeException e ? e.getStatus().getCode().name() : t.getClass().getSimpleName();
    }
}
