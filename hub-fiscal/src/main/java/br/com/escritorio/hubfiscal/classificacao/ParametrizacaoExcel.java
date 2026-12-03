package br.com.escritorio.hubfiscal.classificacao;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import br.com.escritorio.hubfiscal.catalogo.CatalogoService;
import br.com.escritorio.hubfiscal.empresa.EmpresaService;
import br.com.escritorio.hubfiscal.excel.Planilha;
import br.com.escritorio.hubfiscal.excel.Planilha.Coluna;
import br.com.escritorio.hubfiscal.excel.Planilha.Tipo;

/**
 * Planilha para parametrizar o ERP: uma linha por produto × CFOP × classificação usada nas saídas, com a situação de
 * cada uma. Só as linhas "Pronto" trazem o CST e o cClassTrib a parametrizar: aceitos pela calculadora oficial e sem
 * pendência. As demais dizem o que corrigir, decidir ou conferir antes.
 */
public final class ParametrizacaoExcel {

    /** Situação de uma linha, na ordem em que aparecem (o que exige ação primeiro). */
    enum Situacao {
        CORRIGIR("Corrigir", "F8B4B4", "A Receita rejeita a combinação usada nas notas (ou o NCM/NBS é inválido). Corrigir antes de parametrizar."),
        DECIDIR("Decidir", "FCE7A6", "Há mais de uma classificação aceita pela Receita (ex.: NCM em dois anexos) ou a nota não traz a classificação. O responsável técnico escolhe."),
        CONFERIR("Conferir operação", "FDD9B5", "Aceito pela Receita, mas o CFOP indica remessa, transferência ou bonificação com outra classificação. Confirmar o tratamento da operação."),
        PRONTO("Pronto", "8FD19E", "Aceito pela calculadora oficial e sem pendência: pode ser parametrizado com o CST e o cClassTrib indicados.");

        final String rotulo;
        final String cor;
        final String explicacao;

        Situacao(String rotulo, String cor, String explicacao) {
            this.rotulo = rotulo;
            this.cor = cor;
            this.explicacao = explicacao;
        }
    }

    record Linha(Situacao situacao, String motivo, LinhaClassificacao item, LinhaClassificacao.Operacao op, String oficial) {
    }

    private ParametrizacaoExcel() {
    }

    /** Uma linha por produto × CFOP × classificação das saídas (ou da sugestão, quando o item não teve saída). */
    static List<Linha> linhas(ResultadoClassificacao r) {
        List<Linha> ls = new ArrayList<>();
        for (LinhaClassificacao l : r.linhas) {
            List<LinhaClassificacao.Operacao> ops = l.operacoes.isEmpty()
                    ? List.of(new LinhaClassificacao.Operacao(null, null, null, 0, BigDecimal.ZERO))
                    : l.operacoes;
            for (LinhaClassificacao.Operacao o : ops) {
                ls.add(avaliar(l, o));
            }
        }
        ls.sort(Comparator.comparing((Linha x) -> x.situacao())
                .thenComparing(x -> x.item().donoNome == null ? "" : x.item().donoNome)
                .thenComparing(x -> x.item().codigo == null ? "" : x.item().codigo)
                .thenComparing(x -> x.op().cfop() == null ? "" : x.op().cfop()));
        return ls;
    }

