package br.edu.iceibank.comprovantes;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;

final class Comprovantes {
    private static final List<String> CAMPOS = List.of("txId", "resultado", "idOrigem", "idDestino", "valor", "coordenador", "decididaEm");
    private static final List<String> NUMEROS = List.of("idOrigem", "idDestino", "valor", "coordenador");
    private final S3Client s3;
    private final DynamoDbClient dynamo;
    private final String bucket;
    private final String tabela;

    Comprovantes(S3Client s3, DynamoDbClient dynamo, String bucket, String tabela) {
        this.s3 = s3; this.dynamo = dynamo; this.bucket = bucket; this.tabela = tabela;
    }

    static boolean idValido(String id) { return id != null && id.matches("[a-zA-Z0-9][a-zA-Z0-9_-]{0,127}"); }

    static JsonObject lerEvento(String corpo) {
        JsonObject ev = JsonParser.parseString(corpo).getAsJsonObject();
        if (ev.has("Message")) ev = JsonParser.parseString(ev.get("Message").getAsString()).getAsJsonObject();
        if (!idValido(ev.get("txId").getAsString()) || !List.of("COMMIT", "ABORT").contains(ev.get("resultado").getAsString()))
            throw new IllegalArgumentException("Evento invalido");
        int origem = inteiro(ev, "idOrigem"), destino = inteiro(ev, "idDestino"), coord = inteiro(ev, "coordenador");
        if (origem < 0 || destino < 0 || origem == destino || coord < 0 || coord > 2 || numero(ev, "valor").signum() <= 0)
            throw new IllegalArgumentException("Operacao invalida");
        Instant.parse(ev.get("decididaEm").getAsString());
        JsonObject resultado = new JsonObject();
        for (String campo : CAMPOS) resultado.add(campo, ev.get(campo));
        return resultado;
    }

    private static BigDecimal numero(JsonObject ev, String campo) {
        if (!ev.getAsJsonPrimitive(campo).isNumber()) throw new IllegalArgumentException("Numero esperado");
        return ev.get(campo).getAsBigDecimal();
    }
    private static int inteiro(JsonObject ev, String campo) { return numero(ev, campo).intValueExact(); }

    private static void conferir(JsonObject recebido, JsonObject salvo) {
        for (String campo : CAMPOS) {
            if (!recebido.get(campo).equals(salvo.get(campo))) throw new IllegalStateException("txId ja utilizado por outro evento");
        }
    }

    void gravar(JsonObject ev) {
        String txId = ev.get("txId").getAsString(), chave = "comprovantes/" + txId + ".json";
        JsonObject recibo = ev.deepCopy();
        recibo.addProperty("emitidoEm", Instant.now().toString());
        recibo.addProperty("mensagem", ev.get("resultado").getAsString().equals("COMMIT") ? "Transferencia confirmada." : "Transferencia nao realizada.");
        try {
            s3.putObject(PutObjectRequest.builder().bucket(bucket).key(chave).contentType("application/json").ifNoneMatch("*").build(), RequestBody.fromString(recibo.toString()));
        } catch (S3Exception erro) {
            if (erro.statusCode() != 412) throw erro;
            recibo = lerObjeto(chave);
            conferir(ev, recibo);
        }
        var item = new LinkedHashMap<String, AttributeValue>();
        for (var entrada : recibo.entrySet()) item.put(entrada.getKey(), NUMEROS.contains(entrada.getKey())
            ? AttributeValue.fromN(entrada.getValue().getAsBigDecimal().toPlainString()) : AttributeValue.fromS(entrada.getValue().getAsString()));
        item.put("chaveS3", AttributeValue.fromS(chave));
        try {
            dynamo.putItem(PutItemRequest.builder().tableName(tabela).item(item).conditionExpression("attribute_not_exists(txId)").build());
        } catch (ConditionalCheckFailedException erro) {
            Map<String, AttributeValue> salvo = indice(txId);
            JsonObject anterior = new JsonObject();
            for (String campo : CAMPOS) {
                AttributeValue valor = salvo.get(campo);
                if (valor == null) throw new IllegalStateException("Indice incompleto");
                if (NUMEROS.contains(campo)) anterior.addProperty(campo, new BigDecimal(valor.n()));
                else anterior.addProperty(campo, valor.s());
            }
            conferir(recibo, anterior);
            if (!recibo.get("emitidoEm").getAsString().equals(salvo.get("emitidoEm").s()))
                throw new IllegalStateException("Indice e comprovante divergentes");
        }
    }

    private Map<String, AttributeValue> indice(String txId) {
        return dynamo.getItem(GetItemRequest.builder().tableName(tabela).key(Map.of("txId", AttributeValue.fromS(txId))).consistentRead(true).build()).item();
    }
    private JsonObject lerObjeto(String chave) {
        return JsonParser.parseString(s3.getObjectAsBytes(GetObjectRequest.builder().bucket(bucket).key(chave).build()).asUtf8String()).getAsJsonObject();
    }
    JsonObject consultar(String txId) {
        var item = indice(txId);
        return item.isEmpty() ? null : lerObjeto(item.get("chaveS3").s());
    }
}
