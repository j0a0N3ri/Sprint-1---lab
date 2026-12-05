package br.edu.iceibank.agencia.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.web.filter.OncePerRequestFilter;

/** Somente agencias com o segredo compartilhado podem chamar Bully e 2PC. */
public class AutenticacaoInterna extends OncePerRequestFilter {
    private final byte[] token;

    public AutenticacaoInterna(String token) {
        if (token == null || token.isBlank()) {
            throw new IllegalArgumentException("Defina TOKEN_INTERNO antes de iniciar a agencia.");
        }
        this.token = token.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest req) {
        String rota = req.getRequestURI();
        boolean protocolo = rota.equals("/2pc") || rota.startsWith("/2pc/");
        boolean bully = "POST".equals(req.getMethod())
            && (rota.equals("/bully/eleicao") || rota.equals("/bully/coordenador"));
        return !protocolo && !bully;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String recebido = req.getHeader("x-token-interno");
        if (recebido == null || !MessageDigest.isEqual(token, recebido.getBytes(StandardCharsets.UTF_8))) {
            res.setStatus(401);
            res.setContentType("application/json");
            res.setCharacterEncoding("UTF-8");
            res.getWriter().write("{\"erro\":\"Token interno ausente ou invalido.\"}");
            return;
        }
        chain.doFilter(req, res);
    }
}
