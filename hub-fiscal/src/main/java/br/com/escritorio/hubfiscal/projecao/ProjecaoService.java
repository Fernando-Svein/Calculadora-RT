package br.com.escritorio.hubfiscal.projecao;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Service;

import br.com.escritorio.hubfiscal.catalogo.AnaliseNomenclatura;
import br.com.escritorio.hubfiscal.catalogo.BaseOficial;
import br.com.escritorio.hubfiscal.catalogo.Candidata;
import br.com.escritorio.hubfiscal.catalogo.CatalogoService;
import br.com.escritorio.hubfiscal.cenario.CenarioCbsService;
import br.com.escritorio.hubfiscal.classificacao.ClassificacaoService;
import br.com.escritorio.hubfiscal.classificacao.ClassificacaoService.PerfilEmpresa;
import br.com.escritorio.hubfiscal.classificacao.PerfilAtividade;
import br.com.escritorio.hubfiscal.config.ErroHandler.ErroNegocio;
import br.com.escritorio.hubfiscal.config.HubProperties;
import br.com.escritorio.hubfiscal.importacao.CategoriaDespesa;
import br.com.escritorio.hubfiscal.importacao.ContaContabil;
import br.com.escritorio.hubfiscal.importacao.SpedProjecaoParser.Apuracao;
import br.com.escritorio.hubfiscal.infra.Andamento;
import br.com.escritorio.hubfiscal.infra.Api;
import br.com.escritorio.hubfiscal.infra.ApiReceitaClient;
import br.com.escritorio.hubfiscal.infra.ApiResposta;
import br.com.escritorio.hubfiscal.infra.EndpointsReceita;
import br.com.escritorio.hubfiscal.infra.J;
import br.com.escritorio.hubfiscal.infra.Paralelo;
import br.com.escritorio.hubfiscal.infra.Ufs;
import br.com.escritorio.hubfiscal.infra.Valores;
import br.com.escritorio.hubfiscal.projecao.ClassificadorOperacao.Categoria;
import br.com.escritorio.hubfiscal.projecao.ClassificadorOperacao.Tipo;
import br.com.escritorio.hubfiscal.projecao.DadosProjecao.Grupo;
import br.com.escritorio.hubfiscal.projecao.DadosProjecao.Soma;
import br.com.escritorio.hubfiscal.projecao.ResultadoProjecao.Cenario;
import br.com.escritorio.hubfiscal.projecao.ResultadoProjecao.Mes;

/**
 * Projeção do IBS/CBS a partir do movimento real, calculada pela calculadora oficial do Regime Geral.
 * <p>
 * Cada mês do histórico vira o mesmo mês do ano do cenário. O movimento agregado (mês × natureza × documento ×
 * NCM/NBS × classificação) vai à calculadora como itens de operações de até 100 itens, com os componentes da base
 * somados (NF-e/NFC-e: a própria calculadora monta a base conforme a vigência de cada tributo) ou a base (demais
 * documentos: valor − descontos − ICMS). A calculadora devolve o IBS e a CBS de cada item; o hub soma débitos
 * (vendas − devoluções), créditos (compras − devoluções, despesas marcadas do balancete e, de 2027 em diante, o
 * crédito presumido do estoque) e compara com os tributos atuais (PIS, Cofins e ICMS das apurações).
 * <p>
 * Cenários: "alíquota de teste" (2026, a calculadora aplica as alíquotas da base oficial) e cenários de 2027+ com
 * alíquotas nominais (ex.: CBS 10,5%), que a calculadora usa e marca como cálculo simulado.
 */
@Service
public class ProjecaoService {

    private static final int ITENS_POR_OPERACAO = 100;
    private static final String INTEGRAL = "000001";
    private static final BigDecimal CEM = BigDecimal.valueOf(100);

    /** Cenário pedido pela tela. {@code ano} 2026 = alíquotas oficiais da base; 2027+ exige as nominais. */
    public record CenarioPedido(String id, String rotulo, int ano, BigDecimal cbs, BigDecimal ibsUf, BigDecimal ibsMun) {
    }

    /** Despesa do balancete marcada como geradora de crédito (índice na lista de contas da importação). */
    public record DespesaPedida(int conta, String cClassTrib, Integer modelo) {
    }

    /** Crédito presumido do estoque (LC 214/2025, art. 381): valor, % e parcelas; mês da 1ª parcela (1 a 12). */
    public record EstoquePedido(BigDecimal valor, BigDecimal percentual, Integer parcelas, Integer mesPrimeiraParcela) {
    }

    /** Apuração informada na tela (substitui a do SPED do mês). */
    public record ApuracaoInformada(BigDecimal pis, BigDecimal cofins, BigDecimal icms) {
    }

    public record Parametros(List<CenarioPedido> cenarios, BigDecimal ajusteVendas, BigDecimal ajusteCompras,
            List<DespesaPedida> despesas, EstoquePedido estoque, Map<String, ApuracaoInformada> apuracoes, Integer municipio,
            String uf, Boolean semApoioAdministrativo) {
    }

    /** Um item enviado à calculadora e a que soma ele pertence. */
    private record ItemEnvio(Tipo tipo, Categoria categoria, YearMonth mesOrigem, String nomenclatura, String cst,
            String cClassTrib, int modelo, Map<String, BigDecimal> componentes, BigDecimal base, BigDecimal baseEstimada,
            String despesa, String estabelecimento, Local local) {
    }

    /** Município e UF da operação enviada à calculadora. */
    private record Local(int municipio, String uf) {
    }

    /** Resposta da calculadora para um item. */
    private record Calculo(ItemEnvio item, BigDecimal vBC, BigDecimal cbs, BigDecimal ibs, String erro) {
    }

