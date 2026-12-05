package br.edu.iceibank.agencia.service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.function.IntConsumer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Derruba o processo uma vez por ponto; o marcador fica no mesmo volume dos dados. */
@Component
public class Falhas {
    private final int idAgencia;
    private final Path pasta;
    private final String selecionado;
    private final IntConsumer encerrar;

    @Autowired
    public Falhas(@Value("${agencia.id}") int idAgencia,
                  @Value("${iceibank.data-dir}") String pasta,
                  @Value("${FALHA_2PC:}") String selecionado) {
        this(idAgencia, Path.of(pasta), selecionado, System::exit);
    }

    Falhas(int idAgencia, Path pasta, String selecionado, IntConsumer encerrar) {
        this.idAgencia = idAgencia;
        this.pasta = pasta;
        this.selecionado = selecionado;
        this.encerrar = encerrar;
    }

    public synchronized void falhar(String ponto) {
        if (!ponto.equals(selecionado)) return;
        Path marcador = pasta.resolve("falha-" + idAgencia + "-" + ponto + ".consumida");
        try (FileChannel arquivo = FileChannel.open(marcador, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            ByteBuffer bytes = ByteBuffer.wrap(Instant.now().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            while (bytes.hasRemaining()) arquivo.write(bytes);
            arquivo.force(true);
        } catch (FileAlreadyExistsException e) {
            return;
        } catch (IOException e) {
            throw new UncheckedIOException("Nao foi possivel gravar o marcador da falha", e);
        }
        System.err.println("[FALHA INJETADA] " + ponto + ": derrubando a agencia " + idAgencia);
        encerrar.accept(1);
    }
}
