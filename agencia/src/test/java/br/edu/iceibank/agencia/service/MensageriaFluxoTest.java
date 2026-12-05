package br.edu.iceibank.agencia.service;

import br.edu.iceibank.agencia.config.LimitesConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MensageriaFluxoTest {

    @Test
    void publicadorLegadoMantemMensagemPersistente() {
        var rabbit = org.mockito.Mockito.mock(org.springframework.amqp.rabbit.core.RabbitTemplate.class);
        var json = JsonMapper.builder().build();
        var evento = new EventoCredito(java.util.UUID.randomUUID(), 0, 1,
            new BigDecimal("25"), new int[]{3, 0, 0}, 0);
        new MensageriaService(rabbit, json).publicarCredito(1, evento);
        var captor = org.mockito.ArgumentCaptor.forClass(org.springframework.amqp.core.MessagePostProcessor.class);
        org.mockito.Mockito.verify(rabbit).convertAndSend(
            org.mockito.ArgumentMatchers.eq(br.edu.iceibank.agencia.config.MensageriaConfig.EXCHANGE_EVENTOS),
            org.mockito.ArgumentMatchers.eq("agencia.1.creditar"),
            org.mockito.ArgumentMatchers.eq(json.writeValueAsString(evento)), captor.capture());
        var mensagem = captor.getValue().postProcessMessage(new org.springframework.amqp.core.Message(new byte[0]));
        assertEquals(org.springframework.amqp.core.MessageDeliveryMode.PERSISTENT, mensagem.getMessageProperties().getDeliveryMode());
        assertEquals(evento.idTransferencia().toString(), mensagem.getMessageProperties().getMessageId());
    }

    @Test
    void consumidorAplicaCreditoECombinaOVetor(@TempDir Path pasta) {
        BancoService destino = novoBanco(1, pasta.resolve("destino"));
        destino.criarConta(1, "Bruno", new BigDecimal("50"));
        ConsumidorCreditos consumidor = new ConsumidorCreditos(destino, JsonMapper.builder().build());
        EventoCredito evento = new EventoCredito(
            java.util.UUID.randomUUID(), 0, 1, new BigDecimal("25"), new int[]{3, 0, 0}, 0);

        consumidor.consumir(JsonMapper.builder().build().writeValueAsString(evento));

        assertEquals(new BigDecimal("75"), destino.buscarConta(1).getSaldo());
        org.junit.jupiter.api.Assertions.assertArrayEquals(
            new int[]{3, 2, 0}, destino.getRelogio().valorAtual());
    }

    @Test
    void consumidorRejeitaSemReenfileirarQuandoContaNaoExiste(@TempDir Path pasta) {
        BancoService destino = novoBanco(1, pasta.resolve("destino"));
        ConsumidorCreditos consumidor = new ConsumidorCreditos(destino, JsonMapper.builder().build());
        EventoCredito evento = new EventoCredito(
            java.util.UUID.randomUUID(), 0, 1, new BigDecimal("25"), new int[]{3, 0, 0}, 0);

        assertThrows(AmqpRejectAndDontRequeueException.class,
            () -> consumidor.consumir(JsonMapper.builder().build().writeValueAsString(evento)));
    }

    private BancoService novoBanco(int idAgencia, Path pasta) {
        return new BancoService(
            idAgencia,
            new RelogioVetorial(idAgencia, 3),
            new RegistroEventos("agencia-" + idAgencia, pasta),
            new LimitesConfig(new BigDecimal("1000"), new BigDecimal("5000"))
        );
    }

}
