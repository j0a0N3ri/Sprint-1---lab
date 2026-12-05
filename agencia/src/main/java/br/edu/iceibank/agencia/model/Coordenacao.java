package br.edu.iceibank.agencia.model;

import java.util.List;
import br.edu.iceibank.agencia.model.Participacao.Operacao;

/** Registro duravel da decisao e das confirmacoes ainda pendentes. */
public record Coordenacao(String txId, String estado, String decisao, List<Alvo> participantes) {
    public Coordenacao { participantes = List.copyOf(participantes); }

    public record Alvo(int agencia, Operacao operacao, String voto, String motivo, boolean confirmou) {
        public Alvo comVoto(String voto, String motivo) { return new Alvo(agencia, operacao, voto, motivo, confirmou); }
        public Alvo confirmado() { return new Alvo(agencia, operacao, voto, motivo, true); }
    }
}
