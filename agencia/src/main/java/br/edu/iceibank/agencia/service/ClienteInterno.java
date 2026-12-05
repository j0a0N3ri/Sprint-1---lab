package br.edu.iceibank.agencia.service;

import br.edu.iceibank.agencia.config.AgenciaConfig;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.ObjectMapper;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Monta as chamadas internas com o mesmo token, evitando esquece-lo em alguma rota. */
@Component
public class ClienteInterno {
    private final String token;
    private final ObjectMapper json = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    public record Status(String decisao, int[] vetorEnvio) {}

    public ClienteInterno(@Value("${iceibank.token-interno}") String token) {
        this.token = token;
    }

    public Status consultarStatus(int coordenador, String txId) throws IOException, InterruptedException {
        String id = URLEncoder.encode(txId, StandardCharsets.UTF_8).replace("+", "%20");
        HttpRequest req = requisicao(coordenador, "/2pc/status/" + id)
            .timeout(Duration.ofSeconds(2)).GET().build();
        var resposta = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resposta.statusCode() != 200) throw new IOException("Coordenador respondeu " + resposta.statusCode());
        var dados = json.readTree(resposta.body());
        var decisao = dados.get("decisao");
        int[] vetor = dados.hasNonNull("vetorEnvio")
            ? json.treeToValue(dados.get("vetorEnvio"), int[].class) : null;
        return new Status(decisao == null || decisao.isNull() ? null : decisao.asString(), vetor);
    }

    public HttpRequest.Builder requisicao(int destino, String rota) {
        return HttpRequest.newBuilder(URI.create(AgenciaConfig.AGENCIAS.get(destino).url() + rota))
            .header("x-token-interno", token)
            .timeout(Duration.ofSeconds(1));
    }
}
