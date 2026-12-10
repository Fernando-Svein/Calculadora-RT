package br.com.escritorio.hubfiscal.projecao;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Resultado da projeção: tributos atuais (apurações do período) × IBS/CBS de cada cenário, mês a mês, com o detalhe dos
 * créditos (compras por categoria, despesas do balancete e estoque) e os itens que a calculadora oficial recusou.
 * Todos os valores de IBS/CBS vêm da calculadora oficial da Receita; o hub só soma.
 */
public class ResultadoProjecao {

    /** Um mês de um cenário. Valores de IBS/CBS calculados pela calculadora oficial. */
    public static class Mes {
        public String mes;
        public String mesOrigem;
        public BigDecimal pis = BigDecimal.ZERO;
        public BigDecimal cofins = BigDecimal.ZERO;
        public BigDecimal icms = BigDecimal.ZERO;
        public BigDecimal cargaAtual = BigDecimal.ZERO;
        public BigDecimal baseVendas = BigDecimal.ZERO;
        public BigDecimal debitoCbs = BigDecimal.ZERO;
        public BigDecimal debitoIbs = BigDecimal.ZERO;
        public BigDecimal devolucaoVendaCbs = BigDecimal.ZERO;
        public BigDecimal devolucaoVendaIbs = BigDecimal.ZERO;
        public BigDecimal baseCompras = BigDecimal.ZERO;
        public BigDecimal creditoComprasCbs = BigDecimal.ZERO;
        public BigDecimal creditoComprasIbs = BigDecimal.ZERO;
        public BigDecimal devolucaoCompraCbs = BigDecimal.ZERO;
        public BigDecimal devolucaoCompraIbs = BigDecimal.ZERO;
        public BigDecimal creditoDespesasCbs = BigDecimal.ZERO;
        public BigDecimal creditoDespesasIbs = BigDecimal.ZERO;
        public BigDecimal creditoEstoque = BigDecimal.ZERO;
        public BigDecimal cbsRecolher = BigDecimal.ZERO;
        public BigDecimal ibsRecolher = BigDecimal.ZERO;
        public BigDecimal saldoCredorCbs = BigDecimal.ZERO;
        public BigDecimal saldoCredorIbs = BigDecimal.ZERO;
        public BigDecimal cargaCenario = BigDecimal.ZERO;
        public BigDecimal diferenca = BigDecimal.ZERO;

        /** CBS bruta (vendas − devoluções de vendas). */
        public BigDecimal getCbsBruta() {
            return debitoCbs.subtract(devolucaoVendaCbs);
        }

        /** Créditos de CBS do mês (compras − devoluções + despesas + estoque). */
        public BigDecimal getCreditosCbs() {
            return creditoComprasCbs.subtract(devolucaoCompraCbs).add(creditoDespesasCbs).add(creditoEstoque);
        }

        public BigDecimal getIbsBruto() {
            return debitoIbs.subtract(devolucaoVendaIbs);
        }

        public BigDecimal getCreditosIbs() {
            return creditoComprasIbs.subtract(devolucaoCompraIbs).add(creditoDespesasIbs);
        }
    }

    /** Base e tributos por natureza e categoria (ex.: compras de energia), somados no período. */
    public record Linha(String natureza, String categoria, int itens, BigDecimal base, BigDecimal cbs, BigDecimal ibs) {
    }

    /** Item que a calculadora oficial não calculou (fica fora dos totais). */
    public record Rejeitado(String mes, String natureza, String nomenclatura, String cClassTrib, int modelo,
            BigDecimal baseEstimada, String mensagem) {
    }

    /** Despesa do balancete usada no crédito. */
    public record DespesaUsada(String conta, String descricao, String origem, String cClassTrib, int modelo, BigDecimal valor,
            BigDecimal cbs, BigDecimal ibs) {
    }

    /**
     * Base de vendas por classificação aplicada (cClassTrib), para o contador ver de onde vem cada redução.
     *
     * @param tratamento "Alíquota cheia", "Redução 60%", "Alíquota zero"...
     * @param origem     de onde veio a classificação (a da nota, a das demais notas do NCM, a sugestão pelo NCM...)
     */
    public record ClassificacaoVendas(String cClassTrib, String descricao, String tratamento, String origem, int ncms,
            BigDecimal base) {
    }

    /** Benefício da tabela oficial para o NCM que a projeção não aplicou sozinha (fica para o contador confirmar). */
    public record BeneficioNaoAplicado(String ncm, String cClassTrib, String tratamento, String motivo, String aplicada,
            BigDecimal base) {
    }

    /**
     * Resultado de um estabelecimento (matriz ou filial), com o movimento dele: vendas, compras e devoluções calculadas
     * com o município dele, e a carga atual das apurações dele (ICMS da EFD ICMS/IPI do estabelecimento; PIS e Cofins
     * da EFD Contribuições, que é centralizada na matriz). Despesas do balancete e crédito do estoque são da empresa:
     * entram só no consolidado ({@link Cenario#total}).
     */
    public static class PorEstabelecimento {
        public String cnpj;
        public String nome;
        public boolean matriz;
        public String uf;
        public Integer municipio;
        /** Nome do município usado no cálculo, quando conhecido (das notas). */
        public String nomeMunicipio;
        public final List<Mes> meses = new ArrayList<>();
        public Mes total = new Mes();

