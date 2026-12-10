package br.com.escritorio.hubfiscal.projecao;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import br.com.escritorio.hubfiscal.empresa.EmpresaService;
import br.com.escritorio.hubfiscal.excel.Planilha;
import br.com.escritorio.hubfiscal.excel.Planilha.Coluna;
import br.com.escritorio.hubfiscal.excel.Planilha.Tipo;
import br.com.escritorio.hubfiscal.projecao.ResultadoProjecao.Cenario;
import br.com.escritorio.hubfiscal.projecao.ResultadoProjecao.Mes;

/**
 * Planilha da projeção: Resumo (empresa, premissas, comparativo por cenário, conciliação e estoque), uma aba mensal por
 * cenário, créditos por categoria, despesas do balancete, itens recusados pela calculadora e o movimento fora da
 * projeção (por CFOP).
 */
public final class ProjecaoExcel {

    private ProjecaoExcel() {
    }

    public static byte[] gerar(ResultadoProjecao r) {
        try (Planilha p = new Planilha()) {
            resumo(p, r);
            int n = 0;
            for (Cenario c : r.cenarios) {
                n++;
                mensal(p, c, "Cenário " + n + " – mensal");
                if (!c.estabelecimentos.isEmpty()) {
                    porEstabelecimento(p, c, "Cenário " + n + " – por estab.");
                }
            }
            categorias(p, r);
            classificacoes(p, r);
            despesas(p, r);
            recusados(p, r);
            fora(p, r);
            return p.bytes();
        }
    }

    private static void resumo(Planilha p, ResultadoProjecao r) {
        Planilha.Resumo res = p.novoResumo("Resumo", "Projeção do IBS e da CBS – estudo comparativo")
                .par("Empresa", (r.empresa.get("nome") == null ? "" : r.empresa.get("nome")) + " – CNPJ "
                        + EmpresaService.formatarCnpj(String.valueOf(r.empresa.get("cnpj"))))
                .par("Histórico usado", r.periodoOrigem)
                .par("Gerado em", r.geradoEm);
        res.vazio().subtitulo("Comparativo por cenário");
        List<Object[]> linhas = new ArrayList<>();
        for (Cenario c : r.cenarios) {
            Mes t = c.total;
            linhas.add(new Object[] { c.rotulo, t.cargaAtual, t.cargaCenario, t.diferenca, variacao(t) });
        }
        res.tabela(List.of("Cenário", "Carga atual", "Carga no cenário", "Diferença", "Variação"),
                List.of(Tipo.TEXTO_LONGO, Tipo.MOEDA, Tipo.MOEDA, Tipo.MOEDA, Tipo.PROPORCAO), linhas, false);
        for (Cenario c : r.cenarios) {
            Mes t = c.total;
            res.vazio().subtitulo(c.rotulo)
                    .par("CBS bruta (vendas − devoluções)", ProjecaoService.moeda(t.getCbsBruta()))
                    .par("Crédito de CBS das compras", c.semNotasDeCompra ? "não estimado (nenhuma nota de compra enviada)"
                            : ProjecaoService.moeda(t.creditoComprasCbs))
                    .par("Estorno de CBS – devoluções de compra", ProjecaoService.moeda(t.devolucaoCompraCbs.negate()))
                    .par("Créditos de CBS (compras − estornos + despesas + estoque)", ProjecaoService.moeda(t.getCreditosCbs()))
                    .par("CBS a recolher", ProjecaoService.moeda(t.cbsRecolher))
                    .par("IBS bruto / créditos / a recolher", ProjecaoService.moeda(t.getIbsBruto()) + " / "
                            + ProjecaoService.moeda(t.getCreditosIbs()) + " / " + ProjecaoService.moeda(t.ibsRecolher))
                    .par("Calculadora oficial", c.itensCalculados + " item(ns) calculados em " + c.chamadas + " chamada(s)"
                            + (c.rejeitados.isEmpty() ? "" : "; " + c.rejeitados.size() + " recusado(s) (aba \"Recusados\")"));
            if (!c.estabelecimentos.isEmpty()) {
                // matriz, filiais e o consolidado no fim
                List<Object[]> le = new ArrayList<>();
                for (ResultadoProjecao.PorEstabelecimento e : c.estabelecimentos) {
                    le.add(resumoEstab(e.getRotulo(), e.total));
                }
                le.add(resumoEstab("CONSOLIDADO (empresa)", t));
                res.vazio().subtitulo("Por estabelecimento – " + c.rotulo)
                        .tabela(List.of("Estabelecimento", "Carga atual", "Base das vendas", "CBS bruta", "Créditos de CBS",
                                "CBS a recolher", "IBS a recolher", "ICMS", "Carga no cenário", "Diferença"),
                                List.of(Tipo.TEXTO_LONGO, Tipo.MOEDA, Tipo.MOEDA, Tipo.MOEDA, Tipo.MOEDA, Tipo.MOEDA, Tipo.MOEDA,
                                        Tipo.MOEDA, Tipo.MOEDA, Tipo.MOEDA),
                                le, false);
            }
            c.avisos.forEach(a -> res.par("", a));
        }
        res.vazio().subtitulo("Conciliação das vendas");
        Map<String, BigDecimal> k = r.conciliacao;
        res.par("Vendas (notas)", ProjecaoService.moeda(k.get("vendas")))
                .par("Devoluções de vendas", ProjecaoService.moeda(k.get("devolucoes")))
                .par("Vendas líquidas", ProjecaoService.moeda(k.get("vendasLiquidas")));
        if (k.containsKey("receitaEfdContribuicoes")) {
            res.par("Receita bruta na EFD Contribuições (M210)", ProjecaoService.moeda(k.get("receitaEfdContribuicoes")))
                    .par("Diferença (vendas líquidas − M210)", ProjecaoService.moeda(k.get("diferencaEfdContribuicoes")));
        }
        if (k.containsKey("receitaContabil")) {
            res.par("Receitas na contabilidade", ProjecaoService.moeda(k.get("receitaContabil")));
        }
        if (!r.estoque.isEmpty()) {
            res.vazio().subtitulo("Crédito presumido do estoque (art. 381)")
                    .par("Estoque", ProjecaoService.moeda((BigDecimal) r.estoque.get("valor")))
                    .par("Percentual informado", String.valueOf(r.estoque.get("percentual")).replace('.', ',') + "%")
                    .par("Crédito", ProjecaoService.moeda((BigDecimal) r.estoque.get("credito")));
        }
        res.vazio().subtitulo("Premissas");
        r.premissas.forEach(x -> res.par("", x));
        if (!r.avisos.isEmpty()) {
            res.vazio().subtitulo("Avisos da importação");
            r.avisos.forEach(x -> res.par("", x));
        }
        res.vazio().subtitulo("Arquivos lidos");
        r.arquivos.forEach(res::par);
    }

