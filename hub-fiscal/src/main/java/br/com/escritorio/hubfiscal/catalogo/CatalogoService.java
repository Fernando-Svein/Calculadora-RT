package br.com.escritorio.hubfiscal.catalogo;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import br.com.escritorio.hubfiscal.catalogo.BaseOficial.Nomenclatura;
import br.com.escritorio.hubfiscal.catalogo.BaseOficial.Tipo;
import br.com.escritorio.hubfiscal.catalogo.BaseOficial.Vinculo;
import br.com.escritorio.hubfiscal.catalogo.Candidata.Categoria;
import br.com.escritorio.hubfiscal.config.ErroHandler.ErroNegocio;
import br.com.escritorio.hubfiscal.infra.Api;
import br.com.escritorio.hubfiscal.infra.ApiReceitaClient;
import br.com.escritorio.hubfiscal.infra.ApiResposta;
import br.com.escritorio.hubfiscal.infra.CacheLimitado;
import br.com.escritorio.hubfiscal.infra.EndpointsReceita;
import br.com.escritorio.hubfiscal.infra.J;

/**
 * Catálogo tributário: classificações (cClassTrib), fundamentação legal e
 * análise de NCM/NBS. Combina as APIs oficiais (tabelas e descrições) com o
 * banco oficial (vínculos por anexo). Resultados ficam em cache por data,
 * pois a base é somente leitura.
 */
@Service
public class CatalogoService {

    /**
     * Palavras que indicam que um benefício depende do adquirente, da região ou
     * de um regime, e não só do produto (heurística para ordenar a sugestão).
     */
    private static final Pattern CONDICIONAL = Pattern.compile(
            "(?i)administra[cç][aã]o p[uú]blica|[oó]rg[aã]os|emerg[eê]ncia|produtor rural|\\bZFM\\b|zona franca|"
                    + "livre com[eé]rcio|incentivad|motorista|cooperativ|regime|repetro|projetos|\\bEAC\\b|"
                    + "importa[cç][aã]o|adquirid[oa]s por|soberania|reabilita|autônomo|aut[oô]nomo|nanoempreendedor");

    /**
     * Prefixos de NCM de combustíveis do regime monofásico (gasolina, diesel, querosene, GLP/GN, etanol, biodiesel).
     * A base oficial não vincula combustíveis a NCM, por isso a lista é mantida aqui para emitir o alerta.
     */
    private static final List<String> COMBUSTIVEIS = List.of("271012", "271019", "271020", "2711", "220710", "220720",
            "3826");

    private final ApiReceitaClient api;
    private final BaseOficial base;

    // Caches com limite (ver CacheLimitado). Tabelas por data: poucas datas em uso ao mesmo tempo (a de hoje e as
    // vigências simuladas); por código: os NCM/NBS do movimento de alguns clientes.
    private static final int DATAS_EM_CACHE = 24;
    private static final int CODIGOS_EM_CACHE = 20_000;
    private final CacheLimitado<String, Map<String, Map<String, Object>>> cacheClassificacoes = new CacheLimitado<>(DATAS_EM_CACHE);
    private final CacheLimitado<String, Map<String, String>> cacheFundamentacao = new CacheLimitado<>(DATAS_EM_CACHE);
    private final CacheLimitado<String, Set<String>> cacheComAnexo = new CacheLimitado<>(DATAS_EM_CACHE * 2);
    private final CacheLimitado<String, AnaliseNomenclatura> cacheAnalise = new CacheLimitado<>(CODIGOS_EM_CACHE);
    private final CacheLimitado<String, Map<String, Object>> cacheNcmApi = new CacheLimitado<>(CODIGOS_EM_CACHE);
    private final CacheLimitado<String, Set<String>> cacheComuns = new CacheLimitado<>(DATAS_EM_CACHE * 3);

    /** Início dos textos que são orientação do próprio hub (não vêm das tabelas nem do cálculo da Receita). */
    public static final String ORIENTACAO_HUB = "Orientação do hub (não vem da Receita): ";

