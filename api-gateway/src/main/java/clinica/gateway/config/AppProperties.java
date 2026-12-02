package clinica.gateway.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.List;

/** Propriedades da aplicação (application.properties / variáveis de ambiente). */
public final class AppProperties {

    private AppProperties() {}

    /** Credenciais do único usuário (APP_USERNAME / APP_PASSWORD). */
    @Validated
    @ConfigurationProperties("app.auth")
    public record Auth(@NotBlank String username, @NotBlank String password) {}

    /** Segredo HS256 (mínimo 32 bytes) e validade do token. */
    @Validated
    @ConfigurationProperties("app.jwt")
    public record Jwt(@Size(min = 32) String secret, @Positive long expirationSeconds) {}

    /** Deadline aplicado a toda chamada gRPC (GRPC_DEADLINE). */
    @Validated
    @ConfigurationProperties("app.grpc")
    public record Grpc(@NotNull Duration deadline) {}

    /** Retry e circuit breaker das chamadas gRPC (RETRY_* e CIRCUITO_*). */
    @Validated
    @ConfigurationProperties("app.resiliencia")
    public record Resiliencia(@Positive int tentativas, @NotNull Duration esperaInicial, @Positive double multiplicador,
                              @NotNull @Valid Circuito circuito) {

        public record Circuito(@Positive int janela, @Positive int minimoChamadas, @Positive float taxaFalha,
                               @NotNull Duration tempoAberto, @Positive int chamadasMeioAberto) {}
    }

    /** Endereços do frontend que podem chamar a API pelo navegador (CORS_ALLOWED_ORIGINS). */
    @Validated
    @ConfigurationProperties("app.cors")
    public record Cors(@NotEmpty List<String> allowedOrigins) {}
}
