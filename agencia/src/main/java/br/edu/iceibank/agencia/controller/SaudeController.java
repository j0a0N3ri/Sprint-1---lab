package br.edu.iceibank.agencia.controller;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Permite verificar se a API responde, sem precisar fazer login. */
@RestController
public class SaudeController {

    private final int idAgencia;

    public SaudeController(@Value("${agencia.id}") int idAgencia) {
        this.idAgencia = idAgencia;
    }

    public record Saude(String status, int idAgencia) {}

    @GetMapping("/saude")
    public Saude consultar() {
        return new Saude("OK", idAgencia);
    }
}