    /** Sigla do documento na API de dados abertos, pelo modelo. */
    private static final Map<Integer, String> SIGLAS_DFE = Map.of(55, "NFe", 65, "NFCe", 91, "NFSe");
    /**
     * Atores da venda comum (ids de {@code /dados-abertos/ator/grupos}): fornecedor contribuinte do regime regular
     * vendendo a contribuinte do regime regular (22) ou a pessoa física não contribuinte (56).
     */
    private static final int ATOR_REGIME_REGULAR = 22;
    private static final int ATOR_PESSOA_FISICA = 56;

    public CatalogoService(ApiReceitaClient api, BaseOficial base) {
        this.api = api;
        this.base = base;
    }

    /** Versão da calculadora e da base vista na última verificação ({@code versaoApp/versaoDb}). */
    private volatile String versaoVista;

    /** Versão da calculadora e da base ({@code versaoApp/versaoDb}) vista na última verificação; null antes da primeira. */
    public String versaoDaBase() {
        return versaoVista;
    }

    /**
     * Limpa os caches quando a calculadora passa a responder com outra versão da base. Antes a limpeza era às 03:00,
     * a mesma hora da atualização: se o hub consultasse a calculadora antes de a base nova subir, guardava as tabelas
     * antigas até o dia seguinte.
     */
    @Scheduled(fixedDelay = 5 * 60 * 1000, initialDelay = 60 * 1000)
    public void conferirVersaoDaBase() {
        ApiResposta r = api.get(Api.RG, EndpointsReceita.RG_VERSAO);
        if (!r.ok()) {
            return; // calculadora fora do ar (ex.: no meio da atualização): confere na próxima rodada
        }
        Object v = api.json(r);
        String versao = J.str(v, "versaoApp") + "/" + J.str(v, "versaoDb");
        if (versaoVista != null && !versaoVista.equals(versao)) {
            limparCaches();
        }
        versaoVista = versao;
    }

    public void limparCaches() {
        cacheClassificacoes.clear();
        cacheFundamentacao.clear();
        cacheComAnexo.clear();
        cacheAnalise.clear();
        cacheNcmApi.clear();
        cacheComuns.clear();
    }

    /**
     * cClassTrib que a API oficial ({@code por-atores}) admite numa venda comum no documento {@code tipoDfe}: fornecedor
     * do regime regular para contribuinte do regime regular ou para pessoa física. Os que ficam de fora dependem de
     * quem vende ou de quem compra (produtor rural, administração pública, setor específico...). Null quando o modelo
     * não tem sigla conhecida.
     */
    public Set<String> classificacoesComuns(Integer tipoDfe, LocalDate data) {
        String sigla = tipoDfe == null ? null : SIGLAS_DFE.get(tipoDfe);
        if (sigla == null) {
            return null;
        }
        return cacheComuns.computeIfAbsent(sigla + "|" + data, k -> {
            Set<String> s = new java.util.HashSet<>();
            for (int adquirente : new int[] { ATOR_REGIME_REGULAR, ATOR_PESSOA_FISICA }) {
                ApiResposta r = api.get(Api.RG, EndpointsReceita.RG_CLASSIFICACOES_POR_ATORES + "?data=" + data
                        + "&siglaDfe=" + sigla + "&fornecedor=" + ATOR_REGIME_REGULAR + "&adquirente=" + adquirente);
                if (!r.ok()) {
                    throw new ErroNegocio("Não foi possível obter as classificações por atores da calculadora oficial: "
                            + J.str(api.json(r), "detail"));
                }
                api.jsonLista(r).forEach(o -> s.add(J.str(o, "codigo")));
            }
            return Set.copyOf(s);
        });
    }

    // ------------------------------------------------------------------ tabelas

    /** Todas as classificações CBS/IBS vigentes na data, por código. */
    public Map<String, Map<String, Object>> classificacoes(LocalDate data) {
        return cacheClassificacoes.computeIfAbsent(data.toString(), k -> {
            ApiResposta r = api.get(Api.RG, EndpointsReceita.RG_CLASSIFICACOES_CBS_IBS + "?data=" + k);
            if (!r.ok()) {
                throw new ErroNegocio("Não foi possível obter a tabela de classificações da calculadora oficial: "
                        + J.str(api.json(r), "detail"));
            }
            Map<String, Map<String, Object>> m = new LinkedHashMap<>();
            for (Object o : api.jsonLista(r)) {
                m.put(J.str(o, "codigo"), J.map(o));
            }
            return m;
        });
    }

