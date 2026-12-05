package br.edu.iceibank.agencia.config;

import br.edu.iceibank.agencia.security.JwtFiltro;
import br.edu.iceibank.agencia.security.AutenticacaoInterna;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

/**
 * Separa o acesso publico, o JWT bancario e o segredo das chamadas internas.
 *
 * Login, saude e consulta de lider sao publicos. Bully POST e 2PC usam o token
 * interno. As operacoes bancarias continuam exigindo JWT de usuario.
 *
 * A sessao e STATELESS: o servidor nao guarda nada entre requisicoes. Toda a identidade vem
 * do token, a cada chamada. E o que permite as 3 agencias aceitarem o mesmo token sem
 * compartilhar memoria nem consultar um banco de sessoes.
 */
@Configuration
public class SecurityConfig {

    private final JwtFiltro jwtFiltro;

    public SecurityConfig(JwtFiltro jwtFiltro) {
        this.jwtFiltro = jwtFiltro;
    }

    @Bean
    public SecurityFilterChain filtros(HttpSecurity http,
            @Value("${iceibank.token-interno}") String tokenInterno) throws Exception {
        http
            // Sem CSRF: API REST sem cookie de sessao. O ataque que o token CSRF previne
            // depende de o navegador anexar credencial sozinho, e aqui o token vai
            // explicitamente no cabecalho Authorization, por codigo nosso.
            .csrf(csrf -> csrf.disable())
            .cors(cors -> cors.configurationSource(configuracaoCors()))
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(req -> req
                .requestMatchers(HttpMethod.POST, "/auth/login").permitAll()
                .requestMatchers(HttpMethod.GET, "/saude").permitAll()
                .requestMatchers(HttpMethod.POST, "/bully/eleicao", "/bully/coordenador").permitAll()
                .requestMatchers(HttpMethod.GET, "/bully/lider").permitAll()
                // O filtro interno verifica o segredo antes destas rotas serem liberadas.
                .requestMatchers("/2pc", "/2pc/**").permitAll()
                .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                .anyRequest().hasRole("USUARIO"))
            .exceptionHandling(e -> e
                .authenticationEntryPoint((req, res, ex) -> responder(res, 401,
                    "Token ausente, invalido ou expirado."))
                .accessDeniedHandler((req, res, ex) -> responder(res, 403,
                    "Token valido, mas sem permissao para esta operacao.")))
            .addFilterBefore(jwtFiltro, UsernamePasswordAuthenticationFilter.class)
            .addFilterBefore(new AutenticacaoInterna(tokenInterno), JwtFiltro.class);

        return http.build();
    }

    /** Mantem o formato de erro { "erro": "..." } usado no resto da API. */
    private void responder(jakarta.servlet.http.HttpServletResponse res, int status, String mensagem)
            throws java.io.IOException {
        res.setStatus(status);
        res.setContentType(MediaType.APPLICATION_JSON_VALUE);
        res.setCharacterEncoding("UTF-8");
        res.getWriter().write("{\"erro\":\"" + mensagem + "\"}");
    }

    /**
     * O frontend (Parte G) roda em outra origem que nao a da API, entao o navegador exige CORS.
     * Em producao a lista de origens seria restrita; aqui e aberta porque tudo roda em localhost.
     */
    @Bean
    public UrlBasedCorsConfigurationSource configuracaoCors() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOriginPatterns(List.of("*"));
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));

        UrlBasedCorsConfigurationSource fonte = new UrlBasedCorsConfigurationSource();
        fonte.registerCorsConfiguration("/**", config);
        return fonte;
    }
}
