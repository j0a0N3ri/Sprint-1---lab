package br.edu.iceibank.agencia.controller;

import br.edu.iceibank.agencia.controller.dto.TransferenciaRequest;
import br.edu.iceibank.agencia.service.TransferenciaService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
public class TransferenciasController {
    private final TransferenciaService transferencias;

    public TransferenciasController(TransferenciaService transferencias) { this.transferencias = transferencias; }

    @PostMapping("/transferencias")
    public ResponseEntity<Object> transferir(@RequestBody TransferenciaRequest req,
            @RequestHeader("Authorization") String jwt) {
        var r = transferencias.transferir(req, jwt);
        return ResponseEntity.status(r.status()).body(r.corpo());
    }

    @PostMapping("/2pc/coordenar")
    public ResponseEntity<Object> coordenar(@RequestBody TransferenciaRequest req) {
        var r = transferencias.coordenarInternamente(req);
        return ResponseEntity.status(r.status()).body(r.corpo());
    }
}
