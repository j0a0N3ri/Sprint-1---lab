package br.edu.iceibank.agencia;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = "spring.rabbitmq.listener.simple.auto-startup=false")
class AgenciaApplicationTests {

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
	void contextLoads() {
	}

}
