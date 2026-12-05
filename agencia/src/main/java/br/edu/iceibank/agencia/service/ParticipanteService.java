package br.edu.iceibank.agencia.service;

import br.edu.iceibank.agencia.config.AgenciaConfig;
import br.edu.iceibank.agencia.exception.ErroDeNegocio;
import br.edu.iceibank.agencia.model.Conta;
import br.edu.iceibank.agencia.model.Participacao;
import br.edu.iceibank.agencia.model.Participacao.Operacao;
import jakarta.annotation.PreDestroy;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/** Reserva no preparo; so movimenta o saldo depois de receber a decisao. */
@Service
public class ParticipanteService {
    public record Preparar(String txId, Operacao operacao, Integer coordenador, int[] vetorEnvio) {}
    public record Decidir(String txId, String decisao, int[] vetorEnvio) {}
    public record Voto(String voto, String motivo, int[] vetorEnvio) {}
    public record Confirmacao(boolean ok, int[] vetorEnvio) {}

    private final BancoService banco;
    private final ClienteInterno cliente;
    private final Falhas falhas;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private final AtomicBoolean resolvendo = new AtomicBoolean();
    private final Set<String> avisouBloqueio = new HashSet<>();

    @Value("${iceibank.participante.resolucao-enabled:true}")
    private boolean resolucaoHabilitada;

    public ParticipanteService(BancoService banco, ClienteInterno cliente, Falhas falhas) {
        this.banco = banco;
        this.cliente = cliente;
        this.falhas = falhas;
    }

    public Voto preparar(Preparar req) {
        validarId(req.txId());
        validarVetor(req.vetorEnvio());
        Operacao op = req.operacao();
        if (op == null || !("DEBITO".equals(op.tipo()) || "CREDITO".equals(op.tipo()))
                || op.idConta() == null || op.idConta() < 0 || req.coordenador() == null
                || req.coordenador() < 0 || req.coordenador() >= AgenciaConfig.NUMERO_AGENCIAS) {
            throw ErroDeNegocio.requisicaoInvalida("Operacao ou coordenador invalido.");
        }
        banco.exigirValorPositivo(op.valor());
        synchronized (banco) {
            receberVetor(req.vetorEnvio());
            EstadoDuravel estado = banco.estadoDuravel();
            String chave = req.txId() + ":" + op.tipo();
            Participacao anterior = estado.participacoes.get(chave);
            if (anterior != null) {
                Operacao antiga = anterior.operacao();
                if (anterior.coordenador() != req.coordenador() || !antiga.idConta().equals(op.idConta())
                        || antiga.valor().compareTo(op.valor()) != 0) {
                    throw ErroDeNegocio.conflito("Transacao ja usada com outros dados.");
                }
                return voto(anterior);
            }
            if (estado.participacoes.values().stream().anyMatch(p -> p.txId().equals(req.txId())
                    && (p.coordenador() != req.coordenador() || p.operacao().valor().compareTo(op.valor()) != 0))) {
                throw ErroDeNegocio.conflito("As operacoes da transacao precisam do mesmo coordenador e valor.");
            }
            String decisaoAnterior = estado.decisoesParticipante.get(req.txId());
            if ("COMMIT".equals(decisaoAnterior)) {
                throw ErroDeNegocio.conflito("Transacao ja concluida; nao pode receber nova operacao.");
            }
            Conta conta = estado.contas.get(op.idConta());
            String motivo = null;
            if ("ABORT".equals(decisaoAnterior)) motivo = "Transacao ja abortada.";
            else if (conta == null) motivo = "Conta nao encontrada nesta agencia.";
            else if ("DEBITO".equals(op.tipo()) && !conta.temSaldoPara(op.valor())) motivo = "Saldo insuficiente.";
            Participacao participacao = new Participacao(req.txId(), req.coordenador(), op,
                motivo == null ? "PREPARADO" : "ABORTADO", motivo);
            banco.alterarEstado(() -> {
                if ("PREPARADO".equals(participacao.estado()) && "DEBITO".equals(op.tipo())) conta.reservar(op.valor());
                estado.participacoes.put(chave, participacao);
            });
            registrar(motivo == null ? "2PC_VOTO_SIM" : "2PC_VOTO_NAO",
                Map.of("txId", req.txId(), "operacao", op, "motivo", motivo == null ? "" : motivo));
            if (motivo == null) falhas.falhar("participante-apos-votar");
            return voto(participacao);
        }
    }

    private Voto voto(Participacao p) {
        return new Voto("ABORTADO".equals(p.estado()) ? "NAO" : "SIM", p.motivo(), banco.getRelogio().aoEnviar());
    }