    private static Linha avaliar(LinhaClassificacao l, LinhaClassificacao.Operacao o) {
        if (l.status == StatusClassificacao.INVALIDO || l.status == StatusClassificacao.SEM_NOMENCLATURA) {
            return new Linha(Situacao.CORRIGIR, l.revisar, l, o, null);
        }
        if (o.cClassTrib() == null) {
            String sug = l.cClassTribSugerido == null ? "" : " Sugestão do hub para venda normal: " + l.cstSugerido + "/"
                    + l.cClassTribSugerido + (l.oficialSugerido == null ? "" : " (" + l.oficialSugerido + ")") + ".";
            return new Linha(Situacao.DECIDIR, (o.cfop() == null && o.itens() == 0
                    ? "Item sem saída nos arquivos (só cadastro ou entrada)." : "As notas não trazem a classificação.")
                    + sug, l, o, null);
        }
        String oficial = l.oficialPorPar.get(o.cst() + "/" + o.cClassTrib());
        if (oficial == null || oficial.startsWith("Não conferida")) {
            return new Linha(Situacao.DECIDIR, "Combinação não conferida na calculadora oficial"
                    + (oficial == null ? "" : ": " + oficial.substring(oficial.indexOf(':') + 1).trim())
                    + ". Processe os arquivos de novo com a calculadora no ar.", l, o, oficial);
        }
        boolean venda = o.cfop() == null || Cfops.venda(o.cfop());
        if (oficial.startsWith("Rejeitada")) {
            String sug = venda && l.cClassTribSugerido != null && l.oficialSugerido != null && l.oficialSugerido.startsWith("Aceita")
                    ? " Sugestão do hub para a venda: " + l.cstSugerido + "/" + l.cClassTribSugerido + " (aceita pela Receita)."
                    : "";
            return new Linha(Situacao.CORRIGIR, oficial + "." + sug, l, o, oficial);
        }
        Cfops.Indicacao ind = o.cfop() == null ? null : Cfops.indicacao(o.cfop());
        if (ind != null && ind.cClassTrib() != null && !ind.cClassTrib().equals(o.cClassTrib())) {
            return new Linha(Situacao.CONFERIR, CatalogoService.ORIENTACAO_HUB + ind.descricao() + ". Nas notas: "
                    + o.cst() + "/" + o.cClassTrib() + ", aceito pela Receita para o NCM/NBS.", l, o, oficial);
        }
        if (venda && l.status == StatusClassificacao.REVISAR) {
            return new Linha(Situacao.DECIDIR, l.revisar, l, o, oficial);
        }
        String motivo = "Aceito pela calculadora oficial.";
        if (o.cClassTrib().startsWith("2")) {
            motivo += " Benefício: o produto deve corresponder ao item do anexo (confira os requisitos legais).";
        }
        return new Linha(Situacao.PRONTO, motivo, l, o, oficial);
    }

