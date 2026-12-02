package clinica.agenda;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Deadline, retry e circuit breaker da chamada ao paciente-service (PACIENTE_GRPC_DEADLINE, RETRY_*, CIRCUITO_*). */
@ConfigurationProperties("app.resiliencia")
public record ResilienciaProperties(Duration deadlinePacientes, int tentativas, Duration esperaInicial,
                                    double multiplicador, Circuito circuito) {

    public record Circuito(int janela, int minimoChamadas, float taxaFalha, Duration tempoAberto,
                           int chamadasMeioAberto) {}
}