    public Confirmacao decidir(Decidir req) {
        validarId(req.txId());
        validarVetor(req.vetorEnvio());
        if (!("COMMIT".equals(req.decisao()) || "ABORT".equals(req.decisao()))) {
            throw ErroDeNegocio.requisicaoInvalida("Decisao deve ser COMMIT ou ABORT.");
        }
        synchronized (banco) {
            receberVetor(req.vetorEnvio());
            EstadoDuravel estado = banco.estadoDuravel();
            String anterior = estado.decisoesParticipante.get(req.txId());
            if (anterior != null) {
                if (!anterior.equals(req.decisao())) throw ErroDeNegocio.conflito("Decisao contradiz a transacao concluida.");
                return confirmar();
            }
            List<Participacao> minhas = estado.participacoes.values().stream()
                .filter(p -> p.txId().equals(req.txId())).toList();
            if ("COMMIT".equals(req.decisao()) && (minhas.isEmpty()
                    || minhas.stream().anyMatch(p -> "ABORTADO".equals(p.estado())))) {
                throw ErroDeNegocio.conflito("COMMIT exige uma transacao conhecida com voto SIM.");
            }
            falhas.falhar("participante-antes-de-aplicar");
            banco.alterarEstado(() -> {
                for (Participacao p : minhas) {
                    if (!"PREPARADO".equals(p.estado())) continue;
                    Operacao op = p.operacao();
                    Conta conta = banco.buscarConta(op.idConta());
                    if ("COMMIT".equals(req.decisao())) {
                        if ("DEBITO".equals(op.tipo())) {
                            conta.liberarReserva(op.valor());
                            conta.debitar(op.valor());
                        } else conta.creditar(op.valor());
                    } else if ("DEBITO".equals(op.tipo())) conta.liberarReserva(op.valor());
                    estado.participacoes.put(p.txId() + ":" + op.tipo(),
                        p.comEstado("COMMIT".equals(req.decisao()) ? "COMMITADO" : "ABORTADO"));
                }
                // Uma decisao atrasada nunca volta para PREPARADO, mesmo apos reiniciar.
                estado.decisoesParticipante.put(req.txId(), req.decisao());
            });
            for (Participacao p : minhas) {
                if ("PREPARADO".equals(p.estado())) registrar("2PC_" + req.decisao() + "_APLICADO",
                    Map.of("txId", req.txId(), "tipo", p.operacao().tipo(), "valor", p.operacao().valor()));
            }
            return confirmar();
        }
    }

    private Confirmacao confirmar() { return new Confirmacao(true, banco.getRelogio().aoEnviar()); }

    @EventListener(ApplicationReadyEvent.class)
    public void iniciarResolucao() {
        if (!resolucaoHabilitada) return;
        worker.scheduleWithFixedDelay(() -> {
            try { resolverEmDuvida(); }
            catch (RuntimeException e) { LoggerFactory.getLogger(getClass()).warn("Erro na resolucao do 2PC", e); }
        }, 0, 3000, TimeUnit.MILLISECONDS);
    }

    void resolverEmDuvida() {
        if (!resolvendo.compareAndSet(false, true)) return;
        try {
            Map<String, Integer> pendentes = new LinkedHashMap<>();
            synchronized (banco) {
                banco.estadoDuravel().participacoes.values().stream()
                    .filter(p -> "PREPARADO".equals(p.estado()))
                    .forEach(p -> pendentes.put(p.txId(), p.coordenador()));
            }
            for (var p : pendentes.entrySet()) {
                try {
                    // Consulta fora do bloqueio do banco: a coordenadora pode ser esta agencia.
                    var status = cliente.consultarStatus(p.getValue(), p.getKey());
                    if ("COMMIT".equals(status.decisao()) || "ABORT".equals(status.decisao())) {
                        decidir(new Decidir(p.getKey(), status.decisao(), status.vetorEnvio()));
                        registrar("2PC_RESOLVIDA_POR_CONSULTA", Map.of("txId", p.getKey(), "decisao", status.decisao()));
                        avisouBloqueio.remove(p.getKey());
                    } else {
                        synchronized (banco) {
                            validarVetor(status.vetorEnvio());
                            receberVetor(status.vetorEnvio());
                        }
                    }
                } catch (java.io.IOException e) {
                    if (avisouBloqueio.add(p.getKey())) registrar("2PC_BLOQUEADA_AGUARDANDO_COORDENADOR",
                        Map.of("txId", p.getKey(), "coordenador", p.getValue()));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        } finally { resolvendo.set(false); }
    }

    @PreDestroy
    public void fechar() { worker.shutdownNow(); }

    private void registrar(String tipo, Map<String, Object> detalhes) {
        banco.getRegistro().registrar(tipo, banco.getRelogio().eventoLocal(), detalhes);
    }

    private void receberVetor(int[] vetor) { if (vetor != null) banco.getRelogio().aoReceber(vetor); }

    private void validarId(String txId) {
        if (txId == null || !txId.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")) {
            throw ErroDeNegocio.requisicaoInvalida("Informe txId com ate 128 letras, numeros, hifen ou sublinhado, iniciando por letra ou numero.");
        }
    }

    private void validarVetor(int[] vetor) {
        if (vetor != null && (vetor.length != AgenciaConfig.NUMERO_AGENCIAS || Arrays.stream(vetor).anyMatch(n -> n < 0))) {
            throw ErroDeNegocio.requisicaoInvalida("Vetor recebido invalido.");
        }
    }
}
