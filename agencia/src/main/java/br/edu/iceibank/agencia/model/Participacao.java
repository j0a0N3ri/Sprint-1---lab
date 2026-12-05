package br.edu.iceibank.agencia.model;

import java.math.BigDecimal;

/** Uma agencia pode ter um DEBITO e um CREDITO da mesma transacao. */
public record Participacao(String txId, int coordenador, Operacao operacao, String estado, String motivo) {
    public record Operacao(String tipo, Integer idConta, BigDecimal valor) {}

    public Participacao comEstado(String novoEstado) {
        return new Participacao(txId, coordenador, operacao, novoEstado, motivo);
    }
}
