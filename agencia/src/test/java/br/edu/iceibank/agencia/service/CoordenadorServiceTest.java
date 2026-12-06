package br.edu.iceibank.agencia.service;

import br.edu.iceibank.agencia.config.LimitesConfig;
import br.edu.iceibank.agencia.controller.dto.TransferenciaRequest;
import br.edu.iceibank.agencia.exception.ErroDeNegocio;
import br.edu.iceibank.agencia.model.Coordenacao;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class CoordenadorServiceTest {
    @TempDir Path pasta;
    Map<Integer, BancoService> bancos = new ConcurrentHashMap<>();
    Map<Integer, ParticipanteService> participantes = new ConcurrentHashMap<>();
    RedeTeste rede;
    CoordenadorService coordenador;

    @BeforeEach
    void iniciar() {
        rede = new RedeTeste();
        for (int i = 0; i < 3; i++) {
            BancoService banco = novoBanco(i);
            bancos.put(i, banco);
            participantes.put(i, new ParticipanteService(banco, rede, semFalhas(i)));
        }
        bancos.get(0).criarConta(0, "Ana", new BigDecimal("1000"), "ana");
        bancos.get(0).criarConta(3, "Ana", BigDecimal.ZERO, "ana");
        bancos.get(1).criarConta(1, "Bruno", BigDecimal.ZERO, "bruno");
        bancos.get(2).criarConta(2, "Carla", BigDecimal.ZERO, "carla");
        coordenador = new CoordenadorService(bancos.get(2), rede, semFalhas(2));
    }

    @AfterEach
    void fechar() {
        coordenador.fechar();
        participantes.values().forEach(ParticipanteService::fechar);
    }

    @Test
    void todosSimCommitamComDecisaoNoDiscoAntesDaEntrega() {
        var r = coordenador.coordenar(pedido(0, 1, "100"));
        assertEquals("COMMIT", r.resultado());
        assertTrue(r.pendentesDeConfirmacao().isEmpty());
        assertEquals(new BigDecimal("900"), bancos.get(0).consultarSaldo(0).saldo());
        assertEquals(new BigDecimal("100"), bancos.get(1).consultarSaldo(1).saldo());
        assertEquals("CONCLUIDA", novoBanco(2).consultarEstado().coordenacoes().get(r.txId()).estado());
        assertEquals(2, rede.decisoesVerificadasNoDisco.get());
    }

    @Test
    void votoNaoPorSaldoInsuficienteAbortaSemEfeitoResidual() {
        var r = coordenador.coordenar(pedido(0, 1, "1001"));
        assertEquals("ABORT", r.resultado());
        assertTrue(r.motivos().contains("Saldo insuficiente."));
        assertEquals(new BigDecimal("1000"), bancos.get(0).consultarSaldo(0).saldo());
        assertEquals(BigDecimal.ZERO, bancos.get(0).consultarSaldo(0).reservado());
        assertEquals(BigDecimal.ZERO, bancos.get(1).consultarSaldo(1).saldo());
    }

    @Test
    void destinoInexistenteDaMesmaAgenciaNaoDeixaDebitoAplicado() {
        var r = coordenador.coordenar(pedido(0, 99, "100"));
        assertEquals("ABORT", r.resultado());
        assertTrue(r.motivos().contains("Conta nao encontrada nesta agencia."));
        assertEquals(new BigDecimal("1000"), bancos.get(0).consultarSaldo(0).saldo());
        assertEquals(BigDecimal.ZERO, bancos.get(0).consultarSaldo(0).reservado());
        assertEquals(1, rede.entregas.get(0).get());
    }

    @Test
    void timeoutNoVotoContaComoNaoELiberaReservaDaOrigem() {
        rede.semVoto.add(1);
        var r = coordenador.coordenar(pedido(0, 1, "100"));
        assertEquals("ABORT", r.resultado());
        assertEquals(new BigDecimal("1000"), bancos.get(0).consultarSaldo(0).saldo());
        assertEquals(BigDecimal.ZERO, bancos.get(0).consultarSaldo(0).reservado());
    }

    @Test
    void respostaPerdidaDaDecisaoEReenviadaSemDuplicarDebito() {
        rede.perderUmaConfirmacao.add(0);
        var r = coordenador.coordenar(pedido(0, 1, "100"));
        assertEquals("COMMIT", r.resultado());
        assertEquals(java.util.List.of(0), r.pendentesDeConfirmacao());
        assertEquals("DECIDIDA", novoBanco(2).consultarEstado().coordenacoes().get(r.txId()).estado());
        coordenador.reentregarPendentes();
        assertEquals(new BigDecimal("900"), bancos.get(0).consultarSaldo(0).saldo());
        assertEquals(new BigDecimal("100"), bancos.get(1).consultarSaldo(1).saldo());
        assertEquals(2, rede.entregas.get(0).get());
        assertEquals(1, rede.entregas.get(1).get());
        assertEquals("CONCLUIDA", novoBanco(2).consultarEstado().coordenacoes().get(r.txId()).estado());
    }

    @Test
    void quedaAntesDaDecisaoRecuperaComAbortoPresumido() {
        configurarQueda("coordenador-antes-de-decidir");
        assertThrows(QuedaSimulada.class, () -> coordenador.coordenar(pedido(0, 1, "100")));
        String tx = novoBanco(2).consultarEstado().coordenacoes().keySet().iterator().next();
        assertEquals("PREPARANDO", novoBanco(2).consultarEstado().coordenacoes().get(tx).estado());
        assertEquals(new BigDecimal("100"), bancos.get(0).consultarSaldo(0).reservado());
        reiniciarCoordenador();
        assertEquals("ABORT", coordenador.statusDe(tx).decisao());
        participantes.get(0).resolverEmDuvida();
        coordenador.reentregarPendentes();
        assertEquals(new BigDecimal("1000"), bancos.get(0).consultarSaldo(0).saldo());
        assertEquals(BigDecimal.ZERO, bancos.get(0).consultarSaldo(0).reservado());
        assertEquals(BigDecimal.ZERO, bancos.get(1).consultarSaldo(1).saldo());
    }

    @Test
    void quedaDepoisDaDecisaoPreservaCommitEReentregaAposReinicio() {
        configurarQueda("coordenador-apos-decidir");
        assertThrows(QuedaSimulada.class, () -> coordenador.coordenar(pedido(0, 1, "100")));
        String tx = novoBanco(2).consultarEstado().coordenacoes().keySet().iterator().next();
        assertEquals("COMMIT", novoBanco(2).consultarEstado().coordenacoes().get(tx).decisao());
        assertTrue(rede.entregas.isEmpty());
        reiniciarCoordenador();
        assertEquals("COMMIT", coordenador.statusDe(tx).decisao());
        coordenador.reentregarPendentes();
        assertEquals(new BigDecimal("900"), bancos.get(0).consultarSaldo(0).saldo());
        assertEquals(new BigDecimal("100"), bancos.get(1).consultarSaldo(1).saldo());
    }

    @Test
    void coordenadoraTambemPodeSerParticipante() {
        var r = assertTimeoutPreemptively(java.time.Duration.ofSeconds(5),
            () -> coordenador.coordenar(pedido(0, 2, "100")));
        assertEquals("COMMIT", r.resultado());
        assertEquals(new BigDecimal("100"), bancos.get(2).consultarSaldo(2).saldo());
    }

    @Test
    void debitoECreditoLocaisRecebemUmaUnicaEntregaDaDecisao() {
        var r = coordenador.coordenar(pedido(0, 3, "100"));
        assertEquals("COMMIT", r.resultado());
        assertEquals(1, rede.entregas.get(0).get());
        assertEquals(new BigDecimal("900"), bancos.get(0).consultarSaldo(0).saldo());
        assertEquals(new BigDecimal("100"), bancos.get(0).consultarSaldo(3).saldo());
    }

    @Test
    void statusDesconhecidoAbortaMasFaseUmContinuaEmAndamento() {
        assertEquals("ABORT", coordenador.statusDe("desconhecida").decisao());
        var estado = bancos.get(2).estadoDuravel();
        bancos.get(2).alterarEstado(() -> estado.coordenacoes.put("fase-um",
            new Coordenacao("fase-um", "PREPARANDO", null, java.util.List.of())));
        assertEquals("EM_ANDAMENTO", coordenador.statusDe("fase-um").decisao());
    }

    @Test
    void votoInvalidoNaoPodeVirarCommit() {
        rede.votoInvalido.add(1);
        var r = coordenador.coordenar(pedido(0, 1, "100"));
        assertEquals("ABORT", r.resultado());
        assertEquals(new BigDecimal("1000"), bancos.get(0).consultarSaldo(0).saldo());
    }

    @Test
    void falhaAoGravarDecisaoNaoEnviaCommit() {
        coordenador.fechar();
        coordenador = new CoordenadorService(bancos.get(2), rede,
            new Falhas(2, pasta.resolve("2"), "coordenador-antes-de-decidir", codigo -> {
                try { Files.createDirectory(pasta.resolve("2/estado-agencia-2.json.tmp")); }
                catch (IOException e) { throw new RuntimeException(e); }
            }));
        assertThrows(java.io.UncheckedIOException.class, () -> coordenador.coordenar(pedido(0, 1, "100")));
        assertTrue(rede.entregas.isEmpty());
        var coord = novoBanco(2).consultarEstado().coordenacoes().values().iterator().next();
        assertEquals("PREPARANDO", coord.estado());
        assertNull(coord.decisao());
        assertEquals(new BigDecimal("1000"), bancos.get(0).consultarSaldo(0).saldo());
    }

    @Test
    void rejeitaDadosInvalidosNasEntradasPublicaEInterna() {
        assertThrows(ErroDeNegocio.class, () -> coordenador.validar(pedido(-1, 1, "10")));
        assertThrows(ErroDeNegocio.class, () -> coordenador.validar(pedido(0, 0, "10")));
        assertThrows(ErroDeNegocio.class, () -> coordenador.validar(pedido(0, 1, "0")));
        assertThrows(ErroDeNegocio.class, () -> coordenador.validar(pedido(0, 1, "5001")));
        assertThrows(ErroDeNegocio.class, () -> coordenador.validar(new TransferenciaRequest(null, 1, BigDecimal.ONE)));
    }

    @Test
    void solicitaPublicacaoSomenteDepoisDaDecisaoDuravel() {
        var eventos = org.mockito.Mockito.mock(EventosNuvem.class);
        org.mockito.Mockito.doAnswer(chamada -> {
            Coordenacao c = chamada.getArgument(0);
            assertEquals(c.decisao(), novoBanco(2).consultarEstado().coordenacoes().get(c.txId()).decisao());
            return null;
        }).when(eventos).publicarDecisao(org.mockito.ArgumentMatchers.any());
        coordenador.fechar();
        coordenador = new CoordenadorService(bancos.get(2), rede, semFalhas(2), eventos);
        var resultado = coordenador.coordenar(pedido(0, 1, "100"));
        assertEquals("COMMIT", resultado.resultado());
        org.mockito.Mockito.verify(eventos).publicarDecisao(org.mockito.ArgumentMatchers.any());
    }

    private void configurarQueda(String ponto) {
        coordenador.fechar();
        coordenador = new CoordenadorService(bancos.get(2), rede,
            new Falhas(2, pasta.resolve("2"), ponto, codigo -> { throw new QuedaSimulada(); }));
    }

    private void reiniciarCoordenador() {
        coordenador.fechar();
        participantes.get(2).fechar();
        BancoService banco = novoBanco(2);
        bancos.put(2, banco);
        participantes.put(2, new ParticipanteService(banco, rede, semFalhas(2)));
        coordenador = new CoordenadorService(banco, rede, semFalhas(2));
        coordenador.recuperar();
    }

    private TransferenciaRequest pedido(int origem, int destino, String valor) {
        return new TransferenciaRequest(origem, destino, new BigDecimal(valor));
    }

    private Falhas semFalhas(int id) { return new Falhas(id, pasta.resolve(String.valueOf(id)), "", codigo -> fail()); }

    private BancoService novoBanco(int id) {
        return new BancoService(id, new RelogioVetorial(id, 3),
            new RegistroEventos("agencia-" + id, pasta.resolve(String.valueOf(id))),
            new LimitesConfig(new BigDecimal("1000"), new BigDecimal("5000")));
    }

    private static class QuedaSimulada extends RuntimeException {}

    private class RedeTeste extends ClienteInterno {
        Set<Integer> semVoto = ConcurrentHashMap.newKeySet();
        Set<Integer> votoInvalido = ConcurrentHashMap.newKeySet();
        Set<Integer> perderUmaConfirmacao = ConcurrentHashMap.newKeySet();
        Map<Integer, AtomicInteger> entregas = new ConcurrentHashMap<>();
        AtomicInteger decisoesVerificadasNoDisco = new AtomicInteger();
        RedeTeste() { super("segredo-teste"); }

        @Override public ParticipanteService.Voto preparar(int agencia, ParticipanteService.Preparar req) throws IOException {
            assertEquals("PREPARANDO", novoBanco(2).consultarEstado().coordenacoes().get(req.txId()).estado());
            if (semVoto.contains(agencia)) throw new java.net.http.HttpTimeoutException("Timeout simulado no voto");
            var voto = participantes.get(agencia).preparar(req);
            return votoInvalido.contains(agencia) ? new ParticipanteService.Voto("SIM", null, null) : voto;
        }

        @Override public ParticipanteService.Confirmacao decidir(int agencia, ParticipanteService.Decidir req) throws IOException {
            assertEquals(req.decisao(), novoBanco(2).consultarEstado().coordenacoes().get(req.txId()).decisao());
            decisoesVerificadasNoDisco.incrementAndGet();
            entregas.computeIfAbsent(agencia, id -> new AtomicInteger()).incrementAndGet();
            var r = participantes.get(agencia).decidir(req);
            if (perderUmaConfirmacao.remove(agencia)) throw new IOException("Resposta perdida depois da aplicacao");
            return r;
        }

        @Override public Status consultarStatus(int id, String txId) {
            assertEquals(2, id);
            var status = coordenador.statusDe(txId);
            return new Status(status.decisao(), status.vetorEnvio());
        }
    }
}
