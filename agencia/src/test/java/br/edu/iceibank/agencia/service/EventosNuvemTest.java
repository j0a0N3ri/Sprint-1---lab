package br.edu.iceibank.agencia.service;

import br.edu.iceibank.agencia.model.Coordenacao;
import br.edu.iceibank.agencia.model.Coordenacao.Alvo;
import br.edu.iceibank.agencia.model.Participacao.Operacao;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.PublishRequest;
import software.amazon.awssdk.services.sns.model.PublishResponse;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class EventosNuvemTest {
    @TempDir Path pasta;

    @Test
    void topicoVazioNaoPublica() {
        SnsClient sns = mock(SnsClient.class);
        var eventos = new EventosNuvem(2, new RelogioVetorial(2, 3), new RegistroEventos("agencia-2", pasta), "", sns);
        try { eventos.publicarDecisao(decisao()); verifyNoInteractions(sns); }
        finally { eventos.fechar(); }
    }

    @Test
    void redeBloqueadaNaoBloqueiaChamadorEEfeitoVaiParaOFila() throws Exception {
        SnsClient sns = mock(SnsClient.class);
        var entrou = new CountDownLatch(1); var liberar = new CountDownLatch(1);
        when(sns.publish(any(PublishRequest.class))).thenAnswer(chamada -> {
            entrou.countDown();
            assertTrue(liberar.await(3, TimeUnit.SECONDS));
            var pedido = chamada.getArgument(0, PublishRequest.class);
            var ev = JsonMapper.builder().build().readTree(pedido.message());
            assertEquals("COMMIT", ev.get("resultado").asString());
            assertEquals("tx-1", ev.get("txId").asString());
            assertEquals(100, ev.get("valor").asInt());
            assertEquals(2, ev.get("coordenador").asInt());
            return PublishResponse.builder().messageId("publicado").build();
        });
        var eventos = new EventosNuvem(2, new RelogioVetorial(2, 3), new RegistroEventos("agencia-2", pasta), "arn:teste", sns);
        try {
            assertTimeoutPreemptively(Duration.ofMillis(500), () -> eventos.publicarDecisao(decisao()));
            assertTrue(entrou.await(2, TimeUnit.SECONDS));
            liberar.countDown();
            esperarEvento("NUVEM_EVENTO_PUBLICADO");
        } finally { liberar.countDown(); eventos.fechar(); }
    }

    @Test
    void falhaNaNuvemERegistradaSemExcecaoNoChamador() throws Exception {
        SnsClient sns = mock(SnsClient.class);
        when(sns.publish(any(PublishRequest.class))).thenThrow(new IllegalStateException("Nuvem fora do ar"));
        var eventos = new EventosNuvem(2, new RelogioVetorial(2, 3), new RegistroEventos("agencia-2", pasta), "arn:teste", sns);
        try { eventos.publicarDecisao(decisao()); esperarEvento("NUVEM_PUBLICACAO_FALHOU"); }
        finally { eventos.fechar(); }
    }

    private void esperarEvento(String tipo) throws Exception {
        Path log = pasta.resolve("eventos-agencia-2.jsonl");
        long fim = System.nanoTime() + Duration.ofSeconds(3).toNanos();
        while (System.nanoTime() < fim) {
            if (Files.exists(log) && Files.readString(log).contains(tipo)) return;
            Thread.sleep(10);
        }
        fail("Evento nao encontrado: " + tipo);
    }

    private Coordenacao decisao() {
        return new Coordenacao("tx-1", "DECIDIDA", "COMMIT", List.of(
            new Alvo(0, new Operacao("DEBITO", 0, new BigDecimal("100")), "SIM", null, false),
            new Alvo(1, new Operacao("CREDITO", 1, new BigDecimal("100")), "SIM", null, false)));
    }
}