    private static BigDecimal variacao(Mes t) {
        return t.cargaAtual.signum() == 0 ? null : t.diferenca.divide(t.cargaAtual, 4, RoundingMode.HALF_EVEN);
    }

    private static void mensal(Planilha p, Cenario c, String aba) {
        List<Coluna> cols = List.of(Coluna.texto("Mês projetado", 12), Coluna.texto("Mês do histórico", 12),
                Coluna.moeda("PIS"), Coluna.moeda("Cofins"), Coluna.moeda("ICMS"), Coluna.moeda("Carga atual"),
                Coluna.moeda("Base das vendas"), Coluna.moeda("CBS bruta"), Coluna.moeda("Crédito CBS compras"), Coluna.moeda("Estorno CBS – devolução de compras"),
                Coluna.moeda("Crédito CBS despesas"), Coluna.moeda("Crédito CBS estoque"), Coluna.moeda("CBS a recolher"),
                Coluna.moeda("IBS bruto"), Coluna.moeda("Créditos IBS"), Coluna.moeda("IBS a recolher"),
                Coluna.moeda("Carga no cenário"), Coluna.moeda("Diferença"));
        List<Object[]> linhas = new ArrayList<>();
        for (Mes m : c.meses) {
            linhas.add(linha(m.mes, m.mesOrigem, m));
        }
        linhas.add(linha("TOTAL GERAL", "", c.total));
        p.abaTabela(aba, cols, linhas, -1, 1);
    }

