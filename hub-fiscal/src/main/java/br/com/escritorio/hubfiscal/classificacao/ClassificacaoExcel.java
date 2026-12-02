package br.com.escritorio.hubfiscal.classificacao;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import br.com.escritorio.hubfiscal.catalogo.Candidata;
import br.com.escritorio.hubfiscal.empresa.EmpresaService;
import br.com.escritorio.hubfiscal.excel.Planilha;
import br.com.escritorio.hubfiscal.excel.Planilha.Coluna;
import br.com.escritorio.hubfiscal.excel.Planilha.Tipo;
import br.com.escritorio.hubfiscal.excel.VendasExcel;

/**
 * Gera a planilha Excel da classificação em lote: Resumo (painel por status e por empresa), Pendências (só o que
 * exige ação, do maior valor para o menor), Classificação (todos os itens), Alternativas por item e Vendas por NCM.
 */
public final class ClassificacaoExcel {

    /** Cor de fundo (RGB) da coluna Status. */
    private static final Map<StatusClassificacao, String> CORES = new EnumMap<>(Map.of(
            StatusClassificacao.DIVERGENTE, "F8B4B4",
            StatusClassificacao.REVISAR, "FCE7A6",
            StatusClassificacao.SUGERIDO, "CDEBD2",
            StatusClassificacao.CONFERIDO, "8FD19E",
            StatusClassificacao.INVALIDO, "E5C1E5",
            StatusClassificacao.SEM_NOMENCLATURA, "D9D9D9"));

    /** O que fazer com os itens de cada status (coluna do painel do Resumo). */
    private static final Map<StatusClassificacao, String> O_QUE_FAZER = new EnumMap<>(Map.of(
            StatusClassificacao.DIVERGENTE, "Corrigir: a classificação das notas é inválida para o NCM/NBS, o documento "
                    + "ou o CST, ou foi rejeitada pela calculadora oficial.",
            StatusClassificacao.REVISAR, "Decidir: há benefício possível ou mais de uma opção (requisitos legais, "
                    + "adquirente, operação).",
            StatusClassificacao.SUGERIDO, "Aplicar a sugestão: sem benefício vinculado ao produto, tributação integral "
                    + "(000001) para venda normal.",
            StatusClassificacao.CONFERIDO, "Nada a fazer: a classificação das notas coincide com a sugestão.",
            StatusClassificacao.INVALIDO, "Corrigir o cadastro: NCM/NBS inexistente, incompleto ou fora de vigência.",
            StatusClassificacao.SEM_NOMENCLATURA, "Completar o cadastro: item sem NCM/NBS (comum em serviços no SPED)."));

    /** Status que exigem ação, na ordem da aba Pendências. */
    private static final List<StatusClassificacao> PENDENTES = List.of(StatusClassificacao.DIVERGENTE,
            StatusClassificacao.INVALIDO, StatusClassificacao.SEM_NOMENCLATURA, StatusClassificacao.REVISAR);

    private ClassificacaoExcel() {
    }

    public static byte[] gerar(ResultadoClassificacao r) {
        try (Planilha p = new Planilha()) {
            CORES.forEach((s, cor) -> p.corStatus(s.rotulo(), cor));
            resumo(p, r);
            pendencias(p, r);
            classificacao(p, r);
            alternativas(p, r);
            VendasExcel.aba(p, r.vendasPorNcm);
            return p.bytes();
        }
    }

