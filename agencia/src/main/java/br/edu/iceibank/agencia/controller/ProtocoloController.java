package br.edu.iceibank.agencia.controller;

import br.edu.iceibank.agencia.service.BancoService;
import br.edu.iceibank.agencia.service.ParticipanteService;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

/** Todas estas rotas passam pelo filtro do token interno. */
@RestController
@RequestMapping("/2pc")
public class ProtocoloController {
    private final BancoService banco;
    private final ParticipanteService participante;

    public ProtocoloController(BancoService banco, ParticipanteService participante) {
        this.banco = banco;
        this.participante = participante;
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
    public Map<String, Object> status(@PathVariable String txId) {
        var coord = banco.consultarEstado().coordenacoes().get(txId);
        Map<String, Object> resposta = new LinkedHashMap<>();
        resposta.put("txId", txId);
        // Sem coordenadora implementada nesta etapa, ausencia nao significa ABORT.
        resposta.put("decisao", coord == null ? null : coord.get("decisao"));
        resposta.put("vetorEnvio", banco.getRelogio().aoEnviar());
        return resposta;
    }

    @GetMapping("/transacoes")
    public Map<String, Object> transacoes() {
        var estado = banco.consultarEstado();
        return Map.of("idAgencia", banco.getIdAgencia(), "coordenacoes", estado.coordenacoes().values(),
            "participacoes", estado.participacoes().values(), "vetor", banco.getRelogio().valorAtual());
    }
}
