package br.edu.iceibank.comprovantes;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class GerarComprovante implements RequestHandler<Map<String, Object>, Map<String, Object>> {
    private final Comprovantes comprovantes;
    public GerarComprovante() { this(Clientes.criar()); }
    GerarComprovante(Comprovantes comprovantes) { this.comprovantes = comprovantes; }

    @Override
    public Map<String, Object> handleRequest(Map<String, Object> evento, Context contexto) {
        var falhas = new ArrayList<Map<String, String>>();
        for (Object valor : (List<?>) evento.get("Records")) {
            Map<?, ?> registro = (Map<?, ?>) valor;
            try {
                comprovantes.gravar(Comprovantes.lerEvento((String) registro.get("body")));
            } catch (RuntimeException erro) {
                System.err.println("falha ao processar " + registro.get("messageId") + ": " + erro.getClass().getSimpleName());
                falhas.add(Map.of("itemIdentifier", (String) registro.get("messageId")));
            }
        }
        return Map.of("batchItemFailures", falhas);
    }
}
