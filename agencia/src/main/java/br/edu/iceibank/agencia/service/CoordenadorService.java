package br.edu.iceibank.agencia.service;

import br.edu.iceibank.agencia.config.AgenciaConfig;
import br.edu.iceibank.agencia.controller.dto.TransferenciaRequest;
import br.edu.iceibank.agencia.exception.ErroDeNegocio;
import br.edu.iceibank.agencia.model.Coordenacao;
import br.edu.iceibank.agencia.model.Coordenacao.Alvo;
import br.edu.iceibank.agencia.model.Participacao.Operacao;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/** Decide apenas depois dos votos; persiste antes de comunicar a decisao. */
@Service
public class CoordenadorService {
    public record Status(String decisao, String observacao, int[] vetorEnvio) {}
    public record Resumo(String txId, String resultado, List<String> motivos,
                         List<Integer> pendentesDeConfirmacao, String mensagem, String erro,
                         String tipo, int agenciaDestino, int[] timestampVetorial) {}

    private final BancoService banco;
    private final ClienteInterno cliente;
    private final Falhas falhas;
    private final EventosNuvem eventosNuvem;
    private final ExecutorService rede = Executors.newCachedThreadPool();
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private final AtomicBoolean reentregando = new AtomicBoolean();
    private final Set<String> emExecucao = ConcurrentHashMap.newKeySet();

    @Value("${iceibank.coordenador.reentrega-enabled:true}")
    private boolean reentregaHabilitada;

    public CoordenadorService(BancoService banco, ClienteInterno cliente, Falhas falhas) {
        this(banco, cliente, falhas, null);
    }

    @Autowired
    public CoordenadorService(BancoService banco, ClienteInterno cliente, Falhas falhas, EventosNuvem eventosNuvem) {
        this.banco = banco;
        this.cliente = cliente;
        this.falhas = falhas;
        this.eventosNuvem = eventosNuvem;
    }

    public void validar(TransferenciaRequest req) {
        if (req == null || req.idOrigem() == null || req.idDestino() == null
                || req.idOrigem() < 0 || req.idDestino() < 0 || req.idOrigem().equals(req.idDestino())) {
            throw ErroDeNegocio.requisicaoInvalida("Informe origem e destino validos e diferentes.");
        }
        banco.exigirValorPositivo(req.valor());
        if (banco.getLimites().transferenciaAcimaDoLimite(req.valor())) {
            throw ErroDeNegocio.requisicaoInvalida("Valor acima do limite por transferencia.");
        }
    }

    public Resumo coordenar(TransferenciaRequest req) {
        validar(req);
        String txId = UUID.randomUUID().toString();
        emExecucao.add(txId);
        try { return coordenar(txId, req); }
        finally { emExecucao.remove(txId); }
    }

    private Resumo coordenar(String txId, TransferenciaRequest req) {
        var inicial = new Coordenacao(txId, "PREPARANDO", null, List.of(
            new Alvo(AgenciaConfig.agenciaResponsavel(req.idOrigem()), new Operacao("DEBITO", req.idOrigem(), req.valor()), null, null, false),
            new Alvo(AgenciaConfig.agenciaResponsavel(req.idDestino()), new Operacao("CREDITO", req.idDestino(), req.valor()), null, null, false)));
        synchronized (banco) {
            banco.alterarEstado(() -> banco.estadoDuravel().coordenacoes.put(txId, inicial));
        }
        registrar("2PC_INICIO", Map.of("txId", txId, "idOrigem", req.idOrigem(), "idDestino", req.idDestino(), "valor", req.valor()));

        var tarefas = inicial.participantes().stream()
            .map(p -> CompletableFuture.supplyAsync(() -> pedirVoto(txId, p), rede)).toList();
        List<Alvo> votos = tarefas.stream().map(CompletableFuture::join).toList();
        falhas.falhar("coordenador-antes-de-decidir");
        String decisao = votos.stream().allMatch(p -> "SIM".equals(p.voto())) ? "COMMIT" : "ABORT";
        var decidida = new Coordenacao(txId, "DECIDIDA", decisao, votos);
        synchronized (banco) {
            banco.alterarEstado(() -> banco.estadoDuravel().coordenacoes.put(txId, decidida));
            registrar("2PC_DECISAO_" + decisao, Map.of("txId", txId));
            falhas.falhar("coordenador-apos-decidir");
        }
        if (eventosNuvem != null) eventosNuvem.publicarDecisao(decidida);
        entregarPendentes(decidida);
        return resumo(txId);
    }

