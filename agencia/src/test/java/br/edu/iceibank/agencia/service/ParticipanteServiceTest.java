package br.edu.iceibank.agencia.service;

import br.edu.iceibank.agencia.config.LimitesConfig;
import br.edu.iceibank.agencia.exception.ErroDeNegocio;
import br.edu.iceibank.agencia.model.Participacao.Operacao;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class ParticipanteServiceTest {
    @TempDir Path pasta;
    BancoService banco;
    ParticipanteService participante;
    ClienteTeste cliente;

    @BeforeEach
    void iniciar() {
        banco = novoBanco();
        banco.criarConta(0, "Ana", new BigDecimal("1000"), "ana");
        banco.criarConta(3, "Ana", BigDecimal.ZERO, "ana");
        cliente = new ClienteTeste();
        participante = new ParticipanteService(banco, cliente, new Falhas(0, pasta, "", codigo -> fail("Falha nao configurada")));
    }

    @AfterEach void fechar() { participante.fechar(); }

    @Test
    void reservaAntesDoSimEPreparoRepetidoNaoReservaDuasVezes() {
        var req = preparar("t1", "DEBITO", 0, "100");
        assertEquals("SIM", participante.preparar(req).voto());
        assertEquals("SIM", participante.preparar(req).voto());
        var disco = novoBanco().consultarSaldo(0);
        assertEquals(new BigDecimal("1000"), disco.saldo());
        assertEquals(new BigDecimal("100"), disco.reservado());
        assertEquals(new BigDecimal("900"), disco.disponivel());
        assertThrows(ErroDeNegocio.class, () -> banco.sacar(0, new BigDecimal("901")));
    }

    @Test
    void duasOperacoesNaMesmaAgenciaCommitamUmaUnicaVezMesmoAposReinicio() {
        participante.preparar(preparar("t1", "DEBITO", 0, "100"));
        participante.preparar(preparar("t1", "CREDITO", 3, "100"));
        assertEquals(2, banco.consultarEstado().participacoes().size());
        reiniciar();
        decidir("t1", "COMMIT");
        reiniciar();
        decidir("t1", "COMMIT");
        assertEquals(new BigDecimal("900"), banco.consultarSaldo(0).saldo());
        assertEquals(new BigDecimal("100"), banco.consultarSaldo(3).saldo());
        assertEquals(BigDecimal.ZERO, banco.consultarSaldo(0).reservado());
        assertEquals("COMMITADO", novoBanco().consultarEstado().participacoes().get("t1:DEBITO").estado());
        assertThrows(ErroDeNegocio.class, () -> decidir("t1", "ABORT"));
    }

    @Test
    void abortoLiberaReservaSemAlterarSaldo() {
        participante.preparar(preparar("t1", "DEBITO", 0, "100"));
        decidir("t1", "ABORT");
        decidir("t1", "ABORT");
        reiniciar();
        assertEquals(new BigDecimal("1000"), banco.consultarSaldo(0).saldo());
        assertEquals(BigDecimal.ZERO, banco.consultarSaldo(0).reservado());
        assertEquals("NAO", participante.preparar(preparar("t1", "DEBITO", 0, "100")).voto());
        assertThrows(ErroDeNegocio.class, () -> decidir("t1", "COMMIT"));
    }

    @Test
    void saldoInsuficienteEContaInexistenteVotamNaoSemEfeitos() {
        assertEquals("NAO", participante.preparar(preparar("sem-saldo", "DEBITO", 0, "1001")).voto());
        assertEquals("NAO", participante.preparar(preparar("sem-conta", "CREDITO", 6, "10")).voto());
        assertEquals(BigDecimal.ZERO, banco.consultarSaldo(0).reservado());
        assertThrows(ErroDeNegocio.class, () -> decidir("sem-saldo", "COMMIT"));
        assertEquals("ABORTADO", novoBanco().consultarEstado().participacoes().get("sem-saldo:DEBITO").estado());
    }

    @Test
    void rejeitaReusoDoIdComOutroValorContaOuCoordenador() {
        participante.preparar(preparar("t1", "DEBITO", 0, "100"));
        assertThrows(ErroDeNegocio.class, () -> participante.preparar(preparar("t1", "DEBITO", 0, "200")));
        assertThrows(ErroDeNegocio.class, () -> participante.preparar(preparar("t1", "DEBITO", 3, "100")));
        assertThrows(ErroDeNegocio.class, () -> participante.preparar(new ParticipanteService.Preparar(
            "t1", new Operacao("CREDITO", 3, new BigDecimal("100")), 1, null)));
        assertEquals(new BigDecimal("100"), banco.consultarSaldo(0).reservado());
    }

    @Test
    void abortoAntesDoPreparoImpedeReservaAtrasadaAposReinicio() {
        decidir("atrasada", "ABORT");
        reiniciar();
        assertEquals("NAO", participante.preparar(preparar("atrasada", "DEBITO", 0, "100")).voto());
        assertEquals(BigDecimal.ZERO, banco.consultarSaldo(0).reservado());
        assertThrows(ErroDeNegocio.class, () -> decidir("desconhecida", "COMMIT"));
    }

    @Test
    void coordenadorIndisponivelOuSemDecisaoNaoLiberaReserva() {
        participante.preparar(preparar("t1", "DEBITO", 0, "100"));
        cliente.indisponivel = true;
        participante.resolverEmDuvida();
        cliente.indisponivel = false;
        cliente.decisao = null;
        participante.resolverEmDuvida();
        assertEquals(new BigDecimal("100"), banco.consultarSaldo(0).reservado());
        assertEquals("PREPARADO", banco.consultarEstado().participacoes().get("t1:DEBITO").estado());
    }

    @Test
    void consultaCoordenadorOriginalEAplicaDecisaoDepoisDoReinicio() {
        participante.preparar(preparar("t1", "DEBITO", 0, "100"));
        reiniciar();
        cliente.decisao = "COMMIT";
        participante.resolverEmDuvida();
        participante.resolverEmDuvida();
        assertEquals(2, cliente.coordenadorConsultado);
        assertEquals(1, cliente.consultas);
        assertEquals(new BigDecimal("900"), banco.consultarSaldo(0).saldo());
        assertEquals(BigDecimal.ZERO, banco.consultarSaldo(0).reservado());
    }

    @Test
    void duasReservasConcorrentesNaoComprometemOMesmoDinheiro() throws Exception {
        var prontas = new CountDownLatch(2);
        var iniciar = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var votos = java.util.stream.IntStream.range(0, 2).mapToObj(i -> pool.submit(() -> {
                prontas.countDown();
                assertTrue(iniciar.await(3, TimeUnit.SECONDS));
                return participante.preparar(preparar("concorrente-" + i, "DEBITO", 0, "700")).voto();
            })).toList();
            assertTrue(prontas.await(3, TimeUnit.SECONDS));
            iniciar.countDown();
            String a = votos.get(0).get(3, TimeUnit.SECONDS);
            String c = votos.get(1).get(3, TimeUnit.SECONDS);
            assertTrue((a.equals("SIM") && c.equals("NAO")) || (a.equals("NAO") && c.equals("SIM")));
        }
        assertEquals(new BigDecimal("700"), banco.consultarSaldo(0).reservado());
        assertEquals(new BigDecimal("1000"), banco.consultarSaldo(0).saldo());
    }

    @Test
    void falhaDeGravacaoNaoDeixaReservaNemPromessaSomenteEmMemoria() throws Exception {
        Files.createDirectory(pasta.resolve("estado-agencia-0.json.tmp"));
        assertThrows(java.io.UncheckedIOException.class,
            () -> participante.preparar(preparar("t1", "DEBITO", 0, "100")));
        assertEquals(BigDecimal.ZERO, banco.consultarSaldo(0).reservado());
        assertTrue(banco.consultarEstado().participacoes().isEmpty());
    }

    @Test
    void falhaDeGravacaoNaDecisaoMantemReservaESaldoOriginais() throws Exception {
        participante.preparar(preparar("t1", "DEBITO", 0, "100"));
        Files.createDirectory(pasta.resolve("estado-agencia-0.json.tmp"));
        assertThrows(java.io.UncheckedIOException.class, () -> decidir("t1", "COMMIT"));
        assertEquals(new BigDecimal("1000"), banco.consultarSaldo(0).saldo());
        assertEquals(new BigDecimal("100"), banco.consultarSaldo(0).reservado());
        assertEquals("PREPARADO", novoBanco().consultarEstado().participacoes().get("t1:DEBITO").estado());
    }

    @Test
    void marcadorDaFalhaImpedeQuedaEmLoopAposReinicio() {
        var quedas = new java.util.concurrent.atomic.AtomicInteger();
        Falhas primeira = new Falhas(0, pasta, "participante-apos-votar", codigo -> {
            assertEquals(1, codigo);
            assertEquals(new BigDecimal("100"), novoBanco().consultarSaldo(0).reservado());
            quedas.incrementAndGet();
        });
        participante.fechar();
        participante = new ParticipanteService(banco, cliente, primeira);
        participante.preparar(preparar("t1", "DEBITO", 0, "100"));
        new Falhas(0, pasta, "participante-apos-votar", codigo -> quedas.incrementAndGet())
            .falhar("participante-apos-votar");
        assertEquals(1, quedas.get());
    }

    @Test
    void quedaAntesDeAplicarMantemPromessaEPermiteReentregarDecisao() {
        participante.fechar();
        participante = new ParticipanteService(banco, cliente,
            new Falhas(0, pasta, "participante-antes-de-aplicar", codigo -> {
                assertEquals(1, codigo);
                assertEquals(new BigDecimal("1000"), novoBanco().consultarSaldo(0).saldo());
                assertEquals(new BigDecimal("100"), novoBanco().consultarSaldo(0).reservado());
                throw new QuedaSimulada();
            }));
        participante.preparar(preparar("t1", "DEBITO", 0, "100"));
        assertThrows(QuedaSimulada.class, () -> decidir("t1", "COMMIT"));
        assertEquals("PREPARADO", novoBanco().consultarEstado().participacoes().get("t1:DEBITO").estado());
        // Recria o servico com a mesma configuracao: o marcador impede outra queda.
        participante.fechar();
        banco = novoBanco();
        participante = new ParticipanteService(banco, cliente,
            new Falhas(0, pasta, "participante-antes-de-aplicar", codigo -> fail("Marcador deveria impedir a queda")));
        decidir("t1", "COMMIT");
        assertEquals(new BigDecimal("900"), banco.consultarSaldo(0).saldo());
        assertEquals(BigDecimal.ZERO, banco.consultarSaldo(0).reservado());
    }

    private static class QuedaSimulada extends RuntimeException {}

    private ParticipanteService.Preparar preparar(String tx, String tipo, int conta, String valor) {
        return new ParticipanteService.Preparar(tx, new Operacao(tipo, conta, new BigDecimal(valor)), 2, null);
    }

    private void decidir(String tx, String decisao) {
        participante.decidir(new ParticipanteService.Decidir(tx, decisao, null));
    }

    private void reiniciar() {
        participante.fechar();
        banco = novoBanco();
        participante = new ParticipanteService(banco, cliente, new Falhas(0, pasta, "", codigo -> fail()));
    }

    private BancoService novoBanco() {
        return new BancoService(0, new RelogioVetorial(0, 3), new RegistroEventos("agencia-0", pasta),
            new LimitesConfig(new BigDecimal("1000"), new BigDecimal("5000")));
    }

    private static class ClienteTeste extends ClienteInterno {
        String decisao;
        boolean indisponivel;
        int coordenadorConsultado = -1;
        int consultas;
        ClienteTeste() { super("token-teste"); }
        @Override public Status consultarStatus(int coordenador, String txId) throws IOException {
            coordenadorConsultado = coordenador;
            consultas++;
            if (indisponivel) throw new IOException("Coordenador fora do ar");
            return new Status(decisao, null);
        }
    }
}