    public static byte[] gerar(ResultadoClassificacao r) {
        List<Linha> ls = linhas(r);
        try (Planilha p = new Planilha()) {
            for (Situacao s : Situacao.values()) {
                p.corStatus(s.rotulo, s.cor);
            }
            Map<Situacao, int[]> qtd = new EnumMap<>(Situacao.class);
            Map<Situacao, BigDecimal> valor = new EnumMap<>(Situacao.class);
            for (Linha x : ls) {
                qtd.computeIfAbsent(x.situacao(), k -> new int[1])[0]++;
                valor.merge(x.situacao(), x.op().valor(), BigDecimal::add);
            }
            List<Object[]> painel = new ArrayList<>();
            for (Situacao s : Situacao.values()) {
                painel.add(new Object[] { s.rotulo, qtd.getOrDefault(s, new int[1])[0],
                        BigDecimal.valueOf(qtd.getOrDefault(s, new int[1])[0]).divide(BigDecimal.valueOf(Math.max(ls.size(), 1)),
                                4, java.math.RoundingMode.HALF_EVEN),
                        valor.getOrDefault(s, BigDecimal.ZERO), s.explicacao });
            }
            p.novoResumo("Resumo", "Parametrização do ERP (IBS/CBS)")
                    .par("Data de referência (vigência)", r.dataReferencia)
                    .par("Gerado em", r.geradoEm)
                    .par("Linhas", ls.size() + " (produto × CFOP × classificação nas saídas)")
                    .vazio().subtitulo("Situação das linhas")
                    .tabela(List.of("Situação", "Linhas", "% das linhas", "Valor nas notas", "O que significa"),
                            List.of(Tipo.TEXTO, Tipo.NUMERO, Tipo.PROPORCAO, Tipo.MOEDA, Tipo.TEXTO_LONGO), painel, false)
                    .vazio().subtitulo("Como usar")
                    .par("No ERP", "Parametrize só as linhas \"Pronto\", com o CST e o cClassTrib das colunas \"a "
                            + "parametrizar\", por produto e CFOP. A mesma mercadoria pode ter classificações diferentes "
                            + "por operação (venda, transferência, remessa).")
                    .par("Demais linhas", "Corrigir, Decidir e Conferir operação precisam de análise do responsável "
                            + "técnico antes (a coluna \"O que fazer\" diz o motivo).")
                    .par("Cobertura", "Só as operações que aparecem nos arquivos enviados. Produtos sem movimento e "
                            + "operações que não ocorreram no período (ex.: exportação, venda a órgão público) não estão "
                            + "aqui: inclua o SPED do período para cobrir o cadastro inteiro.")
                    .par("Validade", "Classificações conferidas na calculadora oficial da Receita na data de referência. "
                            + "A tabela oficial muda: gere de novo periodicamente.")
                    .par("Base", "Aceito pela calculadora oficial = o NCM/NBS consta da classificação e a combinação é "
                            + "calculada pela Receita. O direito ao benefício (enquadramento no item do anexo e demais "
                            + "requisitos) é responsabilidade do responsável técnico.");

            // ordem pedida pelo escritório (03/12): identificação do item, movimento, classificação e, por fim, a situação
            List<Coluna> cols = List.of(Coluna.texto("Empresa", 26), Coluna.texto("CNPJ", 19),
                    Coluna.textoLongo("Descrição do item", 38), Coluna.texto("NCM/NBS", 11),
                    Coluna.texto("Código do item", 16), Coluna.texto("CFOP", 7), Coluna.texto("Operação", 20),
                    Coluna.numero("Itens nas notas"), Coluna.moeda("Valor nas notas"), Coluna.texto("CST nas notas", 9),
                    Coluna.texto("CST a parametrizar", 10), Coluna.texto("cClassTrib nas notas", 11),
                    Coluna.texto("cClassTrib a parametrizar", 12), Coluna.textoLongo("Descrição do cClassTrib", 40),
                    Coluna.textoLongo("O que fazer", 60), Coluna.texto("Situação", 18));
            List<Object[]> linhas = new ArrayList<>();
            for (Linha x : ls) {
                LinhaClassificacao l = x.item();
                LinhaClassificacao.Operacao o = x.op();
                boolean pronto = x.situacao() == Situacao.PRONTO;
                linhas.add(new Object[] { l.donoNome, EmpresaService.formatarCnpj(l.donoCnpj), l.descricao,
                        l.nomenclatura, l.codigo, o.cfop(), operacao(o.cfop()), o.itens(), o.valor(), o.cst(),
                        pronto ? o.cst() : null, o.cClassTrib(), pronto ? o.cClassTrib() : null,
                        o.cClassTrib() == null ? null : r.descricoesClassTrib.get(o.cClassTrib()), x.motivo(),
                        x.situacao().rotulo });
            }
            p.abaTabela("Parametrização ERP", cols, linhas, cols.size() - 1, 3);
            return p.bytes();
        }
    }

    /** Nome da operação pelo CFOP (venda, transferência, remessa...). */
    static String operacao(String cfop) {
        if (cfop == null) {
            return "Saída sem CFOP";
        }
        if (Cfops.venda(cfop)) {
            return "Venda";
        }
        Cfops.Indicacao ind = Cfops.indicacao(cfop);
        if (ind == null) {
            return "Outra saída";
        }
        String d = ind.descricao();
        return d.substring(0, d.indexOf(" (CFOP") > 0 ? d.indexOf(" (CFOP") : d.length());
    }
}