    private static void resumo(Planilha p, ResultadoClassificacao r) {
        BigDecimal valorTotal = r.linhas.stream().map(l -> l.valorTotal).reduce(BigDecimal.ZERO, BigDecimal::add);
        Planilha.Resumo res = p.novoResumo("Resumo", "Classificação tributária (cClassTrib)")
                .par("Data de referência (vigência)", r.dataReferencia)
                .par("Gerado em", r.geradoEm)
                .par("Itens analisados", r.totalItens + " item(ns), " + moeda(valorTotal) + " em notas");
        if (!r.contribuintes.isEmpty()) {
            res.par("Contribuinte(s) (SPED)", String.join("\n", r.contribuintes));
        }
        if (r.conferenciaOficial != null) {
            res.par("Conferência na calculadora oficial", r.conferenciaOficial);
        }

        res.vazio().subtitulo("Resultado por status");
        List<Object[]> porStatus = new ArrayList<>();
        int total = Math.max(r.totalItens, 1);
        for (StatusClassificacao s : StatusClassificacao.values()) {
            int n = r.contagemStatus.getOrDefault(s.name(), 0);
            BigDecimal valor = r.linhas.stream().filter(l -> l.status == s).map(l -> l.valorTotal)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            porStatus.add(new Object[] { s.rotulo(), n, proporcao(n, total), valor, O_QUE_FAZER.get(s) });
        }
        porStatus.add(new Object[] { "Total", r.totalItens, r.totalItens == 0 ? BigDecimal.ZERO : BigDecimal.ONE,
                valorTotal, pendentes(r) + " item(ns) na aba \"Pendências\"" });
        res.tabela(List.of("Status", "Itens", "% dos itens", "Valor nas notas", "O que fazer"),
                List.of(Tipo.TEXTO, Tipo.NUMERO, Tipo.PROPORCAO, Tipo.MOEDA, Tipo.TEXTO_LONGO), porStatus, true);

        Map<String, List<LinhaClassificacao>> porEmpresa = r.linhas.stream().collect(Collectors.groupingBy(
                l -> l.donoCnpj == null ? "" : l.donoCnpj, LinkedHashMap::new, Collectors.toList()));
        if (porEmpresa.size() > 1) {
            res.vazio().subtitulo("Por empresa");
            List<Object[]> empresas = new ArrayList<>();
            porEmpresa.forEach((cnpj, ls) -> empresas.add(new Object[] {
                    ls.get(0).donoNome == null ? "(sem nome)" : ls.get(0).donoNome, ls.size(),
                    ls.stream().filter(l -> PENDENTES.contains(l.status)).count(),
                    ls.stream().map(l -> l.valorTotal).reduce(BigDecimal.ZERO, BigDecimal::add),
                    EmpresaService.formatarCnpj(cnpj) }));
            res.tabela(List.of("Empresa", "Itens", "Pendências", "Valor nas notas", "CNPJ"),
                    List.of(Tipo.TEXTO, Tipo.NUMERO, Tipo.NUMERO, Tipo.MOEDA, Tipo.TEXTO), empresas, false);
        }

        res.vazio().subtitulo("Como ler")
                .par("Abas", "Pendências: só o que exige ação, do maior valor para o menor. Classificação: todos os "
                        + "itens, com a sugestão, o anexo e a fundamentação. Alternativas por item: todas as "
                        + "classificações do anexo para cada NCM/NBS.")
                .par("Calculadora oficial", "Cada cClassTrib (o das notas e o sugerido) foi enviado à calculadora da "
                        + "Receita com o NCM/NBS, o CST e o modelo do documento. \"Aceita – NCM compatível\" (verde) "
                        + "significa só que o NCM/NBS está vinculado ao cClassTrib: a calculadora NÃO confere a "
                        + "descrição do produto nem os requisitos do anexo (ex.: um sifão de PVC tem o NCM do "
                        + "\"conector completo com tampa\" do Anexo IV e é aceito com 200030). \"Rejeitada\" "
                        + "(vermelho) traz o código e o motivo do erro oficial (ex.: REG-011).")
                .par("Atividade da empresa", "Nos anexos que descrevem um produto específico (IV e XII dispositivos "
                        + "médicos, V e XIII acessibilidade, VI nutrição enteral, IX insumos agropecuários, X produções "
                        + "culturais), o benefício só é a sugestão quando a atividade da empresa (CNAE principal do "
                        + "cadastro) combina com ele; nos demais casos a sugestão é a tributação integral e o item vai "
                        + "para \"Revisar\" com o texto do anexo. A atividade usada aparece nos avisos.")
                .par("Importante", "As sugestões usam as tabelas oficiais da calculadora da Receita (anexos da LC "
                        + "214/2025). Benefícios podem exigir requisitos que não constam dos arquivos (destinatário, "
                        + "finalidade, regime). A decisão final é do responsável técnico. A coluna \"O que revisar\" "
                        + "diz o que está divergente ou precisa de decisão em cada item.");

        List<String[]> extras = new ArrayList<>();
        VendasExcel.resumo(extras, r.vendasPorNcm);
        Planilha.secoesArquivosEAvisos(extras, r.arquivos, r.avisos);
        res.pares(extras);
    }