    private static Object[] resumoEstab(String rotulo, Mes t) {
        return new Object[] { rotulo, t.cargaAtual, t.baseVendas, t.getCbsBruta(), t.getCreditosCbs(), t.cbsRecolher, t.ibsRecolher,
                t.icms, t.cargaCenario, t.diferenca };
    }

    /** Mês a mês de cada estabelecimento (matriz primeiro) e, no fim, o consolidado da empresa. */
    private static void porEstabelecimento(Planilha p, Cenario c, String aba) {
        List<Coluna> cols = new ArrayList<>();
        cols.add(Coluna.texto("Estabelecimento", 44));
        cols.addAll(List.of(Coluna.texto("Mês projetado", 12), Coluna.texto("Mês do histórico", 12),
                Coluna.moeda("PIS"), Coluna.moeda("Cofins"), Coluna.moeda("ICMS"), Coluna.moeda("Carga atual"),
                Coluna.moeda("Base das vendas"), Coluna.moeda("CBS bruta"), Coluna.moeda("Crédito CBS compras"), Coluna.moeda("Estorno CBS – devolução de compras"),
                Coluna.moeda("Crédito CBS despesas"), Coluna.moeda("Crédito CBS estoque"), Coluna.moeda("CBS a recolher"),
                Coluna.moeda("IBS bruto"), Coluna.moeda("Créditos IBS"), Coluna.moeda("IBS a recolher"),
                Coluna.moeda("Carga no cenário"), Coluna.moeda("Diferença")));
        List<Object[]> linhas = new ArrayList<>();
        for (ResultadoProjecao.PorEstabelecimento e : c.estabelecimentos) {
            String rot = e.getRotulo();
            for (Mes m : e.meses) {
                linhas.add(comEstab(rot, linha(m.mes, m.mesOrigem, m)));
            }
            linhas.add(comEstab(rot, linha("TOTAL", "", e.total)));
        }
        for (Mes m : c.meses) {
            linhas.add(comEstab("CONSOLIDADO (empresa)", linha(m.mes, m.mesOrigem, m)));
        }
        linhas.add(comEstab("CONSOLIDADO (empresa)", linha("TOTAL GERAL", "", c.total)));
        p.abaTabela(aba, cols, linhas, -1, 1);
    }

    private static Object[] comEstab(String rotulo, Object[] linha) {
        Object[] r = new Object[linha.length + 1];
        r[0] = rotulo;
        System.arraycopy(linha, 0, r, 1, linha.length);
        return r;
    }

    private static Object[] linha(String mes, String origem, Mes m) {
        return new Object[] { mes, origem, m.pis, m.cofins, m.icms, m.cargaAtual, m.baseVendas, m.getCbsBruta(),
                m.creditoComprasCbs, m.devolucaoCompraCbs.negate(), m.creditoDespesasCbs, m.creditoEstoque, m.cbsRecolher,
                m.getIbsBruto(), m.getCreditosIbs(), m.ibsRecolher, m.cargaCenario, m.diferenca };
    }

    private static void categorias(Planilha p, ResultadoProjecao r) {
        List<Coluna> cols = List.of(Coluna.texto("Cenário", 34), Coluna.texto("Natureza", 24), Coluna.texto("Categoria", 26),
                Coluna.numero("Itens"), Coluna.moeda("Base"), Coluna.moeda("CBS"), Coluna.moeda("IBS"));
        List<Object[]> linhas = new ArrayList<>();
        for (Cenario c : r.cenarios) {
            c.porCategoria.forEach(l -> linhas.add(new Object[] { c.rotulo, l.natureza(), l.categoria(), l.itens(), l.base(), l.cbs(),
                    l.ibs() }));
        }
        p.abaTabela("Por categoria", cols, linhas, -1, 1);
    }

