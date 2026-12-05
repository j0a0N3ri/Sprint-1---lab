package br.edu.iceibank.agencia.service;

import br.edu.iceibank.agencia.model.Conta;
import br.edu.iceibank.agencia.model.Coordenacao;
import br.edu.iceibank.agencia.model.Participacao;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Contas e promessas do 2PC sao salvas juntas, no mesmo arquivo da agencia. */
public class EstadoDuravel {
    private final Path caminho;
    private final ObjectMapper json = JsonMapper.builder().build();
    final Map<Integer, Conta> contas = new LinkedHashMap<>();
    final Map<String, Coordenacao> coordenacoes = new LinkedHashMap<>();
    final Map<String, Participacao> participacoes = new LinkedHashMap<>();
    // Lembra ABORT mesmo se a decisao chegar antes do pedido de preparar.
    final Map<String, String> decisoesParticipante = new LinkedHashMap<>();

    public record Dados(Map<Integer, Conta> contas,
                        Map<String, Coordenacao> coordenacoes,
                        Map<String, Participacao> participacoes,
                        Map<String, String> decisoesParticipante) {}

    public EstadoDuravel(int idAgencia, Path pasta) {
        caminho = pasta.resolve("estado-agencia-" + idAgencia + ".json");
        try {
            Files.createDirectories(pasta);
            if (Files.exists(caminho)) restaurar(Files.readAllBytes(caminho));
        } catch (IOException e) {
            throw new UncheckedIOException("Nao foi possivel carregar o estado da agencia", e);
        }
        // JSON invalido impede a subida. Comecar vazio esconderia a perda de dinheiro.
    }

    public synchronized Dados consultar() {
        return json.readValue(serializar(), Dados.class);
    }

    public synchronized void alterar(Runnable mudanca) {
        byte[] anterior = serializar();
        try {
            mudanca.run();
            salvar();
        } catch (RuntimeException e) {
            // Uma escrita recusada nao pode deixar saldo alterado apenas na memoria.
            restaurar(anterior);
            throw e;
        }
    }

    private byte[] serializar() {
        return json.writeValueAsBytes(new Dados(contas, coordenacoes, participacoes, decisoesParticipante));
    }

    private void restaurar(byte[] bytes) {
        Dados dados = json.readValue(bytes, Dados.class);
        if (dados.contas() == null || dados.coordenacoes() == null || dados.participacoes() == null) {
            throw new IllegalStateException("Arquivo de estado incompleto: " + caminho);
        }
        contas.clear(); contas.putAll(dados.contas());
        coordenacoes.clear(); coordenacoes.putAll(dados.coordenacoes());
        participacoes.clear(); participacoes.putAll(dados.participacoes());
        decisoesParticipante.clear();
        // Arquivos da Parte A ainda nao tinham este campo.
        if (dados.decisoesParticipante() != null) decisoesParticipante.putAll(dados.decisoesParticipante());
    }

    private void salvar() {
        Path temporario = caminho.resolveSibling(caminho.getFileName() + ".tmp");
        try {
            byte[] bytes = serializar();
            try (FileChannel arquivo = FileChannel.open(temporario,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) arquivo.write(buffer);
                arquivo.force(true);
            }
            // Nao ha fallback para copia: a troca precisa ser atomica no volume escolhido.
            Files.move(temporario, caminho, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new UncheckedIOException("Nao foi possivel persistir o estado da agencia", e);
        }
    }
}
