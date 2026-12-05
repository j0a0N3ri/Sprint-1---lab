package br.edu.iceibank.agencia.controller;

import br.edu.iceibank.agencia.service.BancoService;
import br.edu.iceibank.agencia.service.ParticipanteService;
import br.edu.iceibank.agencia.service.CoordenadorService;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

/** Todas estas rotas passam pelo filtro do token interno. */
@RestController
@RequestMapping("/2pc")
public class ProtocoloController {
    private final BancoService banco;
    private final ParticipanteService participante;
    private final CoordenadorService coordenador;

    public ProtocoloController(BancoService banco, ParticipanteService participante, CoordenadorService coordenador) {
        this.banco = banco;
        this.participante = participante;
        this.coordenador = coordenador;
    }

    @PostMapping("/preparar")
    public ParticipanteService.Voto preparar(@RequestBody ParticipanteService.Preparar req) {
        return participante.preparar(req);
    }

    @PostMapping("/decidir")
    public ParticipanteService.Confirmacao decidir(@RequestBody ParticipanteService.Decidir req) {
        return participante.decidir(req);
    }

    @GetMapping("/status/{txId}")
    public CoordenadorService.Status status(@PathVariable String txId) {
        return coordenador.statusDe(txId);
    }

    @GetMapping("/transacoes")
    public Map<String, Object> transacoes() {
        var estado = banco.consultarEstado();
        return Map.of("idAgencia", banco.getIdAgencia(), "coordenacoes", estado.coordenacoes().values(),
            "participacoes", estado.participacoes().values(), "vetor", banco.getRelogio().valorAtual());
    }
}