    private static long pendentes(ResultadoClassificacao r) {
        return r.linhas.stream().filter(l -> PENDENTES.contains(l.status)).count();
    }

    /**
     * Colunas iniciais comuns às abas Pendências e Classificação, na ordem pedida pelo escritório: identificação do item,
     * classificação atual × sugerida, resultado da calculadora oficial e o valor.
     */
    private static List<Coluna> colunasPrincipais() {
        return List.of(Coluna.texto("Empresa", 26), Coluna.texto("Código do item", 14),
                Coluna.textoLongo("Descrição do item", 36), Coluna.texto("NCM/NBS", 11), Coluna.texto("CST nas notas", 8),
                Coluna.texto("cClassTrib nas notas", 10), Coluna.texto("cClassTrib sugerido", 10),
                Coluna.texto("Alternativas do anexo", 24),
                Coluna.resultado("Calculadora oficial (cClassTrib das notas)", 30),
                Coluna.moeda("Valor total"));
    }

    private static Object[] valoresPrincipais(LinhaClassificacao l) {
        return new Object[] { l.donoNome, l.codigo, l.descricao, l.nomenclatura, l.cstAtual, l.cClassTribAtual,
                l.cClassTribSugerido, alternativas(l), l.oficialAtual, l.valorTotal };
    }

    /** Status (colorido) logo depois das colunas principais. */
    private static final int COLUNA_STATUS = 10;
    /** Empresa, código e descrição ficam visíveis ao rolar a planilha para o lado. */
    private static final int COLUNAS_FIXAS = 3;