        /** "Matriz 06.160.236/0001-71 (Macapá/AP)", para a tela, o PDF e a planilha. */
        public String getRotulo() {
            String doc = cnpj == null || cnpj.length() != 14 ? String.valueOf(cnpj)
                    : cnpj.substring(0, 2) + "." + cnpj.substring(2, 5) + "." + cnpj.substring(5, 8) + "/" + cnpj.substring(8, 12)
                            + "-" + cnpj.substring(12);
            String local = nomeMunicipio != null ? nomeMunicipio + (uf == null ? "" : "/" + uf)
                    : uf == null ? null : uf + (municipio == null ? "" : ", município " + municipio);
            return (matriz ? "Matriz " : "Filial ") + doc + (local == null ? "" : " (" + local + ")");
        }
    }

    public static class Cenario {
        /** Com matriz e filiais nos arquivos: o resultado de cada uma (matriz primeiro). Vazio com um estabelecimento só. */
        public final List<PorEstabelecimento> estabelecimentos = new ArrayList<>();
        public String id;
        public String rotulo;
        public int ano;
        /** "oficial" (alíquotas de teste da base em 2026) ou as nominais enviadas (ex.: CBS 10,5%). */
        public String aliquotas;
        public BigDecimal cbs;
        public BigDecimal ibsUf;
        public BigDecimal ibsMun;
        /** true em 2027+: a CBS substitui o PIS e a Cofins na comparação. Em 2026 os valores de teste são informativos. */
        public boolean substituiPisCofins;
        public final List<Mes> meses = new ArrayList<>();
        public Mes total = new Mes();
        public final List<Linha> porCategoria = new ArrayList<>();
        public final List<Rejeitado> rejeitados = new ArrayList<>();
        public BigDecimal baseRejeitada = BigDecimal.ZERO;
        public final List<DespesaUsada> despesas = new ArrayList<>();
        /** Vendas por classificação aplicada (maior base primeiro). */
        public final List<ClassificacaoVendas> classificacoesVendas = new ArrayList<>();
        /** Benefícios possíveis pelo NCM que não entraram no cálculo (alíquota zero, CNAE, notas com outra classificação). */
        public final List<BeneficioNaoAplicado> beneficiosNaoAplicados = new ArrayList<>();
        /** Atividade da empresa (CNAE principal) usada para os anexos de descrição específica. */
        public String atividadeEmpresa;
        public BigDecimal comprasSimples = BigDecimal.ZERO;
        /** Nenhuma nota de compra no envio: créditos das compras não estimados (a carga do cenário fica acima do real). */
        public boolean semNotasDeCompra;
        public int chamadas;
        public int itensCalculados;
        public final List<String> avisos = new ArrayList<>();
    }

    public String id;
    public String dadosId;
    public String geradoEm;
    public final Map<String, Object> empresa = new LinkedHashMap<>();
    public String periodoOrigem;
    public final List<String> premissas = new ArrayList<>();
    public final List<String> avisos = new ArrayList<>();
    public final List<Cenario> cenarios = new ArrayList<>();
    /** Conciliação: vendas e devoluções das notas × receita bruta da EFD Contribuições (M210) e da contabilidade. */
    public final Map<String, BigDecimal> conciliacao = new LinkedHashMap<>();
    /** Crédito presumido do estoque (art. 381): valor, percentual, parcelas e mês da primeira. */
    public final Map<String, Object> estoque = new LinkedHashMap<>();
    /** Lançamentos fora da projeção (remessas, transferências...) por CFOP. */
    public final Map<String, BigDecimal> foraPorCfop = new LinkedHashMap<>();
    public Map<String, String> arquivos = new LinkedHashMap<>();

    /**
     * Cópia só com o cenário pedido (o da aba aberta na tela), para o PDF e a planilha não misturarem os cenários.
     * Id nulo ou desconhecido: o resultado inteiro.
     */
    public ResultadoProjecao apenas(String cenarioId) {
        Cenario c = cenarioId == null ? null : cenarios.stream().filter(x -> cenarioId.equals(x.id)).findFirst().orElse(null);
        if (c == null || cenarios.size() == 1) {
            return this;
        }
        ResultadoProjecao r = new ResultadoProjecao();
        r.id = id;
        r.dadosId = dadosId;
        r.geradoEm = geradoEm;
        r.empresa.putAll(empresa);
        r.periodoOrigem = periodoOrigem;
        r.premissas.addAll(premissas);
        r.avisos.addAll(avisos);
        r.cenarios.add(c);
        r.conciliacao.putAll(conciliacao);
        r.estoque.putAll(estoque);
        r.foraPorCfop.putAll(foraPorCfop);
        r.arquivos = arquivos;
        return r;
    }
}
