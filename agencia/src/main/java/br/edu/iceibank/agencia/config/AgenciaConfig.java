package br.edu.iceibank.agencia.config;

import java.util.List;
import java.util.stream.IntStream;

public class AgenciaConfig {
    public record Agencia(int id, String url) {}
    public static final int OFFSET = 0;
    public static final int NUMERO_AGENCIAS = 3;
    public static final int PORTA_BASE = Integer.parseInt(System.getenv().getOrDefault("PORTA_BASE", String.valueOf(4000 + OFFSET)));
    private static final String[] HOSTS = System.getenv()
        .getOrDefault("AGENCIAS_HOSTS", "localhost,localhost,localhost").split(",");

    public static final List<Agencia> AGENCIAS = configurarAgencias();

    private static List<Agencia> configurarAgencias() {
        if (HOSTS.length != NUMERO_AGENCIAS) {
            throw new IllegalArgumentException("AGENCIAS_HOSTS precisa informar os tres hosts.");
        }
        return IntStream.range(0, NUMERO_AGENCIAS)
            .mapToObj(id -> new Agencia(id, System.getenv().getOrDefault("AGENCIA_URL_" + id,
                "http://" + HOSTS[id].trim() + ":" + (PORTA_BASE + id))))
            .toList();
    }

    public static int agenciaResponsavel(int idConta) { return idConta % NUMERO_AGENCIAS; }
}