    /** Fundamentação legal resumida por cClassTrib. */
    public Map<String, String> fundamentacoes(LocalDate data) {
        return cacheFundamentacao.computeIfAbsent(data.toString(), k -> {
            ApiResposta r = api.get(Api.RG, EndpointsReceita.RG_FUNDAMENTACOES + "?data=" + k);
            if (!r.ok()) {
                // antes uma falha guardava a lista vazia no cache e as fundamentações sumiam até a limpeza
                throw new ErroNegocio("Não foi possível obter a fundamentação legal da calculadora oficial: "
                        + J.str(api.json(r), "detail"));
            }
            Map<String, String> m = new LinkedHashMap<>();
            for (Object o : api.jsonLista(r)) {
                String cod = J.str(o, "codigoClassificacaoTributaria");
                String texto = J.str(o, "textoCurto");
                String detalhe = J.str(o, "texto");
                String valor = texto == null ? "" : texto;
                if (detalhe != null && !detalhe.isBlank() && !detalhe.equalsIgnoreCase(valor)) {
                    valor += (valor.isEmpty() ? "" : " - ") + detalhe;
                }
                m.merge(cod, valor, (a, b) -> a.contains(b) ? a : a + "; " + b);
            }
            return m;
        });
    }

    private Set<String> comAnexo(Tipo t, LocalDate data) {
        return cacheComAnexo.computeIfAbsent(t + "|" + data, k -> base.classificacoesComAnexo(t, data));
    }

    /** A classificação possui anexo (lista fechada de NCM/NBS) vigente para o tipo? */
    public boolean temAnexo(Tipo t, String cClassTrib, LocalDate data) {
        return comAnexo(t, data).contains(cClassTrib);
    }

    /** Dados do NCM na API oficial (inclui sujeição ao Imposto Seletivo); vazio se a API recusar. */
    private Map<String, Object> ncmApi(String ncm, LocalDate data) {
        return cacheNcmApi.computeIfAbsent(ncm + "|" + data, k -> {
            ApiResposta r = api.get(Api.RG, EndpointsReceita.RG_NCM + "?ncm=" + ncm + "&data=" + data);
            return r.ok() ? api.jsonObjeto(r) : Map.of();
        });
    }

    // ------------------------------------------------------------------ análise

    /**
     * Descrição oficial de NCM (8 dígitos) ou NBS (9 dígitos) na data, com cache durante o uso da função
     * (relatórios agrupados por NCM consultam o mesmo código várias vezes). null quando não existe na base.
     */
    public java.util.function.Function<String, String> descricoesNomenclatura(LocalDate data) {
        Map<String, java.util.Optional<String>> cache = new java.util.HashMap<>();
        return codigo -> cache.computeIfAbsent(codigo, c -> {
            Tipo t = c.length() == 8 ? Tipo.NCM : c.length() == 9 ? Tipo.NBS : null;
            if (t == null || !base.disponivel()) {
                return java.util.Optional.empty();
            }
            try {
                // posição (4 dígitos, nomeia o produto: "Arroz") + último nível ("Polido ou brunido"): só o último
                // não diz qual é o produto, e a hierarquia inteira fica longa demais para uma tabela
                return base.nomenclatura(t, c, data).map(n -> {
                    String completa = n.descricaoCompleta();
                    if (completa == null || !completa.contains(" › ")) {
                        return n.descricao();
                    }
                    String[] niveis = completa.split(" › ");
                    String posicao = niveis[Math.min(1, niveis.length - 1)].replaceAll("[.;:]+$", "").trim();
                    String ultimo = niveis[niveis.length - 1].trim();
                    return niveis.length <= 2 || posicao.equals(ultimo) ? ultimo : posicao + " – " + ultimo;
                });
            } catch (RuntimeException e) {
                return java.util.Optional.empty();
            }
        }).orElse(null);
    }

