package br.edu.iceibank.agencia.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;

/** Usa BigDecimal para nao acumular erros de arredondamento no dinheiro. */
public class Conta {
    private final int id;
    private final String nomeAluno;
    private final String loginDono;
    private BigDecimal saldo;
    private BigDecimal reservado;

    public Conta(int id, String nomeAluno, BigDecimal saldoInicial) {
        this(id, nomeAluno, saldoInicial, BigDecimal.ZERO, null);
    }

    @JsonCreator
    public Conta(@JsonProperty("id") int id, @JsonProperty("nomeAluno") String nomeAluno,
                 @JsonProperty("saldo") BigDecimal saldo, @JsonProperty("reservado") BigDecimal reservado,
                 @JsonProperty("loginDono") String loginDono) {
        this.id = id;
        this.nomeAluno = nomeAluno;
        this.saldo = saldo == null ? BigDecimal.ZERO : saldo;
        this.reservado = reservado == null ? BigDecimal.ZERO : reservado;
        this.loginDono = loginDono;
    }

    public int getId() { return id; }
    public String getNomeAluno() { return nomeAluno; }
    public String getLoginDono() { return loginDono; }
    public BigDecimal getSaldo() { return saldo; }
    public BigDecimal getReservado() { return reservado; }
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public BigDecimal getDisponivel() { return saldo.subtract(reservado); }

    public void creditar(BigDecimal valor) { saldo = saldo.add(valor); }
    public void debitar(BigDecimal valor) { saldo = saldo.subtract(valor); }
    public boolean temSaldoPara(BigDecimal valor) { return getDisponivel().compareTo(valor) >= 0; }

    public void reservar(BigDecimal valor) {
        if (valor.signum() <= 0 || !temSaldoPara(valor)) {
            throw new IllegalArgumentException("Valor invalido para reserva.");
        }
        reservado = reservado.add(valor);
    }

    public void liberarReserva(BigDecimal valor) {
        if (valor.signum() <= 0 || reservado.compareTo(valor) < 0) {
            throw new IllegalArgumentException("Reserva insuficiente.");
        }
        reservado = reservado.subtract(valor);
    }
}
