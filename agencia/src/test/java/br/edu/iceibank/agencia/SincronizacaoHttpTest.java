package br.edu.iceibank.agencia;

import jakarta.servlet.Filter;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
    "spring.rabbitmq.listener.simple.auto-startup=false", "iceibank.bully.enabled=false"
})
class SincronizacaoHttpTest {
    @Autowired WebApplicationContext context;
    @Autowired ObjectMapper json;

    @org.springframework.test.context.DynamicPropertySource
    static void configurarTeste(org.springframework.test.context.DynamicPropertyRegistry registro) throws java.io.IOException {
        java.nio.file.Path pasta = java.nio.file.Files.createTempDirectory("iceibank-teste-");
        registro.add("iceibank.data-dir", pasta::toString);
        registro.add("iceibank.token-interno", () -> "segredo-interno-dos-testes");
        registro.add("iceibank.bully.enabled", () -> "false");
        registro.add("iceibank.participante.resolucao-enabled", () -> "false");
        registro.add("iceibank.coordenador.reentrega-enabled", () -> "false");
    }

    @Test
    void participanteExigeSegredoValidaOperacaoERespeitaIdempotencia() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context)
            .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
        var usuario = mvc.perform(post("/auth/login").contentType("application/json")
            .content("{\"login\":\"ana\",\"senha\":\"senha123\"}"))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String jwt = "Bearer " + json.readTree(usuario).get("token").asString();
        String segredo = "segredo-interno-dos-testes";
        mvc.perform(post("/contas").header("Authorization", jwt).contentType("application/json")
            .content("{\"id\":93,\"nomeAluno\":\"Ana\",\"saldoInicial\":1000}"))
            .andExpect(status().isCreated());
        String preparo = "{\"txId\":\"http-2pc\",\"coordenador\":2,\"operacao\":{\"tipo\":\"DEBITO\",\"idConta\":93,\"valor\":100}}";
        mvc.perform(post("/2pc/preparar").contentType("application/json").content(preparo))
            .andExpect(status().isUnauthorized());
        mvc.perform(post("/2pc/preparar").header("x-token-interno", segredo)
            .contentType("application/json").content(preparo.replace("DEBITO", "INVALIDO")))
            .andExpect(status().isBadRequest());
        mvc.perform(post("/2pc/preparar").header("x-token-interno", segredo)
            .contentType("application/json").content(preparo))
            .andExpect(status().isOk()).andExpect(jsonPath("$.voto").value("SIM"));
        mvc.perform(get("/contas/93").header("Authorization", jwt))
            .andExpect(jsonPath("$.saldo").value(1000)).andExpect(jsonPath("$.reservado").value(100));
        for (int i = 0; i < 2; i++) {
            mvc.perform(post("/2pc/decidir").header("x-token-interno", segredo)
                .contentType("application/json").content("{\"txId\":\"http-2pc\",\"decisao\":\"COMMIT\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ok").value(true));
        }
        mvc.perform(get("/contas/93").header("Authorization", jwt))
            .andExpect(jsonPath("$.saldo").value(900)).andExpect(jsonPath("$.reservado").value(0));
        mvc.perform(post("/2pc/decidir").header("x-token-interno", segredo)
            .contentType("application/json").content("{\"txId\":\"http-2pc\",\"decisao\":\"ABORT\"}"))
            .andExpect(status().isConflict());
        mvc.perform(get("/2pc/status/nao-coordenada").header("x-token-interno", segredo))
            .andExpect(status().isOk()).andExpect(jsonPath("$.decisao").value("ABORT"));
    }

    @Test
    void protegeRotasInternasSemFecharConsultaPublicaDaLider() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context)
            .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
        mvc.perform(get("/2pc/transacoes")).andExpect(status().isUnauthorized());
        mvc.perform(get("/2pc/transacoes").header("x-token-interno", "errado"))
            .andExpect(status().isUnauthorized());
        mvc.perform(get("/2pc/transacoes").header("x-token-interno", "segredo-interno-dos-testes"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.idAgencia").value(0));
        mvc.perform(post("/bully/eleicao").contentType("application/json")
                .content("{\"origemId\":0,\"vetorEnvio\":[0,0,0]}"))
            .andExpect(status().isUnauthorized());
        mvc.perform(post("/bully/coordenador").contentType("application/json")
                .content("{\"liderId\":2,\"vetorEnvio\":[0,0,1]}")
                .header("x-token-interno", "segredo-interno-dos-testes"))
            .andExpect(status().isOk());
        mvc.perform(get("/bully/lider")).andExpect(status().isOk());
        mvc.perform(get("/contas").header("x-token-interno", "segredo-interno-dos-testes"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void consultaSaudeSemLoginMasMantemContasProtegidas() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context)
            .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();

        mvc.perform(get("/saude"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("OK"))
            .andExpect(jsonPath("$.idAgencia").value(0));
        mvc.perform(get("/contas")).andExpect(status().isUnauthorized());
        mvc.perform(post("/saude")).andExpect(status().isUnauthorized());
    }

    @Test
    void rejeitaVetorAntigoEAplicaUmaVezComVetorAtual() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context)
            .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
        String login = mvc.perform(post("/auth/login").contentType("application/json")
                .content("""
                    {"login":"ana","senha":"senha123"}
                    """))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String token = "Bearer " + json.readTree(login).get("token").asText();

        mvc.perform(post("/contas").header("Authorization", token).contentType("application/json")
                .content("""
                    {"id":90,"nomeAluno":"Ana","saldoInicial":100}
                    """))
            .andExpect(status().isCreated());
        var leitura = mvc.perform(get("/contas/90").header("Authorization", token))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        mvc.perform(post("/contas/90/depositar").header("Authorization", token)
                .contentType("application/json").content("{\"valor\":25}"))
            .andExpect(status().isOk());
        UUID operacaoId = UUID.randomUUID();
        var vetorAntigo = json.readTree(leitura).get("vetorAtual");
        var caminho = "/contas/90/sincronizar";
        var conflito = mvc.perform(post(caminho).header("Authorization", token).contentType("application/json")
                .content(json.writeValueAsString(Map.of("tipo", "DEPOSITO", "valor", 10,
                    "vetorConhecido", vetorAntigo, "operacaoId", operacaoId))))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.contaAtual.saldo").value(125))
            .andReturn().getResponse().getContentAsString();

        var vetorAtual = json.readTree(conflito).get("vetorAtual");
        var operacao = json.writeValueAsString(Map.of("tipo", "DEPOSITO", "valor", 10,
            "vetorConhecido", vetorAtual, "operacaoId", operacaoId));
        mvc.perform(post(caminho).header("Authorization", token).contentType("application/json").content(operacao))
            .andExpect(status().isOk()).andExpect(jsonPath("$.saldo").value(135));
        mvc.perform(post(caminho).header("Authorization", token).contentType("application/json").content(operacao))
            .andExpect(status().isOk()).andExpect(jsonPath("$.saldo").value(135));
        mvc.perform(post(caminho).contentType("application/json").content(operacao))
            .andExpect(status().isUnauthorized());
        mvc.perform(get("/bully/lider")).andExpect(status().isOk())
            .andExpect(jsonPath("$.idAgencia").value(0));
        System.out.println("HTTP 409 verificado pelo MockMvc: " + conflito);
    }
}