    /** Vendas por classificação aplicada e benefícios a confirmar (fora do cálculo). */
    private static void classificacoes(Planilha p, ResultadoProjecao r) {
        List<Coluna> cols = List.of(Coluna.texto("Cenário", 34), Coluna.texto("cClassTrib", 10), Coluna.textoLongo("Descrição", 50),
                Coluna.texto("Tratamento", 22), Coluna.texto("Origem da classificação", 44), Coluna.numero("NCMs/NBS"),
                Coluna.moeda("Base de vendas"));
        List<Object[]> linhas = new ArrayList<>();
        for (Cenario c : r.cenarios) {
            c.classificacoesVendas.forEach(x -> linhas.add(new Object[] { c.rotulo, x.cClassTrib(), x.descricao(), x.tratamento(),
                    x.origem(), x.ncms(), x.base() }));
        }
        if (linhas.isEmpty()) {
            linhas.add(new Object[] { "Nenhuma venda com NCM/NBS no envio." });
        }
        p.abaTabela("Vendas por classificação", cols, linhas, -1, 1);

        List<Coluna> colsB = List.of(Coluna.texto("Cenário", 34), Coluna.texto("NCM/NBS", 12), Coluna.texto("Benefício (cClassTrib)", 14),
                Coluna.texto("Tratamento", 22), Coluna.texto("Aplicada", 10), Coluna.textoLongo("Por que ficou fora", 70),
                Coluna.moeda("Base de vendas"));
        List<Object[]> lb = new ArrayList<>();
        for (Cenario c : r.cenarios) {
            c.beneficiosNaoAplicados.forEach(x -> lb.add(new Object[] { c.rotulo, x.ncm(), x.cClassTrib(), x.tratamento(), x.aplicada(),
                    x.motivo(), x.base() }));
        }
        if (lb.isEmpty()) {
            lb.add(new Object[] { "Nenhum benefício da tabela oficial ficou fora do cálculo." });
        }
        p.abaTabela("Benefícios a confirmar", colsB, lb, -1, 1);
    }

    private static void despesas(Planilha p, ResultadoProjecao r) {
        List<Coluna> cols = List.of(Coluna.texto("Cenário", 34), Coluna.texto("Conta", 14), Coluna.textoLongo("Descrição", 40),
                Coluna.texto("Origem", 30), Coluna.texto("cClassTrib", 10), Coluna.numero("Documento"), Coluna.moeda("Base"),
                Coluna.moeda("Crédito CBS"), Coluna.moeda("Crédito IBS"));
        List<Object[]> linhas = new ArrayList<>();
        for (Cenario c : r.cenarios) {
            c.despesas.forEach(d -> linhas.add(new Object[] { c.rotulo, d.conta(), d.descricao(), d.origem(), d.cClassTrib(), d.modelo(),
                    d.valor(), d.cbs(), d.ibs() }));
        }
        if (linhas.isEmpty()) {
            linhas.add(new Object[] { "Nenhuma despesa do balancete marcada como geradora de crédito." });
        }
        p.abaTabela("Despesas do balancete", cols, linhas, -1, 1);
    }

    private static void recusados(Planilha p, ResultadoProjecao r) {
        List<Coluna> cols = List.of(Coluna.texto("Cenário", 34), Coluna.texto("Mês", 10), Coluna.texto("Natureza", 22),
                Coluna.texto("NCM/NBS ou conta", 16), Coluna.texto("cClassTrib", 10), Coluna.numero("Documento"),
                Coluna.moeda("Base estimada"), Coluna.textoLongo("Motivo (calculadora oficial)", 70));
        List<Object[]> linhas = new ArrayList<>();
        for (Cenario c : r.cenarios) {
            c.rejeitados.forEach(x -> linhas.add(new Object[] { c.rotulo, x.mes(), x.natureza(), x.nomenclatura(), x.cClassTrib(),
                    x.modelo(), x.baseEstimada(), x.mensagem() }));
        }
        if (linhas.isEmpty()) {
            linhas.add(new Object[] { "Nenhum item recusado: a calculadora oficial calculou todo o movimento." });
        }
        p.abaTabela("Recusados", cols, linhas, -1, 1);
    }

    private static void fora(Planilha p, ResultadoProjecao r) {
        List<Coluna> cols = List.of(Coluna.texto("CFOP", 10), Coluna.moeda("Valor das operações"));
        List<Object[]> linhas = new ArrayList<>();
        r.foraPorCfop.forEach((cfop, v) -> linhas.add(new Object[] { cfop, v }));
        if (linhas.isEmpty()) {
            linhas.add(new Object[] { "Nenhum lançamento fora da projeção." });
        }
        p.abaTabela("Fora da projeção (CFOP)", cols, linhas, -1, 1);
    }
}
