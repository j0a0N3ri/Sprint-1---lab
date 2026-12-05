package br.edu.iceibank.agencia.controller;

import br.edu.iceibank.agencia.service.BancoService;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Consulta interna do estado persistido. Preparar e decidir entram na Parte B. */
@RestController
@RequestMapping("/2pc")
public class ProtocoloController {
    private final BancoService banco;

    public ProtocoloController(BancoService banco) { this.banco = banco; }

    @GetMapping("/transacoes")
    public Map<String, Object> transacoes() {
        var estado = banco.consultarEstado();
        return Map.of("idAgencia", banco.getIdAgencia(),
            "coordenacoes", estado.coordenacoes(), "participacoes", estado.participacoes());
    }
}
