package br.edu.iceibank.agencia.service;

import br.edu.iceibank.agencia.config.LimitesConfig;
import br.edu.iceibank.agencia.exception.ErroDeNegocio;
import br.edu.iceibank.agencia.model.Conta;
import br.edu.iceibank.agencia.model.Coordenacao;
import br.edu.iceibank.agencia.model.Participacao;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class EstadoDuravelTest {
    @TempDir Path pasta;

    @Test
    void recuperaContaReservaETransacoesNoMesmoArquivo() {
        EstadoDuravel estado = new EstadoDuravel(0, pasta);
        estado.alterar(() -> {
            Conta conta = new Conta(0, "Ana", new BigDecimal("100"), BigDecimal.ZERO, "ana");
            conta.reservar(new BigDecimal("30"));
            estado.contas.put(0, conta);
            estado.participacoes.put("t1", new Participacao("t1", 2, new Participacao.Operacao("DEBITO", 0, new BigDecimal("30")), "PREPARADO", null));
            estado.coordenacoes.put("t1", new Coordenacao("t1", "PREPARANDO", null, java.util.List.of()));
        });

        var recuperado = new EstadoDuravel(0, pasta).consultar();
        assertEquals(new BigDecimal("100"), recuperado.contas().get(0).getSaldo());
        assertEquals(new BigDecimal("30"), recuperado.contas().get(0).getReservado());
        assertEquals(new BigDecimal("70"), recuperado.contas().get(0).getDisponivel());
        assertEquals("ana", recuperado.contas().get(0).getLoginDono());
        assertEquals("PREPARADO", recuperado.participacoes().get("t1").estado());
        assertEquals("PREPARANDO", recuperado.coordenacoes().get("t1").estado());
    }

    @Test
    void falhaDeEscritaPreservaDiscoEMemoria() throws Exception {
        EstadoDuravel estado = new EstadoDuravel(0, pasta);
        estado.alterar(() -> estado.contas.put(0, new Conta(0, "Ana", new BigDecimal("100"))));
        byte[] anterior = Files.readAllBytes(pasta.resolve("estado-agencia-0.json"));
        // Um diretorio no lugar do temporario provoca uma falha de gravacao real.
        Files.createDirectory(pasta.resolve("estado-agencia-0.json.tmp"));
        assertThrows(java.io.UncheckedIOException.class, () -> estado.alterar(() -> {
            estado.contas.get(0).debitar(new BigDecimal("25"));
            estado.participacoes.put("t1", new Participacao("t1", 2, new Participacao.Operacao("DEBITO", 0, new BigDecimal("30")), "PREPARADO", null));
        }));
        assertArrayEquals(anterior, Files.readAllBytes(pasta.resolve("estado-agencia-0.json")));
        assertEquals(new BigDecimal("100"), estado.consultar().contas().get(0).getSaldo());
        assertTrue(estado.consultar().participacoes().isEmpty());
    }

    @Test
    void arquivoCorrompidoImpedeIniciarEmVezDeZerarContas() throws Exception {
        Files.writeString(pasta.resolve("estado-agencia-0.json"), "{incompleto");
        assertThrows(RuntimeException.class, () -> new EstadoDuravel(0, pasta));
    }

    @Test
    void ignoraTemporarioIncompletoERecuperaUltimoEstadoConfirmado() throws Exception {
        EstadoDuravel estado = new EstadoDuravel(0, pasta);
        estado.alterar(() -> estado.contas.put(0, new Conta(0, "Ana", new BigDecimal("100"))));
        Files.writeString(pasta.resolve("estado-agencia-0.json.tmp"), "{incompleto");
        assertEquals(new BigDecimal("100"), new EstadoDuravel(0, pasta).consultar().contas().get(0).getSaldo());
    }

    @Test
    void saqueRespeitaReservaAposReiniciar() {
        BancoService banco = novoBanco();
        banco.criarConta(0, "Ana", new BigDecimal("100"), "ana");
        banco.depositar(0, new BigDecimal("20"));
        banco.alterarEstado(() -> banco.buscarConta(0).reservar(new BigDecimal("80")));
        BancoService reiniciado = novoBanco();
        assertEquals("ana", reiniciado.buscarConta(0).getLoginDono());
        var erro = assertThrows(ErroDeNegocio.class, () -> reiniciado.sacar(0, new BigDecimal("41")));
        assertEquals(422, erro.getStatus().value());
        reiniciado.sacar(0, new BigDecimal("40"));
        assertEquals(new BigDecimal("80"), novoBanco().consultarSaldo(0).saldo());
        assertEquals(BigDecimal.ZERO, novoBanco().consultarSaldo(0).disponivel());
    }

    @Test
    void transferenciaLocalPersisteOsDoisSaldosJuntos() {
        BancoService banco = novoBanco();
        banco.criarConta(0, "Ana", new BigDecimal("100"));
        banco.criarConta(3, "Ana", BigDecimal.ZERO);
        var participante = new ParticipanteService(banco, new ClienteInterno("teste"), new Falhas(0, pasta, "", codigo -> fail()));
        try {
            participante.preparar(new ParticipanteService.Preparar("local", new Participacao.Operacao("DEBITO", 0, new BigDecimal("25")), 2, null));
            participante.preparar(new ParticipanteService.Preparar("local", new Participacao.Operacao("CREDITO", 3, new BigDecimal("25")), 2, null));
            participante.decidir(new ParticipanteService.Decidir("local", "COMMIT", null));
        } finally { participante.fechar(); }
        BancoService reiniciado = novoBanco();
        assertEquals(new BigDecimal("75"), reiniciado.buscarConta(0).getSaldo());
        assertEquals(new BigDecimal("25"), reiniciado.buscarConta(3).getSaldo());
    }

    private BancoService novoBanco() {
        return new BancoService(0, new RelogioVetorial(0, 3), new RegistroEventos("agencia-0", pasta),
            new LimitesConfig(new BigDecimal("1000"), new BigDecimal("5000")));
    }
}