    private static Object[] juntar(Object[] a, Object... b) {
        Object[] r = java.util.Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    private static void pendencias(Planilha p, ResultadoClassificacao r) {
        List<Coluna> cols = new ArrayList<>(colunasPrincipais());
        cols.addAll(List.of(Coluna.texto("Status", 16), Coluna.textoLongo("O que revisar", 60),
                Coluna.resultado("Calculadora oficial (cClassTrib sugerido)", 30)));
        List<Object[]> linhas = r.linhas.stream()
                .filter(l -> PENDENTES.contains(l.status))
                .sorted(Comparator.comparingInt((LinhaClassificacao l) -> PENDENTES.indexOf(l.status))
                        .thenComparing(l -> l.valorTotal, Comparator.reverseOrder()))
                .map(l -> juntar(valoresPrincipais(l), l.statusRotulo, l.revisar, l.oficialSugerido))
                .collect(Collectors.toCollection(ArrayList::new));
        if (linhas.isEmpty()) {
            linhas.add(new Object[] { "Nenhuma pendência: todos os itens estão conferidos ou com sugestão de "
                    + "tributação integral." });
        }
        p.abaTabela("Pendências", cols, linhas, COLUNA_STATUS, COLUNAS_FIXAS);
    }

    private static void classificacao(Planilha p, ResultadoClassificacao r) {
        List<Coluna> cols = new ArrayList<>(colunasPrincipais());
        cols.addAll(List.of(Coluna.texto("Status", 16), Coluna.textoLongo("O que revisar", 60),
                Coluna.resultado("Calculadora oficial (cClassTrib sugerido)", 30), Coluna.texto("CNPJ", 19),
                Coluna.texto("Tipo do item (SPED)", 22), Coluna.texto("Tipo (NCM ou NBS)", 8),
                Coluna.texto("Descrição NCM/NBS", 50), Coluna.texto("Imposto Seletivo", 9),
                Coluna.texto("Origem", 22), Coluna.texto("CFOPs de saída", 14), Coluna.texto("CST sugerido", 8),
                Coluna.textoLongo("Descrição do cClassTrib sugerido", 45), Coluna.texto("Tratamento", 20),
                Coluna.texto("Anexo LC 214/2025", 45), Coluna.texto("Fundamentação", 30),
                Coluna.textoLongo("Outras possibilidades (dependem da atividade)", 40),
                Coluna.textoLongo("Observações", 60), Coluna.texto("Atividade da empresa (CNAE principal)", 40)));
        List<Object[]> linhas = new ArrayList<>();
        for (LinhaClassificacao l : r.linhas) {
            linhas.add(juntar(valoresPrincipais(l), l.statusRotulo, l.revisar, l.oficialSugerido,
                    EmpresaService.formatarCnpj(l.donoCnpj), l.tipoItemSped, l.tipoNomenclatura, l.descricaoNomenclatura,
                    l.impostoSeletivo ? "Sim" : "", l.origens, l.cfopsSaida, l.cstSugerido, l.descricaoSugerido,
                    l.tratamentoSugerido, l.anexoSugerido, l.fundamentacaoSugerido,
                    String.join("\n", l.outrasPossibilidades), String.join("\n", l.observacoes), l.atividadeEmpresa));
        }
        p.abaTabela("Classificação", cols, linhas, COLUNA_STATUS, COLUNAS_FIXAS);
    }

    private static void alternativas(Planilha p, ResultadoClassificacao r) {
        List<Coluna> cols = List.of(Coluna.texto("Código do item", 16), Coluna.texto("Descrição do item", 40),
                Coluna.texto("NCM/NBS", 11), Coluna.texto("cClassTrib", 10), Coluna.texto("CST", 6),
                Coluna.textoLongo("Descrição", 55), Coluna.texto("Tratamento", 22), Coluna.texto("Categoria", 32),
                Coluna.texto("Condicional", 10), Coluna.texto("Admitido no documento", 10),
                Coluna.texto("Anexo", 6), Coluna.texto("Item", 6), Coluna.textoLongo("Texto do anexo", 60),
                Coluna.texto("Fundamentação", 40));
        List<Object[]> alt = new ArrayList<>();
        for (LinhaClassificacao l : r.linhas) {
            for (Candidata c : l.alternativas) {
                alt.add(new Object[] { l.codigo, l.descricao, l.nomenclatura, c.cClassTrib(), c.cst(),
                        c.descricao(), c.reducaoResumo(), c.categoria().rotulo(),
                        c.condicional() ? "Sim" : "Não", c.dfeCompativel() ? "Sim" : "Não", c.anexo(),
                        c.itemAnexo(), c.textoAnexo(), c.fundamentacao() });
            }
        }
        p.abaTabela("Alternativas por item", cols, alt, -1);
    }

    /** cClassTrib do anexo para o item; * marca os que dependem do adquirente, da região ou do regime. */
    private static String alternativas(LinhaClassificacao l) {
        return l.alternativas.stream().map(c -> c.cClassTrib() + (c.condicional() ? "*" : ""))
                .collect(Collectors.joining(", "));
    }

    private static BigDecimal proporcao(int n, int total) {
        return BigDecimal.valueOf(n).divide(BigDecimal.valueOf(total), 4, RoundingMode.HALF_EVEN);
    }

    private static String moeda(BigDecimal v) {
        return "R$ " + String.format(java.util.Locale.of("pt", "BR"), "%,.2f", v);
    }
}
