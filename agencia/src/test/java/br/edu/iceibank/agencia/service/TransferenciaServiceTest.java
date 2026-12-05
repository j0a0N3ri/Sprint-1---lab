package br.edu.iceibank.agencia.service;

import br.edu.iceibank.agencia.controller.dto.TransferenciaRequest;
import br.edu.iceibank.agencia.exception.ErroDeNegocio;
import br.edu.iceibank.agencia.security.ContextoDeSeguranca;
import java.math.BigDecimal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TransferenciaServiceTest {
    BancoService banco;
    BullyService bully;
    CoordenadorService coordenador;
    ClienteInterno cliente;
    ContextoDeSeguranca seguranca;
    TransferenciaService transferencias;
    TransferenciaRequest req = new TransferenciaRequest(0, 1, new BigDecimal("100"));

    @BeforeEach
    void iniciar() {
        banco = mock(BancoService.class);
        bully = mock(BullyService.class);
        coordenador = mock(CoordenadorService.class);
        cliente = mock(ClienteInterno.class);
        seguranca = mock(ContextoDeSeguranca.class);
        when(banco.getIdAgencia()).thenReturn(0);
        when(bully.estado()).thenReturn(new BullyService.Estado(0, 2));
        transferencias = new TransferenciaService(banco, bully, coordenador, cliente, seguranca);
    }

    @Test
    void seguidoraEncaminhaParaLiderEPreserva422() throws Exception {
        var corpo = JsonMapper.builder().build().readTree("{\"resultado\":\"ABORT\",\"erro\":\"Saldo insuficiente\"}");
        when(cliente.coordenar(2, req)).thenReturn(new ClienteInterno.Resposta(422, corpo));
        var resposta = transferencias.transferir(req, "Bearer teste");
        assertEquals(422, resposta.status());
        assertEquals(corpo, resposta.corpo());
        verify(seguranca).exigirDonoDaConta(0);
        verify(coordenador, never()).coordenar(any());
    }

    @Test
    void pedidoEmOutraAgenciaAutorizaOrigemComJwt() throws Exception {
        var pedido = new TransferenciaRequest(1, 2, BigDecimal.ONE);
        when(cliente.coordenar(2, pedido)).thenReturn(new ClienteInterno.Resposta(200,
            JsonMapper.builder().build().readTree("{\"resultado\":\"COMMIT\"}")));
        transferencias.transferir(pedido, "Bearer cliente");
        verify(cliente).verificarDono(1, "Bearer cliente");
        verifyNoInteractions(seguranca);
    }

    @Test
    void contaAlheiaNaoChegaACoordenadora() {
        doThrow(new ErroDeNegocio(HttpStatus.FORBIDDEN, "Conta alheia")).when(seguranca).exigirDonoDaConta(0);
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ErroDeNegocio.class,
            () -> transferencias.transferir(req, "Bearer teste")).getStatus());
        verifyNoInteractions(cliente);
    }

    @Test
    void faltaDeLiderRetorna503SemIniciarTransacao() {
        when(bully.estado()).thenReturn(new BullyService.Estado(0, null));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(ErroDeNegocio.class,
            () -> transferencias.transferir(req, "Bearer teste")).getStatus());
        verifyNoInteractions(cliente);
        verify(coordenador, never()).coordenar(any());
    }

    @Test
    void perdaDeConexaoNaoAfirmaQueNadaFoiAplicado() throws Exception {
        when(cliente.coordenar(2, req)).thenThrow(new java.io.IOException("Conexao perdida"));
        var erro = assertThrows(ErroDeNegocio.class, () -> transferencias.transferir(req, "Bearer teste"));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, erro.getStatus());
        assertTrue(erro.getMessage().contains("recuperacao"));
        assertFalse(erro.getMessage().contains("Nada foi aplicado"));
    }

    @Test
    void rotaInternaEmSeguidoraRecusaCoordenacao() {
        assertEquals(HttpStatus.CONFLICT, assertThrows(ErroDeNegocio.class,
            () -> transferencias.coordenarInternamente(req)).getStatus());
        verify(coordenador, never()).coordenar(any());
    }

    @Test
    void liderExecutaCoordenacaoETraduzAbortoPara422() {
        when(bully.estado()).thenReturn(new BullyService.Estado(0, 0));
        when(coordenador.coordenar(req)).thenReturn(new CoordenadorService.Resumo(
            "tx", "ABORT", java.util.List.of("Saldo insuficiente"), java.util.List.of(),
            "Abortada", "Abortada", "ENTRE_AGENCIAS", 1, new int[]{0, 0, 0}));
        assertEquals(422, transferencias.coordenarInternamente(req).status());
        verify(coordenador).validar(req);
    }
}
