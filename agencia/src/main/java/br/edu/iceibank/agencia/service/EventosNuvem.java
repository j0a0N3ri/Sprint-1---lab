package br.edu.iceibank.agencia.service;

import br.edu.iceibank.agencia.model.Coordenacao;
import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.retry.RetryPolicy;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.PublishRequest;
import tools.jackson.databind.json.JsonMapper;

/** Melhor esforco: a rede da nuvem nunca bloqueia a resposta do 2PC. */
@Service
public class EventosNuvem {
    private final int id;
    private final RelogioVetorial relogio;
    private final RegistroEventos registro;
    private final String topico;
    private final SnsClient cliente;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(100), tarefa -> {
            Thread thread = new Thread(tarefa, "iceibank-sns");
            thread.setDaemon(true);
            return thread;
        });

    @Autowired
    public EventosNuvem(@Value("${agencia.id}") int id, RelogioVetorial relogio, RegistroEventos registro,
                       @Value("${SNS_TOPIC_ARN:}") String topico,
                       @Value("${AWS_ENDPOINT_URL:}") String endpoint,
                       @Value("${AWS_REGION:us-east-1}") String regiao) {
        this(id, relogio, registro, topico, criarCliente(topico, endpoint, regiao));
    }

    EventosNuvem(int id, RelogioVetorial relogio, RegistroEventos registro, String topico, SnsClient cliente) {
        this.id = id;
        this.relogio = relogio;
        this.registro = registro;
        this.topico = topico;
        this.cliente = cliente;
    }

    private static SnsClient criarCliente(String topico, String endpoint, String regiao) {
        if (topico.isBlank()) return null;
        if (endpoint.isBlank()) throw new IllegalArgumentException("Defina AWS_ENDPOINT_URL para a nuvem local.");
        return SnsClient.builder().region(Region.of(regiao)).endpointOverride(URI.create(endpoint))
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test")))
            .httpClientBuilder(UrlConnectionHttpClient.builder().connectionTimeout(Duration.ofSeconds(1))
                .socketTimeout(Duration.ofSeconds(2)))
            .overrideConfiguration(ClientOverrideConfiguration.builder().apiCallTimeout(Duration.ofSeconds(2))
                .apiCallAttemptTimeout(Duration.ofSeconds(2)).retryPolicy(RetryPolicy.none()).build()).build();
    }

    public void publicarDecisao(Coordenacao coord) {
        if (cliente == null || topico.isBlank()) return;
        var debito = coord.participantes().stream().filter(p -> "DEBITO".equals(p.operacao().tipo())).findFirst().orElseThrow().operacao();
        var credito = coord.participantes().stream().filter(p -> "CREDITO".equals(p.operacao().tipo())).findFirst().orElseThrow().operacao();
        var evento = Map.of("txId", coord.txId(), "resultado", coord.decisao(), "idOrigem", debito.idConta(),
            "idDestino", credito.idConta(), "valor", debito.valor(), "coordenador", id,
            "decididaEm", Instant.now().toString());
        try {
            worker.execute(() -> {
                try {
                    cliente.publish(PublishRequest.builder().topicArn(topico)
                        .message(JsonMapper.builder().build().writeValueAsString(evento)).build());
                    registro.registrar("NUVEM_EVENTO_PUBLICADO", relogio.eventoLocal(), Map.of("txId", coord.txId()));
                } catch (RuntimeException erro) { registrarFalha(coord.txId(), erro.getClass().getSimpleName()); }
            });
        } catch (RejectedExecutionException erro) { registrarFalha(coord.txId(), "Fila de publicacao indisponivel"); }
    }

    private void registrarFalha(String txId, String motivo) {
        registro.registrar("NUVEM_PUBLICACAO_FALHOU", relogio.eventoLocal(), Map.of("txId", txId, "erro", motivo));
    }

    @PreDestroy
    public void fechar() {
        worker.shutdownNow();
        if (cliente != null) cliente.close();
    }
}
