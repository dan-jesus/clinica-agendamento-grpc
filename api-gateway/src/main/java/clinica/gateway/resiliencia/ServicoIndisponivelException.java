package clinica.gateway.resiliencia;

/** Serviço de destino fora do ar (retries esgotados ou circuito aberto); vira HTTP 503. */
public class ServicoIndisponivelException extends RuntimeException {

    public ServicoIndisponivelException(String servico) {
        super(servico + " temporariamente indisponível. Tente novamente em instantes.");
    }
}