    /**
     * Analisa um NCM (8 dígitos) ou NBS (9 dígitos) e devolve as classificações
     * candidatas, em ordem de prioridade.
     *
     * @param tipoDfe modelo do documento (55, 65, 91...) ou null para não filtrar
     */
    public AnaliseNomenclatura analisar(Tipo tipo, String codigoBruto, LocalDate data, Integer tipoDfe) {
        String codigo = codigoBruto == null ? "" : codigoBruto.replaceAll("\\D", "");
        String chave = tipo + "|" + codigo + "|" + data + "|" + tipoDfe;
        AnaliseNomenclatura cache = cacheAnalise.get(chave);
        if (cache != null) {
            return cache;
        }
        AnaliseNomenclatura a = analisarSemCache(tipo, codigo, data, tipoDfe);
        cacheAnalise.put(chave, a);
        return a;
    }

    private AnaliseNomenclatura analisarSemCache(Tipo tipo, String codigo, LocalDate data, Integer tipoDfe) {
        int tamanho = tipo == Tipo.NCM ? 8 : 9;
        if (codigo.length() != tamanho) {
            return invalida(tipo, codigo, data, tipoDfe,
                    tipo + " deve ter " + tamanho + " dígitos (informado: \"" + codigo + "\").");
        }
        Optional<Nomenclatura> nom = base.nomenclatura(tipo, codigo, data);
        if (nom.isEmpty()) {
            return invalida(tipo, codigo, data, tipoDfe, tipo + " " + codigo + " não existe na tabela oficial.");
        }
        Nomenclatura n = nom.get();
        if (!n.vigente()) {
            return new AnaliseNomenclatura(tipo.name(), codigo, data.toString(), tipoDfe, false,
                    tipo + " " + codigo + " não está vigente em " + data + " (vigência " + n.inicioVigencia() + " a "
                            + n.fimVigencia() + ").",
                    n.descricao(), n.descricaoCompleta(), n.lc116(), false, List.of(), List.of(), List.of());
        }
        boolean is = false;
        if (tipo == Tipo.NCM) {
            is = J.bool(ncmApi(codigo, data), "tributadoPeloImpostoSeletivo");
        }

        Map<String, Map<String, Object>> tabela = classificacoes(data);
        Map<String, String> fund = fundamentacoes(data);
        List<Candidata> especificas = new ArrayList<>();
        for (Vinculo v : base.vinculos(tipo, codigo, data)) {
            Map<String, Object> c = tabela.get(v.cClassTrib());
            if (c == null) {
                continue; // classificação não vigente na data
            }
            especificas.add(candidata(c, v, fund, tipoDfe, data));
        }
        especificas.sort(ORDEM);

        List<Candidata> situacionais = new ArrayList<>();
        Set<String> comAnexo = comAnexo(tipo, data);
        for (Map<String, Object> c : tabela.values()) {
            String cod = J.str(c, "codigo");
            String nomenclatura = String.valueOf(J.str(c, "nomenclatura"));
            if (comAnexo.contains(cod) || !nomenclatura.contains(tipo.name())) {
                continue;
            }
            Candidata cand = candidata(c, null, fund, tipoDfe, data);
            if (!cand.dfeCompativel()) {
                continue;
            }
            // Para NCM, listar apenas reduções/benefícios sem anexo e a tributação integral;
            // para NBS, todas as possibilidades por atividade.
            if (tipo == Tipo.NCM && cand.categoria() == Categoria.OPERACAO) {
                continue;
            }
            situacionais.add(cand);
        }
        situacionais.sort(ORDEM);

        List<String> obs = new ArrayList<>();
        if (tipo == Tipo.NCM && COMBUSTIVEIS.stream().anyMatch(codigo::startsWith)) {
            obs.add(ORIENTACAO_HUB + "Combustível possivelmente sujeito ao regime monofásico do IBS/CBS (LC 214/2025, arts. 172 e "
                    + "seguintes): a base oficial não vincula combustíveis por NCM. Avalie 620001 (produtor/importador), "
                    + "620006 (tributação cobrada anteriormente) e as demais classificações 620xxx.");
        }
        if (is) {
            obs.add("Sujeito ao Imposto Seletivo a partir de 2027: informe também o grupo IS (CST e cClassTrib do IS).");
        }
        return new AnaliseNomenclatura(tipo.name(), codigo, data.toString(), tipoDfe, true, null, n.descricao(),
                n.descricaoCompleta(), n.lc116(), is, especificas, situacionais, obs);
    }

    private static AnaliseNomenclatura invalida(Tipo tipo, String codigo, LocalDate data, Integer tipoDfe, String msg) {
        return new AnaliseNomenclatura(tipo.name(), codigo, data.toString(), tipoDfe, false, msg, null, null, null,
                false, List.of(), List.of(), List.of());
    }

