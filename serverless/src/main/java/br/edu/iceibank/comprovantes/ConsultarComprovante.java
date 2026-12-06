package br.edu.iceibank.comprovantes;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.google.gson.JsonObject;
import java.util.Map;

public class ConsultarComprovante implements RequestHandler<Map<String, Object>, Map<String, Object>> {
    private final Comprovantes comprovantes;
    public ConsultarComprovante() { this(Clientes.criar()); }
    ConsultarComprovante(Comprovantes comprovantes) { this.comprovantes = comprovantes; }

    @Override
    public Map<String, Object> handleRequest(Map<String, Object> evento, Context contexto) {
        Object parametros = evento.get("pathParameters");
        Object valor = parametros instanceof Map<?, ?> mapa ? mapa.get("txId") : null;
        if (!(valor instanceof String txId) || !Comprovantes.idValido(txId)) return erro(400, "Informe um txId valido.");
        try {
            JsonObject recibo = comprovantes.consultar(txId);
            return recibo == null ? erro(404, "Comprovante nao encontrado.") : resposta(200, recibo.toString());
        } catch (RuntimeException erro) {
            System.err.println("falha ao consultar " + txId + ": " + erro.getClass().getSimpleName());
            return erro(503, "Consulta indisponivel no momento.");
        }
    }
    private Map<String, Object> erro(int status, String mensagem) {
        var json = new JsonObject(); json.addProperty("erro", mensagem);
        return resposta(status, json.toString());
    }
    private Map<String, Object> resposta(int status, String corpo) {
        return Map.of("statusCode", status, "headers", Map.of("content-type", "application/json; charset=utf-8"), "body", corpo);
    }
}
