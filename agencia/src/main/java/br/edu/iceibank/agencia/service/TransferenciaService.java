package br.edu.iceibank.agencia.service;

import br.edu.iceibank.agencia.config.AgenciaConfig;
import br.edu.iceibank.agencia.controller.dto.TransferenciaRequest;
import br.edu.iceibank.agencia.exception.ErroDeNegocio;
import br.edu.iceibank.agencia.security.ContextoDeSeguranca;
import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Qualquer agencia recebe o cliente; somente a lider inicia a coordenacao. */
@Service
public class TransferenciaService {
    public record Resultado(int status, Object corpo) {}
    private final BancoService banco;
    private final BullyService bully;
    private final CoordenadorService coordenador;
    private final ClienteInterno cliente;
    private final ContextoDeSeguranca seguranca;

    public TransferenciaService(BancoService banco, BullyService bully, CoordenadorService coordenador,
                               ClienteInterno cliente, ContextoDeSeguranca seguranca) {
        this.banco = banco;
        this.bully = bully;
        this.coordenador = coordenador;
        this.cliente = cliente;
        this.seguranca = seguranca;
    }

    public Resultado transferir(TransferenciaRequest req, String jwt) {
        coordenador.validar(req);
        try {
            if (AgenciaConfig.agenciaResponsavel(req.idOrigem()) == banco.getIdAgencia()) {
                seguranca.exigirDonoDaConta(req.idOrigem());
            } else cliente.verificarDono(req.idOrigem(), jwt);
            Integer lider = bully.estado().liderAtual();
            if (lider == null) throw new ErroDeNegocio(HttpStatus.SERVICE_UNAVAILABLE, "Sem lider eleita no momento. Tente novamente mais tarde.");
            if (lider == banco.getIdAgencia()) return resultado(coordenador.coordenar(req));
            var resposta = cliente.coordenar(lider, req);
            return new Resultado(resposta.status(), resposta.corpo());
        } catch (IOException e) {
            throw indisponivel();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw indisponivel();
        }
    }

    public Resultado coordenarInternamente(TransferenciaRequest req) {
        coordenador.validar(req);
        if (!Integer.valueOf(banco.getIdAgencia()).equals(bully.estado().liderAtual())) {
            throw ErroDeNegocio.conflito("Esta agencia nao e a lider.");
        }
        return resultado(coordenador.coordenar(req));
    }

    private Resultado resultado(CoordenadorService.Resumo resumo) {
        return new Resultado("COMMIT".equals(resumo.resultado()) ? 200 : 422, resumo);
    }

    private ErroDeNegocio indisponivel() {
        return new ErroDeNegocio(HttpStatus.SERVICE_UNAVAILABLE,
            "Coordenador ou agencia de origem indisponivel. A transacao pode estar em recuperacao; consulte os saldos antes de repetir.");
    }
}