    /** Ordem: categoria (prioridade), maior redução, código. */
    private static final Comparator<Candidata> ORDEM = Comparator
            .comparing((Candidata c) -> !c.dfeCompativel())
            .thenComparing(Candidata::condicional)
            .thenComparing(Candidata::categoria)
            .thenComparing(c -> c.reducaoCbs() == null ? BigDecimal.ZERO : c.reducaoCbs(), Comparator.reverseOrder())
            .thenComparing(Candidata::cClassTrib);

    /** Monta a candidata a partir do registro da API (e do vínculo de anexo, se houver). */
    public Candidata candidata(Map<String, Object> c, Vinculo v, Map<String, String> fund, Integer tipoDfe,
            LocalDate data) {
        String cod = J.str(c, "codigo");
        String cst = cod.substring(0, 3);
        String descricao = J.str(c, "descricao");
        Categoria cat = categoria(cst, descricao, v != null);
        // condicional (fora da sugestão principal) quando a API oficial diz que depende de quem vende ou compra
        // (por-atores) ou quando a classificação depende de requisito que a API não modela (regime, evento, local)
        Set<String> comuns = classificacoesComuns(tipoDfe, data);
        boolean condicional = comuns != null && !comuns.contains(cod)
                || cat == Categoria.REGIME_ESPECIAL || cat == Categoria.OPERACAO
                || cat == Categoria.BENEFICIO_ATIVIDADE || CONDICIONAL.matcher(String.valueOf(descricao)).find();
        return new Candidata(cod, cst, descricao, J.str(c, "descricaoTratamentoTributario"),
                J.num(c, "percentualReducaoCbs"), J.num(c, "percentualReducaoIbsUf"), J.num(c, "percentualReducaoIbsMun"),
                cat, condicional, v != null,
                v == null ? null : v.anexo(), v == null ? null : v.itemAnexo(), v == null ? null : v.textoItemAnexo(),
                fund.get(cod), admiteDocumento(c, tipoDfe));
    }

    /**
     * A classificação (registro da tabela oficial) é admitida no documento modelo {@code tipoDfe}
     * (lista {@code tiposDfeClassificacao})? Sem modelo informado, não filtra.
     */
    public static boolean admiteDocumento(Map<String, Object> registro, Integer tipoDfe) {
        return tipoDfe == null || J.list(registro, "tiposDfeClassificacao").stream()
                .anyMatch(t -> tipoDfe.toString().equals(J.str(t, "tipo")));
    }

    private static Categoria categoria(String cst, String descricao, boolean viaAnexo) {
        return switch (cst) {
            case "620" -> Categoria.MONOFASICO;
            case "000" -> descricao != null && descricao.toLowerCase().contains("integralmente") ? Categoria.INTEGRAL
                    : Categoria.REGIME_ESPECIAL;
            case "200" -> viaAnexo ? Categoria.BENEFICIO_PRODUTO : Categoria.BENEFICIO_ATIVIDADE;
            case "010", "011", "221", "222" -> Categoria.BENEFICIO_ATIVIDADE;
            case "410", "400" -> Categoria.OPERACAO;
            case "800", "810", "811", "820", "830" -> Categoria.OPERACAO;
            default -> Categoria.REGIME_ESPECIAL; // 510, 515, 550 etc.
        };
    }

    /** Detalhe de uma classificação: registro oficial, fundamentação e anexos NCM/NBS. */
    public Map<String, Object> detalheClassificacao(String cClassTrib, LocalDate data) {
        Map<String, Object> c = classificacoes(data).get(cClassTrib);
        if (c == null) {
            throw new ErroNegocio("cClassTrib " + cClassTrib + " não encontrado ou não vigente em " + data + ".");
        }
        Map<String, Object> r = new LinkedHashMap<>(c);
        r.put("fundamentacao", fundamentacoes(data).get(cClassTrib));
        r.put("anexoNcm", base.anexoDaClassificacao(Tipo.NCM, cClassTrib, data));
        r.put("anexoNbs", base.anexoDaClassificacao(Tipo.NBS, cClassTrib, data));
        return r;
    }
}
