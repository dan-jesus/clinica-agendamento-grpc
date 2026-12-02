package clinica.paciente;

import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.grpc.server.GlobalServerInterceptor;
import org.springframework.stereotype.Component;

/**
 * Falha simulada para demonstrar a tolerância a falhas: FALHA_TAXA% das chamadas (0 a 100)
 * respondem UNAVAILABLE antes de executar qualquer lógica. Padrão 0 = desligado.
 */
@Component
@GlobalServerInterceptor
public class FalhaSimuladaInterceptor implements ServerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(FalhaSimuladaInterceptor.class);

    private final int taxa;

    public FalhaSimuladaInterceptor(@Value("${app.falha-taxa:0}") int taxa) {
        this.taxa = Math.clamp(taxa, 0, 100);
        if (this.taxa > 0) {
            log.warn("[RESILIENCIA] falha simulada ATIVA: {}% das chamadas vão responder UNAVAILABLE", this.taxa);
        }
    }

    @Override
    public <Q, R> ServerCall.Listener<Q> interceptCall(ServerCall<Q, R> call, Metadata headers,
                                                       ServerCallHandler<Q, R> next) {
        String servico = call.getMethodDescriptor().getServiceName();
        boolean interno = servico != null && servico.startsWith("grpc.");
        if (!interno && taxa > 0 && ThreadLocalRandom.current().nextInt(100) < taxa) {
            log.warn("[RESILIENCIA] falha simulada em {} (FALHA_TAXA={}%): respondendo UNAVAILABLE",
                    call.getMethodDescriptor().getBareMethodName(), taxa);
            call.close(Status.UNAVAILABLE.withDescription("Falha simulada (FALHA_TAXA=" + taxa + "%)."), new Metadata());
            return new ServerCall.Listener<>() {};
        }
        return next.startCall(call, headers);
    }
}
