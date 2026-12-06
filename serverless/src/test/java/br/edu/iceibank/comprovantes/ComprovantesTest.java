package br.edu.iceibank.comprovantes;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ComprovantesTest {
    private final S3Client s3 = mock(S3Client.class);
    private final DynamoDbClient dynamo = mock(DynamoDbClient.class);
    private final Map<String, String> objetos = new ConcurrentHashMap<>();
    private final Map<String, Map<String, AttributeValue>> itens = new ConcurrentHashMap<>();
    private final AtomicBoolean falharDynamo = new AtomicBoolean();
    private Comprovantes repositorio;
    private GerarComprovante gerar;
    private ConsultarComprovante consultar;

    @BeforeEach
    void preparar() {
        when(s3.putObject(any(PutObjectRequest.class), any(RequestBody.class))).thenAnswer(c -> {
            var req = c.getArgument(0, PutObjectRequest.class);
            assertEquals("*", req.ifNoneMatch());
            String corpo;
            try (var stream = c.getArgument(1, RequestBody.class).contentStreamProvider().newStream()) {
                corpo = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            }
            if (objetos.putIfAbsent(req.key(), corpo) != null) throw S3Exception.builder().statusCode(412).build();
            return PutObjectResponse.builder().build();
        });
        when(s3.getObjectAsBytes(any(GetObjectRequest.class))).thenAnswer(c -> {
            String corpo = objetos.get(c.getArgument(0, GetObjectRequest.class).key());
            if (corpo == null) throw NoSuchKeyException.builder().statusCode(404).build();
            return ResponseBytes.fromByteArray(GetObjectResponse.builder().build(), corpo.getBytes(StandardCharsets.UTF_8));
        });
        when(dynamo.putItem(any(PutItemRequest.class))).thenAnswer(c -> {
            var req = c.getArgument(0, PutItemRequest.class);
            assertEquals("attribute_not_exists(txId)", req.conditionExpression());
            if (falharDynamo.getAndSet(false)) throw new IllegalStateException("Dynamo indisponivel");
            if (itens.putIfAbsent(req.item().get("txId").s(), req.item()) != null) throw ConditionalCheckFailedException.builder().build();
            return PutItemResponse.builder().build();
        });
        when(dynamo.getItem(any(GetItemRequest.class))).thenAnswer(c -> {
            var req = c.getArgument(0, GetItemRequest.class);
            assertTrue(req.consistentRead());
            return GetItemResponse.builder().item(itens.getOrDefault(req.key().get("txId").s(), Map.of())).build();
        });
        repositorio = new Comprovantes(s3, dynamo, "bucket", "tabela");
        gerar = new GerarComprovante(repositorio); consultar = new ConsultarComprovante(repositorio);
    }

    private String evento() { return "{\"txId\":\"tx-1\",\"resultado\":\"COMMIT\",\"idOrigem\":0,\"idDestino\":1,\"valor\":100,\"coordenador\":2,\"decididaEm\":\"2026-12-06T12:00:00Z\"}"; }
    private Map<String, String> registro(String id, String corpo) { return Map.of("messageId", id, "body", corpo); }
    private Map<String, Object> lote(Map<String, String>... registros) { return Map.of("Records", List.of(registros)); }
    private void sucesso(Map<String, Object> resultado) { assertEquals(List.of(), resultado.get("batchItemFailures")); }
    private Map<String, Object> consultar(String tx) { return consultar.handleRequest(Map.of("pathParameters", Map.of("txId", tx)), null); }

    @Test void repeticaoPreservaPrimeiroComprovanteEIndice() {
        sucesso(gerar.handleRequest(lote(registro("um", evento())), null));
        String original = objetos.get("comprovantes/tx-1.json");
        sucesso(gerar.handleRequest(lote(registro("dois", evento())), null));
        assertEquals(original, objetos.get("comprovantes/tx-1.json"));
        assertEquals(1, itens.size());
        assertEquals(JsonParser.parseString(original).getAsJsonObject().get("emitidoEm").getAsString(), itens.get("tx-1").get("emitidoEm").s());
    }

    @Test void loteParcialAceitaEnvelopeSNSERetornaSomenteFalha() {
        var envelope = new JsonObject(); envelope.addProperty("Message", evento());
        var resultado = gerar.handleRequest(lote(registro("valida", envelope.toString()), registro("ruim", "json quebrado")), null);
        assertEquals(List.of(Map.of("itemIdentifier", "ruim")), resultado.get("batchItemFailures"));
        assertEquals(1, itens.size());
    }

    @Test void falhaDoIndicePodeSerRetomadaSemAlterarS3() {
        falharDynamo.set(true);
        var resultado = gerar.handleRequest(lote(registro("repetir", evento())), null);
        assertEquals(List.of(Map.of("itemIdentifier", "repetir")), resultado.get("batchItemFailures"));
        String original = objetos.get("comprovantes/tx-1.json"); assertTrue(itens.isEmpty());
        sucesso(gerar.handleRequest(lote(registro("repetir", evento())), null));
        assertEquals(original, objetos.get("comprovantes/tx-1.json")); assertEquals(1, itens.size());
    }

    @Test void mesmoTxIdComOutroValorNaoSobrescreve() {
        sucesso(gerar.handleRequest(lote(registro("um", evento())), null));
        String original = objetos.get("comprovantes/tx-1.json");
        var resultado = gerar.handleRequest(lote(registro("conflito", evento().replace("100", "101"))), null);
        assertEquals(List.of(Map.of("itemIdentifier", "conflito")), resultado.get("batchItemFailures"));
        assertEquals(original, objetos.get("comprovantes/tx-1.json")); assertEquals("100", itens.get("tx-1").get("valor").n());
    }

    @Test void reentregasConcorrentesMantemUmaUnicaCopia() throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> gerar.handleRequest(lote(registro("a", evento())), null));
            var b = pool.submit(() -> gerar.handleRequest(lote(registro("b", evento())), null));
            sucesso(a.get()); sucesso(b.get());
        }
        assertEquals(1, objetos.size()); assertEquals(1, itens.size());
    }

    @Test void consultaDistingue200404E400() {
        sucesso(gerar.handleRequest(lote(registro("um", evento())), null));
        var ok = consultar("tx-1"); assertEquals(200, ok.get("statusCode"));
        assertEquals("COMMIT", JsonParser.parseString((String) ok.get("body")).getAsJsonObject().get("resultado").getAsString());
        assertEquals(404, consultar("inexistente").get("statusCode"));
        assertEquals(400, consultar("../invalida").get("statusCode"));
    }

    @Test void indiceSemObjetoRetorna503SemFingir404() {
        sucesso(gerar.handleRequest(lote(registro("um", evento())), null));
        objetos.clear(); assertEquals(503, consultar("tx-1").get("statusCode"));
    }
}
