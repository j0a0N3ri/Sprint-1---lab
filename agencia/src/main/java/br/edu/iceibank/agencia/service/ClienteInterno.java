package br.edu.iceibank.agencia.service;

import br.edu.iceibank.agencia.config.AgenciaConfig;
import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Monta as chamadas internas com o mesmo token, evitando esquece-lo em alguma rota. */
@Component
public class ClienteInterno {
    private final String token;

    public ClienteInterno(@Value("${iceibank.token-interno}") String token) {
        this.token = token;
    }

    public HttpRequest.Builder requisicao(int destino, String rota) {
        return HttpRequest.newBuilder(URI.create(AgenciaConfig.AGENCIAS.get(destino).url() + rota))
            .header("x-token-interno", token)
            .timeout(Duration.ofSeconds(1));
    }
}
