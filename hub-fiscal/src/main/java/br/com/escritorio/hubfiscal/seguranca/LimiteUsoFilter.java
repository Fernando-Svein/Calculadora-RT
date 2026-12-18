package br.com.escritorio.hubfiscal.seguranca;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import br.com.escritorio.hubfiscal.config.HubProperties;
import br.com.escritorio.hubfiscal.infra.AlertaService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Limite de uso por usuário nas operações que custam processamento: lotes (classificação, auditoria, importação no
 * simulador), geração de planilhas e PDFs, chamadas às calculadoras (proxy e validação de XML) e consultas de CNPJ
 * em serviços externos (que bloqueiam o IP do servidor quando recebem consultas demais). Sem ele, um usuário (ou uma sessão
 * roubada) podia enfileirar lotes de 600 MB sem parar e travar o hub para todos. Ao passar do limite: HTTP 429 com
 * a hora de tentar de novo, e um aviso em {@link AlertaService}.
 */
class LimiteUsoFilter extends OncePerRequestFilter {

    enum Categoria {
        LOTES("processamentos em lote", Duration.ofMinutes(10)),
        ARQUIVOS("planilhas e relatórios", Duration.ofMinutes(10)),
        CALCULOS("cálculos nas calculadoras", Duration.ofMinutes(1)),
        CONSULTAS("consultas de CNPJ", Duration.ofMinutes(10));

        final String descricao;
        final Duration janela;

        Categoria(String descricao, Duration janela) {
            this.descricao = descricao;
            this.janela = janela;
        }
    }

    private record Contagem(Instant inicio, int quantidade) {
    }

    private final HubProperties.Limites limites;
    private final AlertaService alertas;
    private final Map<String, Contagem> contagens = new ConcurrentHashMap<>();

    LimiteUsoFilter(HubProperties props, AlertaService alertas) {
        this.limites = props.limites();
        this.alertas = alertas;
    }

    /** Categoria da requisição (ou null quando não é limitada). {@code caminho} deve ser o canônico. */
    static Categoria categoria(String metodo, String caminho) {
        String c = caminho.toLowerCase(Locale.ROOT);
        if ("POST".equals(metodo) && (c.equals("/hub/lote/classificacao") || c.equals("/hub/lote/auditoria")
                || c.equals("/hub/simulador/importar") || c.equals("/hub/projecao/importar")
                || c.startsWith("/hub/projecao/") && c.endsWith("/calcular"))) {
            return Categoria.LOTES;
        }
        if (("GET".equals(metodo) && (c.startsWith("/hub/lote/") || c.startsWith("/hub/projecao/"))
                && (c.endsWith("/excel") || c.endsWith("/parametrizacao") || c.endsWith("/pdf")))
                || ("POST".equals(metodo) && (c.equals("/hub/excel") || c.equals("/hub/relatorio/pdf")
                        || c.equals("/hub/pgdas/extrato")))) {
            return Categoria.ARQUIVOS;
        }
        if (c.startsWith("/proxy/") || ("POST".equals(metodo) && c.equals("/hub/xml/validar"))) {
            return Categoria.CALCULOS;
        }
        if (("GET".equals(metodo) && c.startsWith("/hub/empresas/consulta-cnpj/"))
                || ("POST".equals(metodo) && c.startsWith("/hub/empresas/encontradas/"))) {
            return Categoria.CONSULTAS; // a confirmação das empresas encontradas consulta cada CNPJ
        }
        return null;
    }

    int limite(Categoria c) {
        return switch (c) {
            case LOTES -> limites.lotes();
            case ARQUIVOS -> limites.arquivos();
            case CALCULOS -> limites.calculos();
            case CONSULTAS -> limites.consultas();
        };
    }

    /**
     * Uso recusado: quando a janela libera e se é a primeira recusa da janela (só ela gera o alerta; antes cada pedido
     * recusado escrevia uma linha de alerta, e um script insistindo enchia o log com dezenas de milhares por minuto).
     */
    record Recusa(Instant libera, boolean primeira) {
    }

    /** Conta mais um uso; devolve a recusa, ou null se ainda está dentro do limite. */
    Recusa registrar(String usuario, Categoria cat, Instant agora) {
        if (contagens.size() > 2000) {
            limpar();
        }
        Contagem n = contagens.compute(usuario + "|" + cat, (k, c) -> c == null || agora.isAfter(c.inicio().plus(cat.janela))
                ? new Contagem(agora, 1) : new Contagem(c.inicio(), c.quantidade() + 1));
        return n.quantidade() > limite(cat) ? new Recusa(n.inicio().plus(cat.janela), n.quantidade() == limite(cat) + 1) : null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse resp, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        Categoria cat = auth != null && auth.getPrincipal() instanceof UsuarioSessao
                ? categoria(req.getMethod(), Ferramentas.caminhoCanonico(req)) : null;
        if (cat != null) {
            UsuarioSessao s = (UsuarioSessao) auth.getPrincipal();
            Recusa recusa = registrar(String.valueOf(s.id()), cat, Instant.now());
            if (recusa != null) {
                long seg = Math.max(1, Duration.between(Instant.now(), recusa.libera()).toSeconds());
                if (recusa.primeira()) {
                    alertas.avisar("Limite de uso atingido",
                            "o usuário \"" + s.login() + "\" passou de " + limite(cat) + " " + cat.descricao + " em "
                                    + cat.janela.toMinutes() + " minuto(s) (pedido de " + req.getRemoteAddr()
                                    + "); os demais pedidos até liberar são recusados sem novo aviso.");
                }
                resp.setHeader("Retry-After", String.valueOf(seg));
                SegurancaConfig.json(resp, 429, "Limite de uso atingido", "Muitos " + cat.descricao
                        + " em pouco tempo. Aguarde " + (seg >= 60 ? (seg / 60 + 1) + " minuto(s)" : seg + " segundo(s)")
                        + " e tente de novo.", "LIMITE_USO");
                return;
            }
        }
        chain.doFilter(req, resp);
    }

    /** Remove janelas vencidas (quando o mapa cresce: usuários de muitas sessões ao longo do dia). */
    void limpar() {
        Instant agora = Instant.now();
        contagens.entrySet().removeIf(e -> agora.isAfter(e.getValue().inicio().plus(Duration.ofMinutes(10))));
    }
}
