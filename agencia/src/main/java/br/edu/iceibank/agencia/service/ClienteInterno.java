package br.edu.iceibank.agencia.service;

import br.edu.iceibank.agencia.config.AgenciaConfig;
import br.edu.iceibank.agencia.controller.dto.TransferenciaRequest;
import br.edu.iceibank.agencia.exception.ErroDeNegocio;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** As chamadas de protocolo levam o segredo; consultas bancarias tambem exigem JWT. */
@Component
public class ClienteInterno {
    private final String token;
    private final ObjectMapper json = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    public record Status(String decisao, int[] vetorEnvio) {}
    public record Resposta(int status, JsonNode corpo) {}

    public ClienteInterno(@Value("${iceibank.token-interno}") String token) { this.token = token; }

    public Status consultarStatus(int coordenador, String txId) throws IOException, InterruptedException {
        String id = URLEncoder.encode(txId, StandardCharsets.UTF_8).replace("+", "%20");
        var resposta = enviar(requisicao(coordenador, "/2pc/status/" + id)
            .timeout(Duration.ofSeconds(2)).GET().build());
        exigirOk(resposta);
        var dados = resposta.corpo();
        var decisao = dados.get("decisao");
        int[] vetor = dados.hasNonNull("vetorEnvio") ? json.treeToValue(dados.get("vetorEnvio"), int[].class) : null;
        return new Status(decisao == null || decisao.isNull() ? null : decisao.asString(), vetor);
    }

    public ParticipanteService.Voto preparar(int destino, ParticipanteService.Preparar pedido)
            throws IOException, InterruptedException {
        var r = postar(destino, "/2pc/preparar", pedido, 2);
        exigirOk(r);
        return json.treeToValue(r.corpo(), ParticipanteService.Voto.class);
    }

    public ParticipanteService.Confirmacao decidir(int destino, ParticipanteService.Decidir pedido)
            throws IOException, InterruptedException {
        var r = postar(destino, "/2pc/decidir", pedido, 2);
        exigirOk(r);
        return json.treeToValue(r.corpo(), ParticipanteService.Confirmacao.class);
    }

    public Resposta coordenar(int destino, TransferenciaRequest pedido) throws IOException, InterruptedException {
        return postar(destino, "/2pc/coordenar", pedido, 15);
    }

    public void verificarDono(int conta, String jwt) throws IOException, InterruptedException {
        var req = requisicao(AgenciaConfig.agenciaResponsavel(conta), "/contas/" + conta)
            .header("Authorization", jwt).timeout(Duration.ofSeconds(2)).GET().build();
        var r = enviar(req);
        if (r.status() != 200) {
            HttpStatus status = HttpStatus.resolve(r.status());
            String erro = r.corpo().hasNonNull("erro") ? r.corpo().get("erro").asString() : "Nao foi possivel autorizar a conta de origem.";
            throw new ErroDeNegocio(status == null ? HttpStatus.BAD_GATEWAY : status, erro);
        }
    }

    private Resposta postar(int destino, String rota, Object corpo, int segundos) throws IOException, InterruptedException {
        return enviar(requisicao(destino, rota).timeout(Duration.ofSeconds(segundos))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(corpo))).build());
    }

    private Resposta enviar(HttpRequest req) throws IOException, InterruptedException {
        var r = http.send(req, HttpResponse.BodyHandlers.ofString());
        return new Resposta(r.statusCode(), json.readTree(r.body()));
    }

    private void exigirOk(Resposta r) throws IOException {
        if (r.status() != 200) throw new IOException("Agencia respondeu " + r.status());
    }

    public HttpRequest.Builder requisicao(int destino, String rota) {
        return HttpRequest.newBuilder(URI.create(AgenciaConfig.AGENCIAS.get(destino).url() + rota))
            .header("x-token-interno", token).timeout(Duration.ofSeconds(1));
    }
}