    private Alvo pedirVoto(String txId, Alvo p) {
        try {
            int[] vetor = banco.getRelogio().aoEnviar();
            banco.getRegistro().registrar("2PC_PREPARAR_ENVIADO", vetor,
                Map.of("txId", txId, "para", p.agencia(), "operacao", p.operacao()));
            var r = cliente.preparar(p.agencia(), new ParticipanteService.Preparar(txId, p.operacao(), banco.getIdAgencia(), vetor));
            validarVetor(r.vetorEnvio());
            banco.getRelogio().aoReceber(r.vetorEnvio());
            if (!("SIM".equals(r.voto()) || "NAO".equals(r.voto()))) throw new IllegalArgumentException("Voto invalido");
            return p.comVoto(r.voto(), r.motivo());
        } catch (java.io.IOException | RuntimeException e) {
            registrar("2PC_VOTO_TIMEOUT", Map.of("txId", txId, "agencia", p.agencia()));
            return p.comVoto("NAO", "Agencia nao respondeu ou enviou um voto invalido.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return p.comVoto("NAO", "Consulta interrompida.");
        }
    }

    private void entregarPendentes(Coordenacao coord) {
        var tarefas = coord.participantes().stream().filter(p -> !p.confirmou()).map(Alvo::agencia).distinct()
            .map(id -> CompletableFuture.runAsync(() -> entregarDecisao(coord, id), rede)).toList();
        tarefas.forEach(CompletableFuture::join);
    }

    private void entregarDecisao(Coordenacao coord, int destino) {
        try {
            int[] vetor = banco.getRelogio().aoEnviar();
            banco.getRegistro().registrar("2PC_DECISAO_ENVIADA", vetor,
                Map.of("txId", coord.txId(), "para", destino, "decisao", coord.decisao()));
            var resposta = cliente.decidir(destino, new ParticipanteService.Decidir(coord.txId(), coord.decisao(), vetor));
            if (!resposta.ok()) return;
            validarVetor(resposta.vetorEnvio());
            banco.getRelogio().aoReceber(resposta.vetorEnvio());
            synchronized (banco) {
                Coordenacao atual = banco.estadoDuravel().coordenacoes.get(coord.txId());
                if (!"DECIDIDA".equals(atual.estado())) return;
                var participantes = atual.participantes().stream()
                    .map(p -> p.agencia() == destino ? p.confirmado() : p).toList();
                String estado = participantes.stream().allMatch(Alvo::confirmou) ? "CONCLUIDA" : "DECIDIDA";
                banco.alterarEstado(() -> banco.estadoDuravel().coordenacoes.put(coord.txId(),
                    new Coordenacao(atual.txId(), estado, atual.decisao(), participantes)));
                if ("CONCLUIDA".equals(estado)) registrar("2PC_CONCLUIDA", Map.of("txId", atual.txId(), "decisao", atual.decisao()));
            }
        } catch (java.io.IOException | RuntimeException e) {
            // A decisao permanece em disco. O worker reenvia sem inventar outra decisao.
            LoggerFactory.getLogger(getClass()).debug("Confirmacao pendente: {} na agencia {}", coord.txId(), destino);
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    @PostConstruct
    public void recuperar() {
        synchronized (banco) {
            var pendentes = banco.estadoDuravel().coordenacoes.values().stream()
                .filter(c -> "PREPARANDO".equals(c.estado())).toList();
            if (pendentes.isEmpty()) return;
            banco.alterarEstado(() -> pendentes.forEach(c -> banco.estadoDuravel().coordenacoes.put(c.txId(),
                new Coordenacao(c.txId(), "DECIDIDA", "ABORT", c.participantes()))));
            pendentes.forEach(c -> registrar("2PC_ABORTO_PRESUMIDO", Map.of("txId", c.txId())));
        }
    }

    public Status statusDe(String txId) {
        synchronized (banco) {
            Coordenacao c = banco.estadoDuravel().coordenacoes.get(txId);
            String decisao = c == null ? "ABORT" : c.decisao() == null ? "EM_ANDAMENTO" : c.decisao();
            return new Status(decisao, c == null ? "Transacao desconhecida (aborto presumido)." : null,
                banco.getRelogio().aoEnviar());
        }
    }

    public Resumo resumo(String txId) {
        synchronized (banco) {
            Coordenacao c = banco.estadoDuravel().coordenacoes.get(txId);
            var motivos = c.participantes().stream().filter(p -> !"SIM".equals(p.voto()))
                .map(p -> p.motivo() == null ? "Transacao abortada durante recuperacao." : p.motivo()).distinct().toList();
            var pendentes = c.participantes().stream().filter(p -> !p.confirmou()).map(Alvo::agencia).distinct().toList();
            String mensagem = "ABORT".equals(c.decisao()) ? "Transferencia abortada: " + String.join(" ", motivos)
                : pendentes.isEmpty() ? "Transferencia confirmada." : "COMMIT decidido; aguardando confirmacao das agencias.";
            int origem = c.participantes().get(0).agencia();
            int destino = c.participantes().get(1).agencia();
            return new Resumo(c.txId(), c.decisao(), motivos, pendentes, mensagem,
                "ABORT".equals(c.decisao()) ? mensagem : null, origem == destino ? "LOCAL" : "ENTRE_AGENCIAS",
                destino, banco.getRelogio().aoEnviar());
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void iniciarReentrega() {
        if (!reentregaHabilitada) return;
        worker.scheduleWithFixedDelay(() -> {
            try { reentregarPendentes(); }
            catch (RuntimeException e) { LoggerFactory.getLogger(getClass()).warn("Erro ao reentregar decisao do 2PC", e); }
        }, 0, 3000, TimeUnit.MILLISECONDS);
    }

    void reentregarPendentes() {
        if (!reentregando.compareAndSet(false, true)) return;
        try {
            List<Coordenacao> pendentes;
            synchronized (banco) {
                pendentes = banco.estadoDuravel().coordenacoes.values().stream()
                    .filter(c -> "DECIDIDA".equals(c.estado()) && !emExecucao.contains(c.txId())).toList();
            }
            pendentes.forEach(this::entregarPendentes);
        } finally { reentregando.set(false); }
    }

    @PreDestroy
    public void fechar() { worker.shutdownNow(); rede.shutdownNow(); }

    private void registrar(String tipo, Map<String, Object> detalhes) {
        banco.getRegistro().registrar(tipo, banco.getRelogio().eventoLocal(), detalhes);
    }

    private void validarVetor(int[] vetor) {
        if (vetor == null || vetor.length != AgenciaConfig.NUMERO_AGENCIAS || Arrays.stream(vetor).anyMatch(n -> n < 0)) {
            throw new IllegalArgumentException("Vetor recebido invalido.");
        }
    }
}