    private final ApiReceitaClient api;
    private final CatalogoService catalogo;
    private final HubProperties props;
    private final ClassificacaoService perfis;
    /**
     * Respostas da calculadora oficial por operação enviada (+ versão da base): calcular de novo depois de mudar o
     * estoque, o crescimento ou as despesas só chama a calculadora para as operações que mudaram. A versão da base na
     * chave faz a base nova da Receita valer sem limpar nada. Cada resposta tem até ~200 KB (100 itens): 300 respostas
     * cabem com folga na memória do hub.
     */
    private final br.com.escritorio.hubfiscal.infra.CacheLimitado<String, ApiResposta> respostas =
            new br.com.escritorio.hubfiscal.infra.CacheLimitado<>(300);
    /** Respostas tiradas do cache (só para o log: com dois estudos ao mesmo tempo, a conta de cada um é aproximada). */
    private final java.util.concurrent.atomic.AtomicInteger acertos = new java.util.concurrent.atomic.AtomicInteger();
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ProjecaoService.class);

    public ProjecaoService(ApiReceitaClient api, CatalogoService catalogo, HubProperties props,
            ClassificacaoService perfis) {
        this.api = api;
        this.catalogo = catalogo;
        this.props = props;
        this.perfis = perfis;
    }

    /** Classificação escolhida para um grupo e de onde ela veio. */
    private record Escolha(String cst, String cClassTrib, String origem) {
    }

    /** Sugestão pelo NCM: a que pode entrar sem confirmação e o primeiro benefício descartado (com o motivo). */
    private record Sugestao(Candidata aplicada, Candidata descartada, String motivo) {
    }

    private static final Sugestao NENHUMA = new Sugestao(null, null, null);
    static final String ORIGEM_NOTA = "Da própria nota";
    static final String ORIGEM_NCM = "Das demais notas do mesmo NCM/NBS";
    static final String ORIGEM_SUGESTAO = "Sugestão pelo NCM/NBS (tabela oficial)";
    static final String ORIGEM_INTEGRAL = "Integral: nenhum benefício aplicável sem confirmação";
    static final String ORIGEM_SEM_NCM = "Integral: sem NCM/NBS";

    /**
     * Cenários da projeção, um para cada posição do seletor de CBS do topo (única fonte da alíquota):
     * "Oficial" = TESTE (2026, alíquotas de teste da própria calculadora); cenário = id "TCU" (2027, CBS do
     * hub.cenario-cbs menos 0,1 p.p. como nominal e IBS de 0,05% + 0,05%: ADCT, art. 127). Sem o cenário
     * configurado, só o oficial.
     */
    public List<CenarioPedido> cenariosPadrao() {
        List<CenarioPedido> l = new ArrayList<>();
        l.add(new CenarioPedido("TESTE", "Alíquota oficial (teste de 2026, da calculadora da Receita)", 2026, null, null, null));
        if (props.cenarioCbs() != null && props.cenarioCbs().aliquota() != null && props.cenarioCbs().aliquota().signum() > 0) {
            BigDecimal cbs2027 = cbsEm2027(props.cenarioCbs().aliquota());
            String rot = props.cenarioCbs().rotulo() != null ? props.cenarioCbs().rotulo() : "Cenário da CBS";
            l.add(new CenarioPedido("TCU", rot + " (2027: CBS " + cbs2027.stripTrailingZeros().toPlainString().replace('.', ',')
                    + "% e IBS 0,1%)", 2027, cbs2027, IBS_2027_UF, IBS_2027_MUN));
        }
        return l;
    }

    /** ADCT, art. 127 (EC 132/2023): em 2027 e 2028, IBS de 0,05% estadual + 0,05% municipal. */
    static final BigDecimal IBS_2027_UF = new BigDecimal("0.05");
    static final BigDecimal IBS_2027_MUN = new BigDecimal("0.05");

    /** CBS de 2027 no cenário: a alíquota de referência do seletor (ex.: 10,5%) menos 0,1 p.p. (= 10,4%). */
    static BigDecimal cbsEm2027(BigDecimal referencia) {
        return CenarioCbsService.cbsNoAno(referencia, 2027);
    }

    /** Cenário pedido pela tela trocado pelo configurado de mesmo id: as alíquotas vêm só do servidor (seletor do topo). */
    private CenarioPedido configurado(CenarioPedido pedido) {
        return cenariosPadrao().stream().filter(c -> c.id().equals(pedido.id())).findFirst()
                .orElseThrow(() -> new ErroNegocio("Cenário de CBS indisponível: " + pedido.id() + ". Escolha o cenário no seletor CBS do topo."));
    }

    public ResultadoProjecao calcular(DadosProjecao d, Parametros p, Andamento andamento) {
        if (p == null || p.cenarios() == null || p.cenarios().isEmpty()) {
            throw new ErroNegocio("Escolha ao menos um cenário.");
        }
        if (p.cenarios().size() > 4) {
            throw new ErroNegocio("No máximo 4 cenários por projeção.");
        }
        Integer municipio = p.municipio() != null ? p.municipio() : d.municipio;
        if (municipio == null || municipio < 1_000_000 || municipio > 9_999_999) {
            throw new ErroNegocio("Informe o município da empresa (código IBGE de 7 dígitos).");
        }
        String uf = p.uf() != null && !p.uf().isBlank() ? p.uf().trim().toUpperCase(java.util.Locale.ROOT) : Ufs.doMunicipio(municipio, d.uf);
        if (uf != null && !Ufs.valida(uf)) {
            throw new ErroNegocio("UF inválida: informe a sigla de uma das 27 UFs (ex.: SP).");
        }
        String ufDoMunicipio = Ufs.doMunicipio(municipio, null);
        if (ufDoMunicipio != null && !ufDoMunicipio.equals(uf)) {
            throw new ErroNegocio("O município " + municipio + " é de " + ufDoMunicipio + ", não de " + uf + ".");
        }
        BigDecimal fatorVendas = fator(p.ajusteVendas());
        BigDecimal fatorCompras = fator(p.ajusteCompras());
        List<DespesaPedida> despesas = p.despesas() == null ? List.of() : p.despesas();
        for (DespesaPedida dp : despesas) {
            if (dp.conta() < 0 || dp.conta() >= d.contas.size() || d.contas.get(dp.conta()).tipo != ContaContabil.Tipo.DESPESA) {
                throw new ErroNegocio("Conta de despesa inválida na seleção. Importe os arquivos de novo.");
            }
            if (dp.cClassTrib() != null && !dp.cClassTrib().isBlank() && !dp.cClassTrib().matches("\\d{6}")) {
                throw new ErroNegocio("Classificação (cClassTrib) da despesa deve ter 6 dígitos: " + dp.cClassTrib());
            }
        }
        List<ContaContabil> apoioRetirado = new ArrayList<>();
        if (Boolean.TRUE.equals(p.semApoioAdministrativo())) {
            despesas = semApoioAdministrativo(despesas, d.contas, apoioRetirado);
        }

        // meses do histórico: um por mês do ano (com dois anos no envio, vale o mais recente)
        Map<Integer, YearMonth> porMesDoAno = new TreeMap<>();
        for (YearMonth m : d.meses()) {
            porMesDoAno.merge(m.getMonthValue(), m, (a, b) -> a.isAfter(b) ? a : b);
        }
        if (porMesDoAno.isEmpty()) {
            throw new ErroNegocio("Os arquivos não têm movimento nem apuração por mês para projetar.");
        }

        ResultadoProjecao r = new ResultadoProjecao();
        r.dadosId = d.id;
        r.geradoEm = Valores.dataHoraGeracao();
        r.empresa.put("cnpj", d.empresaCnpj);
        r.empresa.put("nome", d.empresaNome);
        r.empresa.put("uf", uf);
        r.empresa.put("municipio", municipio);
        r.empresa.put("incidencia", d.incidencia);
        r.empresa.put("incidenciaNotas", d.incidencia == null ? d.incidenciaPelasNotas() : null);
        List<YearMonth> origem = new ArrayList<>(porMesDoAno.values());
        r.periodoOrigem = periodoDoHistorico(origem);
        if (d.meses().size() > origem.size()) {
            r.avisos.add("O envio tem mais de 12 meses: para cada mês do ano foi usado o mais recente.");
        }
        r.arquivos = d.arquivos;
        r.avisos.addAll(d.avisos);
        r.foraPorCfop.putAll(d.foraPorCfop);
        conciliacao(d, origem, r);

        int etapas = p.cenarios().size();
        int n = 0;
        for (CenarioPedido pedido : p.cenarios()) {
            n++;
            CenarioPedido cp = configurado(pedido);
            validar(cp);
            if (andamento != null) {
                andamento.etapa("Cenário " + n + " de " + etapas + ": calculando na calculadora oficial", 0);
            }
            r.cenarios.add(cenario(d, cp, origem, municipio, uf, fatorVendas, fatorCompras, despesas, p, andamento));
        }
        premissas(r, d, p, fatorVendas, fatorCompras);
        if (Boolean.TRUE.equals(p.semApoioAdministrativo())) {
            r.premissas.add(apoioRetirado.isEmpty()
                    ? "Serviços de apoio administrativo tratados como folha (sem crédito): nenhuma despesa de apoio administrativo "
                            + "estava marcada para o crédito."
                    : "Serviços de apoio administrativo tratados como folha (sem crédito), por opção do escritório: fora do "
                            + "crédito " + apoioRetirado.stream()
                                    .map(c -> (c.codigo == null ? "" : c.codigo + " ") + c.descricao + " (" + moeda(c.total()) + ")")
                                    .collect(java.util.stream.Collectors.joining("; "))
                            + ".");
        }
        return r;
    }

    /**
     * Tira das despesas marcadas as contas de "serviços de apoio administrativo" (folha lançada como serviço em algumas
     * empresas) e devolve em {@code retiradas} as contas que saíram.
     */
    static List<DespesaPedida> semApoioAdministrativo(List<DespesaPedida> despesas, List<ContaContabil> contas,
            List<ContaContabil> retiradas) {
        List<DespesaPedida> ficam = new ArrayList<>();
        for (DespesaPedida dp : despesas) {
            ContaContabil c = contas.get(dp.conta());
            if (CategoriaDespesa.apoioAdministrativo(c.descricao)) {
                retiradas.add(c);
            } else {
                ficam.add(dp);
            }
        }
        return ficam;
    }

    private static void validar(CenarioPedido c) {
        if (c.ano() < 2026 || c.ano() > 2033) {
            throw new ErroNegocio("Ano do cenário fora do período da transição (2026 a 2033): " + c.ano());
        }
        if (c.ano() >= 2027) {
            for (BigDecimal a : new BigDecimal[] { c.cbs(), c.ibsUf(), c.ibsMun() }) {
                if (a == null || a.signum() < 0 || a.compareTo(BigDecimal.valueOf(40)) > 0) {
                    throw new ErroNegocio("Informe as alíquotas do cenário " + c.rotulo() + " (de 0 a 40%).");
                }
            }
        }
    }

    private static BigDecimal fator(BigDecimal ajuste) {
        if (ajuste == null) {
            return BigDecimal.ONE;
        }
        if (ajuste.compareTo(BigDecimal.valueOf(-90)) < 0 || ajuste.compareTo(BigDecimal.valueOf(500)) > 0) {
            throw new ErroNegocio("Ajuste de crescimento fora do intervalo (−90% a 500%).");
        }
        return BigDecimal.ONE.add(ajuste.divide(CEM, 6, RoundingMode.HALF_EVEN));
    }

    // ------------------------------------------------------------------ cenário

    private Cenario cenario(DadosProjecao d, CenarioPedido cp, List<YearMonth> origem, int municipio, String uf,
            BigDecimal fatorVendas, BigDecimal fatorCompras, List<DespesaPedida> despesas, Parametros p, Andamento andamento) {
        Cenario c = new Cenario();
        c.id = cp.id();
        c.rotulo = cp.rotulo();
        c.ano = cp.ano();
        boolean nominais = cp.ano() >= 2027;
        c.substituiPisCofins = nominais;
        c.aliquotas = nominais ? "nominais" : "oficial";
        c.cbs = cp.cbs();
        c.ibsUf = cp.ibsUf();
        c.ibsMun = cp.ibsMun();

        // município de cada estabelecimento: o escolhido na tela para a empresa principal (matriz), o próprio para as filiais
        Local principal = new Local(municipio, uf);
        Map<String, Local> locais = locais(d, principal);
        boolean porEstabelecimento = d.estabelecimentos.size() > 1;

        // itens a enviar, por mês projetado e documento
        Map<String, Sugestao> sugestoes = new ConcurrentHashMap<>();
        Map<YearMonth, YearMonth> projetado = new LinkedHashMap<>();
        origem.forEach(m -> projetado.put(m, YearMonth.of(cp.ano(), m.getMonthValue())));
        List<ItemEnvio> itens = new ArrayList<>();
        // classificação: a da nota; senão a das demais notas do mesmo NCM; senão a sugestão pelo NCM com a regra do CNAE
        PerfilEmpresa perfil = perfilDaEmpresa(d.empresaCnpj);
        c.atividadeEmpresa = perfil.texto();
        Map<String, String[]> daNota = classificacaoDasNotas(d);
        Map<String, Map<String, Object>> tabela = tabelaClassificacoes(LocalDate.of(cp.ano(), 6, 15));
        Map<String, BigDecimal> vendasPorClasse = new LinkedHashMap<>();
        Map<String, java.util.Set<String>> ncmsPorClasse = new HashMap<>();
        Map<String, BigDecimal> naoAplicados = new LinkedHashMap<>();
        BigDecimal[] vendasSemNcm = { BigDecimal.ZERO };
        for (Map.Entry<Grupo, Soma> e : d.grupos.entrySet()) {
            Grupo g = e.getKey();
            if (!projetado.containsKey(g.mes())) {
                continue;
            }
            if (g.simples()) {
                c.comprasSimples = c.comprasSimples.add(e.getValue().baseEstimada());
                continue;
            }
            BigDecimal fator = g.tipo() == Tipo.VENDA || g.tipo() == Tipo.DEVOLUCAO_VENDA ? fatorVendas : fatorCompras;
            LocalDate dataCls = projetado.get(g.mes()).atDay(15);
            Escolha esc = classificacao(g, dataCls, daNota, perfil.perfil(), sugestoes);
            String[] cls = { esc.cst(), esc.cClassTrib() };
            Map<String, BigDecimal> comp = escalar(e.getValue().componentes, fator);
            // componentes só com NCM: sem NCM a calculadora oficial não aplica as deduções (testado: vProd 1.000 e
            // vICMS 180 dão base 1.000 sem NCM e 820 com NCM). Sem NCM vai a base já sem o ICMS (LC 214/2025, art. 12, § 2º)
            boolean componentes = (g.modelo() == 55 || g.modelo() == 65) && g.ncm() != null;
            if (g.tipo() == Tipo.VENDA && g.ncm() == null && g.nbs() == null && g.cClassTrib() == null) {
                vendasSemNcm[0] = vendasSemNcm[0].add(e.getValue().baseEstimada().multiply(fator));
            }
            // o ISS das NFS-e sai da base de 2026 a 2032 (como o vISSQN na calculadora oficial); em 2033 o ISS acabou
            BigDecimal issFora = cp.ano() >= 2033 ? e.getValue().componentes.getOrDefault("vISSQN", BigDecimal.ZERO) : BigDecimal.ZERO;
            BigDecimal baseEst = e.getValue().baseEstimada().add(issFora).multiply(fator);
            if (baseEst.signum() <= 0) {
                continue;
            }
            if (g.tipo() == Tipo.VENDA) {
                String k = esc.cClassTrib() + "|" + esc.origem();
                vendasPorClasse.merge(k, baseEst, BigDecimal::add);
                String cod = g.nbs() != null ? g.nbs() : g.ncm();
                if (cod != null) {
                    ncmsPorClasse.computeIfAbsent(k, x -> new java.util.HashSet<>()).add(cod);
                    beneficioNaoAplicado(g, esc, dataCls, perfil.perfil(), sugestoes, tabela, baseEst, naoAplicados);
                }
            }
            itens.add(new ItemEnvio(g.tipo(), g.categoria(), g.mes(), g.nbs() != null ? g.nbs() : g.ncm(), cls[0], cls[1],
                    g.modelo(), componentes ? comp : null, componentes ? null : baseEst.setScale(2, RoundingMode.HALF_EVEN),
                    baseEst, null, g.estabelecimento(), g.estabelecimento() == null ? principal
                            : locais.getOrDefault(g.estabelecimento(), principal)));
        }
        quadroClassificacoes(c, vendasPorClasse, ncmsPorClasse, naoAplicados, tabela, perfil);
        // despesas marcadas do balancete (crédito): valor do mês correspondente (ou rateado pelos meses projetados)
        for (DespesaPedida dp : despesas) {
            ContaContabil conta = d.contas.get(dp.conta());
            String cct = dp.cClassTrib() == null || dp.cClassTrib().isBlank() ? INTEGRAL : dp.cClassTrib();
            int modelo = dp.modelo() == null ? 91 : ImportacaoProjecao.modeloCalculo(dp.modelo());
            for (Map.Entry<YearMonth, BigDecimal> v : valoresPorMes(conta, origem).entrySet()) {
                BigDecimal base = v.getValue().multiply(fatorCompras).setScale(2, RoundingMode.HALF_EVEN);
                if (base.signum() > 0) {
                    itens.add(new ItemEnvio(Tipo.COMPRA, Categoria.DESPESA_CONTABIL, v.getKey(), null, cct.substring(0, 3), cct,
                            modelo, null, base, base, conta.codigo == null ? conta.descricao : conta.codigo, null, principal));
                }
            }
        }

        // operações: mês × documento × município, até 100 itens cada
        Map<String, List<ItemEnvio>> porOperacao = new LinkedHashMap<>();
        for (ItemEnvio it : itens) {
            porOperacao.computeIfAbsent(projetado.get(it.mesOrigem()) + "|" + it.modelo() + "|" + it.local().municipio(),
                    k -> new ArrayList<>()).add(it);
        }
        List<List<ItemEnvio>> blocos = new ArrayList<>();
        for (List<ItemEnvio> l : porOperacao.values()) {
            for (int i = 0; i < l.size(); i += ITENS_POR_OPERACAO) {
                blocos.add(l.subList(i, Math.min(i + ITENS_POR_OPERACAO, l.size())));
            }
        }
        c.chamadas = blocos.size();
        if (andamento != null) {
            andamento.etapa(c.rotulo + ": calculando na calculadora oficial", blocos.size());
        }
        List<Calculo> calculos = new ArrayList<>();
        long inicio = System.nanoTime();
        int acertosAntes = acertos.get();
        Paralelo.mapear(blocos, props.paralelismo(), b -> calcularBloco(b, projetado.get(b.get(0).mesOrigem()),
                b.get(0).local().municipio(), b.get(0).local().uf(), cp), andamento).forEach(calculos::addAll);
        log.info("Projeção: {} – {} item(ns) em {} chamada(s) à calculadora ({} já calculada(s) antes) em {} ms", c.rotulo,
                itens.size(), blocos.size(), acertos.get() - acertosAntes, (System.nanoTime() - inicio) / 1_000_000);

        // soma por mês
        Map<YearMonth, Mes> meses = new LinkedHashMap<>();
        for (YearMonth m : origem) {
            Mes x = new Mes();
            x.mes = projetado.get(m).toString();
            x.mesOrigem = m.toString();
            atual(d, m, p, x);
            meses.put(m, x);
        }
        // por estabelecimento (só com matriz e filiais): o movimento de cada um e a carga atual das apurações dele
        Map<String, Map<YearMonth, Mes>> mesesPorEstab = new LinkedHashMap<>();
        if (porEstabelecimento) {
            for (DadosProjecao.Estabelecimento e : ordemEstabelecimentos(d)) {
                Map<YearMonth, Mes> me = new LinkedHashMap<>();
                for (YearMonth m : origem) {
                    Mes x = new Mes();
                    x.mes = projetado.get(m).toString();
                    x.mesOrigem = m.toString();
                    atualDoEstabelecimento(d, e.cnpj, m, x);
                    me.put(m, x);
                }
                mesesPorEstab.put(e.cnpj, me);
            }
        }
        Map<String, BigDecimal[]> porCategoria = new LinkedHashMap<>();
        Map<String, Integer> itensPorCategoria = new HashMap<>();
        Map<String, BigDecimal[]> porDespesa = new LinkedHashMap<>();
        for (Calculo k : calculos) {
            ItemEnvio it = k.item();
            if (k.erro() != null) {
                c.rejeitados.add(new ResultadoProjecao.Rejeitado(projetado.get(it.mesOrigem()).toString(), it.tipo().rotulo(),
                        it.nomenclatura() == null ? it.despesa() : it.nomenclatura(), it.cClassTrib(), it.modelo(),
                        it.baseEstimada().setScale(2, RoundingMode.HALF_EVEN), k.erro()));
                c.baseRejeitada = c.baseRejeitada.add(it.baseEstimada());
                continue;
            }
            c.itensCalculados++;
            somarItem(meses.get(it.mesOrigem()), k);
            Map<YearMonth, Mes> doEstab = it.estabelecimento() == null ? null : mesesPorEstab.get(it.estabelecimento());
            if (doEstab != null) {
                somarItem(doEstab.get(it.mesOrigem()), k);
            }
            if (it.categoria() == Categoria.DESPESA_CONTABIL) {
                porDespesa.merge(it.despesa() + "|" + it.cClassTrib() + "|" + it.modelo(),
                        new BigDecimal[] { k.vBC(), k.cbs(), k.ibs() }, ProjecaoService::somar3);
            }
            String chave = it.tipo().rotulo() + "|" + (it.categoria() == null ? "" : it.categoria().rotulo());
            porCategoria.merge(chave, new BigDecimal[] { k.vBC(), k.cbs(), k.ibs() }, ProjecaoService::somar3);
            itensPorCategoria.merge(chave, 1, Integer::sum);
        }
        porCategoria.forEach((k, v) -> {
            String[] s = k.split("\\|", -1);
            c.porCategoria.add(new ResultadoProjecao.Linha(s[0], s[1], itensPorCategoria.getOrDefault(k, 0), v[0], v[1], v[2]));
        });
        for (DespesaPedida dp : despesas) {
            ContaContabil conta = d.contas.get(dp.conta());
            String cct = dp.cClassTrib() == null || dp.cClassTrib().isBlank() ? INTEGRAL : dp.cClassTrib();
            int modelo = dp.modelo() == null ? 91 : ImportacaoProjecao.modeloCalculo(dp.modelo());
            BigDecimal[] v = porDespesa.getOrDefault((conta.codigo == null ? conta.descricao : conta.codigo) + "|" + cct + "|" + modelo,
                    new BigDecimal[] { BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO });
            c.despesas.add(new ResultadoProjecao.DespesaUsada(conta.codigo, conta.descricao, conta.origem, cct, modelo, v[0], v[1], v[2]));
        }

        // estoque (só a partir de 2027: o crédito presumido é do estoque existente na abertura de 2027)
        aplicarEstoque(c, meses, p.estoque(), cp.ano());
        // apuração mês a mês, com saldo credor transportado (consolidado: é a apuração da empresa)
        BigDecimal[] saldo = apurar(meses.values(), c.substituiPisCofins, c.total, c.meses);
        BigDecimal saldoCbs = saldo[0];
        BigDecimal saldoIbs = saldo[1];
        for (DadosProjecao.Estabelecimento e : ordemEstabelecimentos(d)) {
            Map<YearMonth, Mes> me = mesesPorEstab.get(e.cnpj);
            if (me == null) {
                continue;
            }
            ResultadoProjecao.PorEstabelecimento pe = new ResultadoProjecao.PorEstabelecimento();
            pe.cnpj = e.cnpj;
            pe.nome = e.nome;
            pe.matriz = e.matriz();
            Local l = locais.getOrDefault(e.cnpj, principal);
            pe.municipio = l.municipio();
            pe.uf = l.uf();
            pe.nomeMunicipio = Integer.valueOf(l.municipio()).equals(e.municipio) ? e.nomeMunicipio : null;
            apurar(me.values(), c.substituiPisCofins, pe.total, pe.meses);
            c.estabelecimentos.add(pe);
        }
        if (porEstabelecimento && (!despesas.isEmpty() || c.total.creditoEstoque.signum() > 0)) {
            c.avisos.add("Despesas do balancete e crédito do estoque são da empresa: entram só no consolidado, não no resultado "
                    + "de cada estabelecimento.");
        }
        if (!c.rejeitados.isEmpty()) {
            c.avisos.add(c.rejeitados.size() + " item(ns) foram recusados pela calculadora oficial (base estimada de "
                    + moeda(c.baseRejeitada) + ") e ficaram fora dos totais: veja a lista e corrija a classificação.");
        }
        if (vendasSemNcm[0].signum() > 0) {
            c.avisos.add("Vendas sem NCM (" + moeda(vendasSemNcm[0]) + ", do resumo por CFOP do SPED – C190 –, que não tem os "
                    + "itens): calculadas como tributação integral (000001). Se a empresa vende produtos com redução ou alíquota "
                    + "zero, envie os XMLs de saída para classificar item a item; senão o débito fica superestimado.");
        }
        List<String> semApuracao = c.meses.stream().filter(x -> x.cargaAtual.signum() == 0).map(x -> x.mesOrigem).toList();
        if (!semApuracao.isEmpty()) {
            c.avisos.add("Mês(es) sem apuração de PIS, Cofins e ICMS no envio: " + String.join(", ", semApuracao)
                    + ". A comparação desses meses fica sem a carga atual; envie a EFD ou informe os valores na tela.");
        }
        c.semNotasDeCompra = d.grupos.keySet().stream().noneMatch(g -> g.tipo() == Tipo.COMPRA);
        if (c.semNotasDeCompra) {
            c.avisos.add("Nenhuma nota de compra foi enviada: os créditos das compras não foram estimados, e a CBS e o IBS a recolher "
                    + "ficam acima do que seriam. Envie os XMLs de entrada (notas recebidas) ou a EFD ICMS/IPI do período."
                    + (c.total.devolucaoCompraCbs.signum() > 0 ? " As devoluções de compra emitidas pela empresa estornam crédito ("
                            + moeda(c.total.devolucaoCompraCbs) + " de CBS): aparecem na coluna do estorno, separadas do crédito." : ""));
        }
        if (c.comprasSimples.signum() > 0) {
            c.avisos.add("Compras de fornecedores do Simples Nacional (" + moeda(c.comprasSimples) + ") não entraram no crédito: "
                    + "o crédito é o IBS/CBS destacado pelo fornecedor, que depende do DAS dele.");
        }
        if (saldoCbs.signum() > 0 || saldoIbs.signum() > 0) {
            c.avisos.add("Saldo credor no fim do período: CBS " + moeda(saldoCbs) + ", IBS " + moeda(saldoIbs)
                    + " (pode ser compensado nos meses seguintes ou ressarcido, conforme a LC 214/2025).");
        }
        return c;
    }

    /**
     * Classificação de um grupo (mesmo NCM/NBS → mesmo tratamento):
     * <ol>
     * <li>a cClassTrib da própria nota;</li>
     * <li>sem ela, a classificação predominante nas demais notas do mesmo NCM (a que a empresa já usa);</li>
     * <li>sem nenhuma nota classificada, a sugestão pelo NCM ({@link #sugestao}): nas saídas, sem alíquota zero e sem
     * benefício de anexo que descreve produto específico quando o CNAE principal não combina (a mesma regra da
     * classificação em lote, {@link PerfilAtividade});</li>
     * <li>senão, tributação integral (000001).</li>
     * </ol>
     */
    private Escolha classificacao(Grupo g, LocalDate data, Map<String, String[]> daNota, PerfilAtividade perfil,
            Map<String, Sugestao> cache) {
        if (g.cClassTrib() != null && g.cClassTrib().matches("\\d{6}")) {
            return new Escolha(g.cst() != null ? g.cst() : g.cClassTrib().substring(0, 3), g.cClassTrib(), ORIGEM_NOTA);
        }
        String codigo = g.nbs() != null ? g.nbs() : g.ncm();
        if (codigo == null || g.tipo() == Tipo.FORA) {
            return new Escolha("000", INTEGRAL, ORIGEM_SEM_NCM);
        }
        String[] nota = daNota.get(chaveNcm(g));
        if (nota != null) {
            return new Escolha(nota[1], nota[0], ORIGEM_NCM);
        }
        Candidata s = sugestao(g, data, perfil, cache).aplicada();
        return s == null ? new Escolha("000", INTEGRAL, ORIGEM_INTEGRAL) : new Escolha(s.cst(), s.cClassTrib(), ORIGEM_SUGESTAO);
    }

    /** Saídas (vendas e devoluções de venda): a classificação é da empresa e segue a regra do CNAE. */
    private static boolean saida(Tipo t) {
        return t == Tipo.VENDA || t == Tipo.DEVOLUCAO_VENDA;
    }

    /** "S|NCM38221990": lado (saída/entrada) e NCM/NBS do grupo; null sem NCM/NBS. */
    private static String chaveNcm(Grupo g) {
        String codigo = g.nbs() != null ? "NBS" + g.nbs() : g.ncm() != null ? "NCM" + g.ncm() : null;
        return codigo == null ? null : (saida(g.tipo()) ? "S|" : "E|") + codigo;
    }

    /** Por NCM/NBS e lado: {cClassTrib, CST} predominante (pela base) nas notas que trazem a classificação. */
    static Map<String, String[]> classificacaoDasNotas(DadosProjecao d) {
        Map<String, Map<String, BigDecimal>> porNcm = new HashMap<>();
        d.grupos.forEach((g, s) -> {
            String k = chaveNcm(g);
            if (k != null && g.tipo() != Tipo.FORA && g.cClassTrib() != null && g.cClassTrib().matches("\\d{6}")) {
                String cst = g.cst() != null ? g.cst() : g.cClassTrib().substring(0, 3);
                porNcm.computeIfAbsent(k, x -> new TreeMap<>()).merge(g.cClassTrib() + "|" + cst, s.baseEstimada().abs(),
                        BigDecimal::add);
            }
        });
        Map<String, String[]> r = new HashMap<>();
        porNcm.forEach((k, v) -> {
            String melhor = null;
            for (Map.Entry<String, BigDecimal> e : v.entrySet()) {
                if (melhor == null || e.getValue().compareTo(v.get(melhor)) > 0) {
                    melhor = e.getKey();
                }
            }
            r.put(k, melhor.split("\\|"));
        });
        return r;
    }

    /**
     * Sugestão pelo NCM/NBS: a primeira classificação específica da tabela oficial (na ordem da classificação em lote)
     * admitida no documento e sem condição. Nas saídas ficam de fora, para o contador confirmar, a alíquota zero e os
     * benefícios de anexo que descrevem um produto específico quando a atividade da empresa não combina.
     */
    private Sugestao sugestao(Grupo g, LocalDate data, PerfilAtividade perfil, Map<String, Sugestao> cache) {
        String codigo = g.nbs() != null ? g.nbs() : g.ncm();
        boolean saida = saida(g.tipo());
        return cache.computeIfAbsent(chaveNcm(g) + "|" + g.modelo() + "|" + data.getYear(), k -> {
            try {
                AnaliseNomenclatura an = catalogo.analisar(g.nbs() != null ? BaseOficial.Tipo.NBS : BaseOficial.Tipo.NCM,
                        codigo, data, g.modelo());
                if (an == null || !an.valida()) {
                    return NENHUMA;
                }
                Candidata descartada = null;
                String motivo = null;
                for (Candidata x : an.especificas()) {
                    if (!x.dfeCompativel() || x.condicional()) {
                        continue;
                    }
                    String m = !saida ? null
                            : aliquotaZero(x) ? "alíquota zero: só entra com a confirmação do contador"
                                    : perfil.restringe(x) ? "o Anexo " + x.anexo() + " descreve um produto específico e a "
                                            + "atividade da empresa (CNAE principal) não combina com ele"
                                            : null;
                    if (m == null) {
                        return new Sugestao(x, descartada, motivo);
                    }
                    if (descartada == null) {
                        descartada = x;
                        motivo = m;
                    }
                }
                return new Sugestao(null, descartada, motivo);
            } catch (RuntimeException e) {
                return NENHUMA;
            }
        });
    }

    private static boolean aliquotaZero(Candidata c) {
        return c.reducaoCbs() != null && c.reducaoCbs().compareTo(CEM) >= 0;
    }

    /**
     * Venda com um benefício da tabela oficial para o NCM maior que o aplicado: soma a base em {@code naoAplicados}
     * (chave NCM|cClassTrib do benefício|motivo|cClassTrib aplicada), para a lista "a confirmar".
     */
    private void beneficioNaoAplicado(Grupo g, Escolha esc, LocalDate data, PerfilAtividade perfil, Map<String, Sugestao> cache,
            Map<String, Map<String, Object>> tabela, BigDecimal base, Map<String, BigDecimal> naoAplicados) {
        Sugestao s = sugestao(g, data, perfil, cache);
        Candidata alt = null;
        String motivo = null;
        if (s.aplicada() != null && !s.aplicada().cClassTrib().equals(esc.cClassTrib())) {
            alt = s.aplicada();
            motivo = "as notas da empresa usam " + esc.cClassTrib() + " para este NCM/NBS";
        } else if (s.descartada() != null && !s.descartada().cClassTrib().equals(esc.cClassTrib())) {
            alt = s.descartada();
            motivo = s.motivo();
        }
        if (alt == null || Valores.zeroSeNulo(alt.reducaoCbs()).compareTo(reducaoCbs(tabela.get(esc.cClassTrib()))) <= 0) {
            return;
        }
        String cod = g.nbs() != null ? g.nbs() : g.ncm();
        naoAplicados.merge(cod + "|" + alt.cClassTrib() + "|" + motivo + "|" + esc.cClassTrib(), base, BigDecimal::add);
    }

    private static BigDecimal reducaoCbs(Map<String, Object> reg) {
        return reg == null ? BigDecimal.ZERO : Valores.zeroSeNulo(J.num(reg, "percentualReducaoCbs"));
    }

    /** "Alíquota cheia", "Redução 60%", "Redução CBS 60% / IBS 40%", "Alíquota zero" (registro da tabela oficial). */
    static String tratamento(Map<String, Object> reg) {
        if (reg == null) {
            return "";
        }
        BigDecimal cbs = reducaoCbs(reg);
        BigDecimal ibs = Valores.zeroSeNulo(J.num(reg, "percentualReducaoIbsUf"));
        if (cbs.signum() == 0 && ibs.signum() == 0) {
            String t = J.str(reg, "descricaoTratamentoTributario");
            return String.valueOf(J.str(reg, "codigo")).startsWith("000") || t == null || t.isBlank() ? "Alíquota cheia" : t;
        }
        if (cbs.compareTo(CEM) >= 0 && ibs.compareTo(CEM) >= 0) {
            return "Alíquota zero";
        }
        return cbs.compareTo(ibs) == 0 ? "Redução " + percentual(cbs)
                : "Redução CBS " + percentual(cbs) + " / IBS " + percentual(ibs);
    }

    /** 60 → "60%"; 40.5 → "40,5%". */
    private static String percentual(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString().replace('.', ',') + "%";
    }

    /** Perfil de atividade pelo CNAE principal do cadastro; sem o serviço de classificação (testes), sem CNAE. */
    private PerfilEmpresa perfilDaEmpresa(String cnpj) {
        try {
            return perfis == null ? new PerfilEmpresa(PerfilAtividade.SEM_CNAE, null, null) : perfis.perfil(cnpj);
        } catch (RuntimeException e) {
            return new PerfilEmpresa(PerfilAtividade.SEM_CNAE, null, null);
        }
    }

    /** Tabela oficial de classificações (descrição e reduções); vazia se a calculadora não responder. */
    private Map<String, Map<String, Object>> tabelaClassificacoes(LocalDate data) {
        try {
            return catalogo.classificacoes(data);
        } catch (RuntimeException e) {
            return Map.of();
        }
    }

    /** Monta o quadro de vendas por classificação e a lista de benefícios a confirmar, com os avisos. */
    private static void quadroClassificacoes(Cenario c, Map<String, BigDecimal> vendasPorClasse,
            Map<String, java.util.Set<String>> ncmsPorClasse, Map<String, BigDecimal> naoAplicados,
            Map<String, Map<String, Object>> tabela, PerfilEmpresa perfil) {
        vendasPorClasse.forEach((k, v) -> {
            String[] s = k.split("\\|", 2);
            Map<String, Object> reg = tabela.get(s[0]);
            c.classificacoesVendas.add(new ResultadoProjecao.ClassificacaoVendas(s[0], reg == null ? null : J.str(reg, "descricao"),
                    tratamento(reg), s[1], ncmsPorClasse.getOrDefault(k, java.util.Set.of()).size(),
                    v.setScale(2, RoundingMode.HALF_EVEN)));
        });
        c.classificacoesVendas.sort(java.util.Comparator.comparing(ResultadoProjecao.ClassificacaoVendas::base).reversed());
        BigDecimal totalNao = BigDecimal.ZERO;
        for (Map.Entry<String, BigDecimal> e : naoAplicados.entrySet()) {
            String[] s = e.getKey().split("\\|", 4);
            c.beneficiosNaoAplicados.add(new ResultadoProjecao.BeneficioNaoAplicado(s[0], s[1], tratamento(tabela.get(s[1])), s[2],
                    s[3], e.getValue().setScale(2, RoundingMode.HALF_EVEN)));
            totalNao = totalNao.add(e.getValue());
        }
        c.beneficiosNaoAplicados.sort(java.util.Comparator.comparing(ResultadoProjecao.BeneficioNaoAplicado::base).reversed());
        if (perfil.perfil() == PerfilAtividade.SEM_CNAE) {
            c.avisos.add("A empresa não está no cadastro com a consulta de CNPJ: sem o CNAE principal, os benefícios de anexos "
                    + "que descrevem um produto específico (dispositivos médicos, insumos agropecuários, acessibilidade...) não "
                    + "entraram no cálculo. Cadastre a empresa e calcule de novo para o hub usar a atividade dela.");
        }
        if (!c.beneficiosNaoAplicados.isEmpty()) {
            c.avisos.add("Há vendas (" + moeda(totalNao) + ") de NCMs/NBS com redução ou alíquota zero na tabela oficial que não "
                    + "entraram no cálculo: alíquota zero, anexo que não combina com a atividade da empresa ou notas da empresa com "
                    + "outra classificação. Veja \"Benefícios a confirmar\"; se o benefício valer, a carga projetada fica menor.");
        }
    }

    private List<Calculo> calcularBloco(List<ItemEnvio> bloco, YearMonth mes, int municipio, String uf, CenarioPedido cp) {
        Map<String, Object> op = new LinkedHashMap<>();
        op.put("id", "projecao-" + mes);
        op.put("versao", "1.0.0");
        op.put("dhFatoGerador", mes.atDay(15) + "T12:00:00-03:00");
        op.put("municipio", municipio);
        if (uf != null) {
            op.put("uf", uf);
        }
        op.put("tpDoc", bloco.get(0).modelo());
        List<Map<String, Object>> lista = new ArrayList<>();
        for (int i = 0; i < bloco.size(); i++) {
            ItemEnvio it = bloco.get(i);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("numero", i + 1);
            if (it.nomenclatura() != null) {
                m.put(it.nomenclatura().length() == 9 ? "nbs" : "ncm", it.nomenclatura());
            }
            m.put("cst", it.cst());
            m.put("cClassTrib", it.cClassTrib());
            if (it.componentes() != null) {
                m.put("gComponentesBC", it.componentes());
            } else {
                m.put("baseCalculo", it.base());
            }
            if (cp.ano() >= 2027) {
                Map<String, Object> a = new LinkedHashMap<>();
                a.put("cbs", cp.cbs());
                a.put("ibsEstadual", cp.ibsUf());
                a.put("ibsMunicipal", cp.ibsMun());
                m.put("aliquotasNominais", a);
            }
            lista.add(m);
        }
        op.put("itens", lista);
        ApiResposta resp = calcularNaReceita(op);
        List<Calculo> r = new ArrayList<>();
        if (!resp.ok()) {
            String msg = api.mensagemErro(resp);
            bloco.forEach(it -> r.add(new Calculo(it, null, null, null, "operação recusada: " + msg)));
            return r;
        }
        Map<Integer, Object> porItem = new HashMap<>();
        for (Object obj : J.list(api.jsonObjeto(resp), "objetos")) {
            Integer n = J.inteiro(obj, "nObj");
            if (n != null) {
                porItem.put(n, obj);
            }
        }
        for (int i = 0; i < bloco.size(); i++) {
            Object obj = porItem.get(i + 1);
            ItemEnvio it = bloco.get(i);
            if (obj == null) {
                r.add(new Calculo(it, null, null, null, "a calculadora não devolveu o item"));
                continue;
            }
            String estado = J.str(obj, "estadoItem");
            if (!"CALCULADO".equals(estado) && !"CALCULO_SIMULADO".equals(estado)) {
                List<String> erros = new ArrayList<>();
                for (Object e : J.list(obj, "erros")) {
                    erros.add(J.str(e, "code") + " – " + J.str(e, "detail"));
                }
                r.add(new Calculo(it, null, null, null, erros.isEmpty() ? "item não calculado (" + estado + ")" : String.join(" | ", erros)));
                continue;
            }
            Object g = J.get(obj, "tribCalc", "IBSCBS", "gIBSCBS");
            BigDecimal ibs = Valores.zeroSeNulo(J.num(g, "gIBSUF", "vIBSUF")).add(Valores.zeroSeNulo(J.num(g, "gIBSMun", "vIBSMun")));
            r.add(new Calculo(it, Valores.zeroSeNulo(J.num(g, "vBC")), Valores.zeroSeNulo(J.num(g, "gCBS", "vCBS")), ibs, null));
        }
        return r;
    }

    // ------------------------------------------------------------------ auxiliares

    /** Soma o resultado de um item no mês, conforme a natureza (débito, crédito ou devolução). */
    private static void somarItem(Mes x, Calculo k) {
        ItemEnvio it = k.item();
        switch (it.tipo()) {
            case VENDA -> {
                x.baseVendas = x.baseVendas.add(k.vBC());
                x.debitoCbs = x.debitoCbs.add(k.cbs());
                x.debitoIbs = x.debitoIbs.add(k.ibs());
            }
            case DEVOLUCAO_VENDA -> {
                x.devolucaoVendaCbs = x.devolucaoVendaCbs.add(k.cbs());
                x.devolucaoVendaIbs = x.devolucaoVendaIbs.add(k.ibs());
            }
            case COMPRA -> {
                if (it.categoria() == Categoria.DESPESA_CONTABIL) {
                    x.creditoDespesasCbs = x.creditoDespesasCbs.add(k.cbs());
                    x.creditoDespesasIbs = x.creditoDespesasIbs.add(k.ibs());
                } else {
                    x.baseCompras = x.baseCompras.add(k.vBC());
                    x.creditoComprasCbs = x.creditoComprasCbs.add(k.cbs());
                    x.creditoComprasIbs = x.creditoComprasIbs.add(k.ibs());
                }
            }
            case DEVOLUCAO_COMPRA -> {
                x.devolucaoCompraCbs = x.devolucaoCompraCbs.add(k.cbs());
                x.devolucaoCompraIbs = x.devolucaoCompraIbs.add(k.ibs());
            }
            default -> {
                // FORA não é enviado
            }
        }
    }

    /**
     * Apuração mês a mês com o saldo credor transportado; soma os meses em {@code total} e os põe em {@code destino}.
     * Devolve o saldo credor final {CBS, IBS}.
     */
    private static BigDecimal[] apurar(java.util.Collection<Mes> meses, boolean substituiPisCofins, Mes total, List<Mes> destino) {
        BigDecimal saldoCbs = BigDecimal.ZERO;
        BigDecimal saldoIbs = BigDecimal.ZERO;
        total.mes = "Total";
        for (Mes x : meses) {
            BigDecimal liqCbs = x.getCbsBruta().subtract(x.getCreditosCbs()).subtract(saldoCbs);
            BigDecimal liqIbs = x.getIbsBruto().subtract(x.getCreditosIbs()).subtract(saldoIbs);
            x.cbsRecolher = liqCbs.max(BigDecimal.ZERO);
            x.ibsRecolher = liqIbs.max(BigDecimal.ZERO);
            saldoCbs = liqCbs.signum() < 0 ? liqCbs.negate() : BigDecimal.ZERO;
            saldoIbs = liqIbs.signum() < 0 ? liqIbs.negate() : BigDecimal.ZERO;
            x.saldoCredorCbs = saldoCbs;
            x.saldoCredorIbs = saldoIbs;
            // 2027+: CBS e IBS no lugar de PIS/Cofins (ICMS continua); 2026: valores de teste são informativos
            x.cargaCenario = substituiPisCofins ? x.cbsRecolher.add(x.ibsRecolher).add(x.icms) : x.cargaAtual;
            x.diferenca = x.cargaCenario.subtract(x.cargaAtual);
            somarTotal(total, x);
            destino.add(x);
        }
        total.saldoCredorCbs = saldoCbs;
        total.saldoCredorIbs = saldoIbs;
        return new BigDecimal[] { saldoCbs, saldoIbs };
    }

    /**
     * Município de cada estabelecimento: a empresa principal (matriz) usa o escolhido na tela; as filiais, o próprio
     * (das notas ou do SPED). Filial sem município conhecido usa o da principal.
     */
    private static Map<String, Local> locais(DadosProjecao d, Local principal) {
        Map<String, Local> r = new HashMap<>();
        for (DadosProjecao.Estabelecimento e : d.estabelecimentos.values()) {
            if (e.cnpj.equals(d.empresaCnpj) || e.municipio == null || e.municipio < 1_000_000 || e.municipio > 9_999_999) {
                r.put(e.cnpj, principal);
            } else {
                r.put(e.cnpj, new Local(e.municipio, Ufs.doMunicipio(e.municipio, e.uf)));
            }
        }
        return r;
    }

    /** Matriz primeiro; depois as filiais com mais notas. */
    static List<DadosProjecao.Estabelecimento> ordemEstabelecimentos(DadosProjecao d) {
        return d.estabelecimentos.values().stream()
                .sorted(java.util.Comparator.comparing((DadosProjecao.Estabelecimento x) -> !x.matriz())
                        .thenComparing(x -> -(x.notasEmitidas + x.notasRecebidas)).thenComparing(x -> x.cnpj))
                .toList();
    }

    /** Carga atual do estabelecimento: as apurações dos SPEDs dele (sem os valores digitados na tela, que são da empresa). */
    private static void atualDoEstabelecimento(DadosProjecao d, String cnpj, YearMonth m, Mes x) {
        Map<YearMonth, Apuracao> ap = d.apuracoesPorEstabelecimento.get(cnpj);
        Apuracao a = ap == null ? null : ap.get(m);
        x.pis = a == null ? BigDecimal.ZERO : Valores.zeroSeNulo(a.pis);
        x.cofins = a == null ? BigDecimal.ZERO : Valores.zeroSeNulo(a.cofins);
        x.icms = a == null ? BigDecimal.ZERO : Valores.zeroSeNulo(a.icms);
        Apuracao daEmpresa = d.apuracoes.get(m);
        if ((daEmpresa == null || daEmpresa.pis == null) && d.pisCofinsDasNotas()) {
            // sem a EFD Contribuições (cumulativo): o destacado nas notas do próprio estabelecimento
            Map<YearMonth, DadosProjecao.PisCofinsNotas> pn = d.pisCofinsNotasPorEstabelecimento.get(cnpj);
            DadosProjecao.PisCofinsNotas n = pn == null ? null : pn.get(m);
            if (n != null) {
                x.pis = n.pisCumulativo();
                x.cofins = n.cofinsCumulativo();
            }
        }
        x.cargaAtual = x.pis.add(x.cofins).add(x.icms);
    }

    /** PIS e Cofins das notas no mês sem a EFD Contribuições (regime cumulativo); null se não se aplica. */
    private static DadosProjecao.PisCofinsNotas pisCofinsNotas(DadosProjecao d, YearMonth m, Apuracao a) {
        return (a == null || a.pis == null) && d.pisCofinsDasNotas() ? d.pisCofinsNotas.get(m) : null;
    }

    /** Valor da conta em cada mês do histórico; sem valores nesses meses (período diferente), o total rateado por eles. */
    static Map<YearMonth, BigDecimal> valoresPorMes(ContaContabil conta, List<YearMonth> origem) {
        Map<YearMonth, BigDecimal> r = new LinkedHashMap<>();
        Map<Integer, BigDecimal> porMesDoAno = new HashMap<>();
        conta.porMes.forEach((m, v) -> porMesDoAno.merge(m.getMonthValue(), v, BigDecimal::add));
        boolean algum = origem.stream().anyMatch(m -> porMesDoAno.containsKey(m.getMonthValue()));
        if (algum) {
            for (YearMonth m : origem) {
                BigDecimal v = porMesDoAno.get(m.getMonthValue());
                if (v != null && v.signum() > 0) {
                    r.put(m, v);
                }
            }
            return r;
        }
        BigDecimal total = conta.total();
        BigDecimal parte = total.divide(BigDecimal.valueOf(origem.size()), 2, RoundingMode.HALF_EVEN);
        origem.forEach(m -> r.put(m, parte));
        return r;
    }

    private static void aplicarEstoque(Cenario c, Map<YearMonth, Mes> meses, EstoquePedido e, int ano) {
        if (e == null || e.valor() == null || e.valor().signum() <= 0 || e.percentual() == null || e.percentual().signum() <= 0) {
            return;
        }
        if (ano < 2027) {
            c.avisos.add("Crédito presumido do estoque não se aplica a 2026 (é do estoque existente na abertura de 2027).");
            return;
        }
        if (e.percentual().compareTo(CEM) > 0) {
            throw new ErroNegocio("Percentual do crédito do estoque acima de 100%.");
        }
        int parcelas = e.parcelas() == null || e.parcelas() < 1 ? 12 : Math.min(e.parcelas(), 60);
        int inicio = e.mesPrimeiraParcela() == null || e.mesPrimeiraParcela() < 1 || e.mesPrimeiraParcela() > 12 ? 2 : e.mesPrimeiraParcela();
        BigDecimal credito = e.valor().multiply(e.percentual()).divide(CEM, 2, RoundingMode.HALF_EVEN);
        BigDecimal parcela = credito.divide(BigDecimal.valueOf(parcelas), 2, RoundingMode.HALF_EVEN);
        int usadas = 0;
        for (Mes x : meses.values()) {
            int m = YearMonth.parse(x.mes).getMonthValue();
            if (m >= inicio && m < inicio + parcelas) {
                x.creditoEstoque = parcela;
                usadas++;
            }
        }
        c.avisos.add("Crédito presumido do estoque: " + moeda(credito) + " em " + parcelas + " parcela(s) de " + moeda(parcela)
                + "; " + usadas + " parcela(s) caem nos meses projetados.");
    }

    /** Tributos atuais do mês: apuração informada na tela ou a do SPED. */
    private static void atual(DadosProjecao d, YearMonth m, Parametros p, Mes x) {
        ApuracaoInformada inf = p.apuracoes() == null ? null : p.apuracoes().get(m.toString());
        Apuracao a = d.apuracoes.get(m);
        DadosProjecao.PisCofinsNotas n = pisCofinsNotas(d, m, a);
        x.pis = inf != null && inf.pis() != null ? inf.pis()
                : n != null ? n.pisCumulativo() : a == null ? BigDecimal.ZERO : Valores.zeroSeNulo(a.pis);
        x.cofins = inf != null && inf.cofins() != null ? inf.cofins()
                : n != null ? n.cofinsCumulativo() : a == null ? BigDecimal.ZERO : Valores.zeroSeNulo(a.cofins);
        x.icms = inf != null && inf.icms() != null ? inf.icms() : a == null ? BigDecimal.ZERO : Valores.zeroSeNulo(a.icms);
        x.cargaAtual = x.pis.add(x.cofins).add(x.icms);
    }

    private static void conciliacao(DadosProjecao d, List<YearMonth> origem, ResultadoProjecao r) {
        BigDecimal vendas = BigDecimal.ZERO;
        BigDecimal devolucoes = BigDecimal.ZERO;
        for (Map.Entry<Grupo, Soma> e : d.grupos.entrySet()) {
            if (!origem.contains(e.getKey().mes())) {
                continue;
            }
            if (e.getKey().tipo() == Tipo.VENDA) {
                vendas = vendas.add(e.getValue().valorOperacao());
            } else if (e.getKey().tipo() == Tipo.DEVOLUCAO_VENDA) {
                devolucoes = devolucoes.add(e.getValue().valorOperacao());
            }
        }
        r.conciliacao.put("vendas", vendas);
        r.conciliacao.put("devolucoes", devolucoes);
        r.conciliacao.put("vendasLiquidas", vendas.subtract(devolucoes));
        BigDecimal m210 = BigDecimal.ZERO;
        boolean temM210 = false;
        for (YearMonth m : origem) {
            Apuracao a = d.apuracoes.get(m);
            if (a != null && a.receitaBruta != null) {
                m210 = m210.add(a.receitaBruta);
                temM210 = true;
            }
        }
        if (temM210) {
            r.conciliacao.put("receitaEfdContribuicoes", m210);
            r.conciliacao.put("diferencaEfdContribuicoes", vendas.subtract(devolucoes).subtract(m210));
        }
        BigDecimal contabil = BigDecimal.ZERO;
        boolean temContabil = false;
        for (ContaContabil c : d.contas) {
            if (c.tipo == ContaContabil.Tipo.RECEITA && !c.sintetica) {
                for (Map.Entry<YearMonth, BigDecimal> v : valoresPorMes(c, origem).entrySet()) {
                    contabil = contabil.add(v.getValue());
                    temContabil = true;
                }
            }
        }
        if (temContabil) {
            r.conciliacao.put("receitaContabil", contabil);
        }
    }

    private void premissas(ResultadoProjecao r, DadosProjecao d, Parametros p, BigDecimal fv, BigDecimal fc) {
        List<String> l = r.premissas;
        l.add("Histórico de " + r.periodoOrigem + " repetido mês a mês no ano de cada cenário"
                + (fv.compareTo(BigDecimal.ONE) != 0 || fc.compareTo(BigDecimal.ONE) != 0
                        ? ", com ajuste de " + pct(fv) + " nas vendas e " + pct(fc) + " nas compras e despesas" : "")
                + ".");
        l.add("IBS e CBS de cada item calculados pela calculadora oficial da Receita (" + api.baseUrl(Api.RG)
                + "), com o movimento agregado por mês, natureza, documento, NCM/NBS e classificação: pode haver diferença "
                + "de centavos em relação ao cálculo nota a nota.");
        l.add("Base de cálculo: nos itens de NF-e/NFC-e com NCM, a calculadora monta a base a partir dos componentes das notas "
                + "(produtos, frete, seguro, outras despesas, descontos, ICMS, PIS/Cofins...) conforme a vigência de cada tributo no "
                + "ano; nos demais (resumo do SPED sem NCM, energia, comunicação, fretes, serviços e despesas), a base enviada é "
                + "valor − descontos − ICMS (LC 214/2025, art. 12, § 2º), porque sem NCM a calculadora não aplica as deduções. "
                + "Nas NFS-e (padrão nacional ou municipal ABRASF), a base é o valor do serviço − desconto incondicional − ISS "
                + "(até 2032); NFS-e canceladas ou substituídas ficam fora.");
        l.add("Classificação: a das notas quando informada; senão a sugerida pelo NCM/NBS (anexo da LC 214/2025, como na "
                + "classificação em lote); sem anexo, 000001 (tributação integral).");
        l.add("Créditos: compras e aquisições com CFOP de aquisição (mercadorias, insumos, ativo, uso e consumo, energia, "
                + "comunicação, fretes e serviços), menos as devoluções; compras de fornecedores do Simples não entram. Despesas do "
                + "balancete só entram quando marcadas, com a classificação escolhida. O crédito depende da extinção do débito "
                + "pelo fornecedor e da documentação.");
        l.add("Tributos atuais: PIS e Cofins a recolher (EFD Contribuições, M200/M600) e ICMS a recolher (EFD ICMS/IPI, E110), "
                + "ou os valores informados na tela. Em 2027 em diante a CBS substitui o PIS e a Cofins; o ICMS do histórico é mantido. "
                + "O ISS dos serviços não entra na comparação: fica igual até 2028 e cai de 2029 a 2032, redução que o estudo não mostra. "
                + "Não considera IPI, Imposto Seletivo, IRPJ/CSLL nem regimes específicos.");
        if (p.estoque() != null && p.estoque().valor() != null && p.estoque().valor().signum() > 0) {
            l.add("Crédito presumido do estoque (LC 214/2025, art. 381): " + moeda(p.estoque().valor()) + " × "
                    + p.estoque().percentual().stripTrailingZeros().toPlainString().replace('.', ',')
                    + "%, percentual informado pelo escritório – confirme na lei o percentual do regime da empresa"
                    + ("2".equals(d.incidencia) ? " (a EFD Contribuições indica regime cumulativo)" : "") + ".");
            r.estoque.put("valor", p.estoque().valor());
            r.estoque.put("percentual", p.estoque().percentual());
            r.estoque.put("parcelas", p.estoque().parcelas());
            r.estoque.put("mesPrimeiraParcela", p.estoque().mesPrimeiraParcela());
            r.estoque.put("credito", p.estoque().valor().multiply(p.estoque().percentual()).divide(CEM, 2, RoundingMode.HALF_EVEN));
        }
        if (props.cenarioCbs() != null && props.cenarioCbs().aliquota() != null && props.cenarioCbs().aliquota().signum() > 0) {
            BigDecimal ref = props.cenarioCbs().aliquota();
            l.add("Cenário de 2027: CBS de " + ref.stripTrailingZeros().toPlainString().replace('.', ',') + "% (alíquota de "
                    + "referência do cenário) reduzida em 0,1 ponto percentual = " + cbsEm2027(ref).stripTrailingZeros().toPlainString()
                            .replace('.', ',')
                    + "%, e IBS de 0,05% estadual + 0,05% municipal, como manda o ADCT, art. 127 (EC 132/2023) para 2027 e 2028.");
        }
        l.add("Cenário de 2026 (alíquota de teste): valores informativos – em 2026 a CBS e o IBS de teste não aumentam a carga; a "
                + "comparação mantém PIS, Cofins e ICMS.");
    }

    private static String pct(BigDecimal fator) {
        return (fator.subtract(BigDecimal.ONE).multiply(CEM).setScale(2, RoundingMode.HALF_EVEN).stripTrailingZeros()
                .toPlainString() + "%").replace('.', ',');
    }

    private static Map<String, BigDecimal> escalar(Map<String, BigDecimal> c, BigDecimal fator) {
        Map<String, BigDecimal> r = new LinkedHashMap<>();
        c.forEach((k, v) -> {
            BigDecimal x = v.multiply(fator).setScale(2, RoundingMode.HALF_EVEN);
            if (x.signum() != 0) {
                r.put(k, x);
            }
        });
        return r;
    }

    private static BigDecimal[] somar3(BigDecimal[] a, BigDecimal[] b) {
        return new BigDecimal[] { a[0].add(b[0]), a[1].add(b[1]), a[2].add(b[2]) };
    }

    private static void somarTotal(Mes t, Mes x) {
        t.pis = t.pis.add(x.pis);
        t.cofins = t.cofins.add(x.cofins);
        t.icms = t.icms.add(x.icms);
        t.cargaAtual = t.cargaAtual.add(x.cargaAtual);
        t.baseVendas = t.baseVendas.add(x.baseVendas);
        t.debitoCbs = t.debitoCbs.add(x.debitoCbs);
        t.debitoIbs = t.debitoIbs.add(x.debitoIbs);
        t.devolucaoVendaCbs = t.devolucaoVendaCbs.add(x.devolucaoVendaCbs);
        t.devolucaoVendaIbs = t.devolucaoVendaIbs.add(x.devolucaoVendaIbs);
        t.baseCompras = t.baseCompras.add(x.baseCompras);
        t.creditoComprasCbs = t.creditoComprasCbs.add(x.creditoComprasCbs);
        t.creditoComprasIbs = t.creditoComprasIbs.add(x.creditoComprasIbs);
        t.devolucaoCompraCbs = t.devolucaoCompraCbs.add(x.devolucaoCompraCbs);
        t.devolucaoCompraIbs = t.devolucaoCompraIbs.add(x.devolucaoCompraIbs);
        t.creditoDespesasCbs = t.creditoDespesasCbs.add(x.creditoDespesasCbs);
        t.creditoDespesasIbs = t.creditoDespesasIbs.add(x.creditoDespesasIbs);
        t.creditoEstoque = t.creditoEstoque.add(x.creditoEstoque);
        t.cbsRecolher = t.cbsRecolher.add(x.cbsRecolher);
        t.ibsRecolher = t.ibsRecolher.add(x.ibsRecolher);
        t.cargaCenario = t.cargaCenario.add(x.cargaCenario);
        t.diferenca = t.diferenca.add(x.diferenca);
    }

    static String moeda(BigDecimal v) {
        return "R$ " + String.format(java.util.Locale.of("pt", "BR"), "%,.2f", v == null ? BigDecimal.ZERO : v);
    }

    /** Chamada à calculadora oficial, com as respostas boas guardadas (ver {@link #respostas}). */
    private ApiResposta calcularNaReceita(Map<String, Object> op) {
        byte[] corpo = api.paraJson(op);
        String chave;
        try {
            chave = catalogo.versaoDaBase() + "|" + java.util.HexFormat.of()
                    .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(corpo));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        ApiResposta guardada = respostas.get(chave);
        if (guardada != null) {
            acertos.incrementAndGet();
            return guardada;
        }
        ApiResposta resp = api.postJson(Api.RG, EndpointsReceita.RG_CALCULO_OBSERVABILIDADE, corpo);
        if (resp.ok()) {
            respostas.put(chave, resp);
        }
        return resp;
    }

    /**
     * Período do histórico usado, do mês mais antigo ao mais recente. Os meses chegam na ordem do mês do ano (jan → dez):
     * com dezembro/2025 e janeiro a novembro/2026, a capa do estudo dizia "janeiro de 2026 a dezembro de 2025".
     */
    static String periodoDoHistorico(List<YearMonth> meses) {
        return java.util.Collections.min(meses) + " a " + java.util.Collections.max(meses);
    }
}
