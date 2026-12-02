package clinica.agenda;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Deadline e retry da chamada ao paciente-service (PACIENTE_GRPC_DEADLINE, RETRY_*). */
@ConfigurationProperties("app.resiliencia")
public record ResilienciaProperties(Duration deadlinePacientes, int tentativas, Duration esperaInicial,
                                    double multiplicador) {}
