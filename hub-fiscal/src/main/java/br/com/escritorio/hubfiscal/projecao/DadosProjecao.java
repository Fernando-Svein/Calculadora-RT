package br.com.escritorio.hubfiscal.projecao;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import br.com.escritorio.hubfiscal.importacao.ContaContabil;
import br.com.escritorio.hubfiscal.importacao.SpedProjecaoParser.Apuracao;
import br.com.escritorio.hubfiscal.importacao.SpedProjecaoParser.Inventario;
import br.com.escritorio.hubfiscal.projecao.ClassificadorOperacao.Categoria;
import br.com.escritorio.hubfiscal.projecao.ClassificadorOperacao.Tipo;

/**
 * O que foi lido dos arquivos da projeção, já agregado: o movimento por mês, natureza, categoria, documento,
 * nomenclatura e classificação (com os componentes da base somados), as apurações do período, o inventário e as contas
 * contábeis. Fica guardado no servidor entre a importação e o cálculo (a tela não recebe os grupos, só o resumo).
 */
public class DadosProjecao {

    /**
     * Chave de agrupamento do movimento. {@code simples}: entrada de fornecedor do Simples (crédito não estimado).
     * {@code estabelecimento}: CNPJ completo do estabelecimento da empresa (matriz ou filial) a que o movimento pertence;
     * null quando o arquivo não o identifica.
     */
    public record Grupo(YearMonth mes, Tipo tipo, Categoria categoria, int modelo, String ncm, String nbs, String cst,
            String cClassTrib, boolean simples, String estabelecimento) {
    }

    /** Valores somados de um grupo. */
    public static final class Soma {
        public final Map<String, BigDecimal> componentes = new LinkedHashMap<>();
        public int lancamentos;

        void somar(Map<String, BigDecimal> c) {
            c.forEach((k, v) -> componentes.merge(k, v, BigDecimal::add));
            lancamentos++;
        }

        /** Valor da operação sem ICMS (produtos + acréscimos − descontos − ICMS): estimativa da base, só para exibir. */
        public BigDecimal baseEstimada() {
            BigDecimal b = BigDecimal.ZERO;
            for (Map.Entry<String, BigDecimal> e : componentes.entrySet()) {
                switch (e.getKey()) {
                    case "vProd", "vFrete", "vSeg", "vOutro" -> b = b.add(e.getValue());
                    case "vDesc", "vICMS", "vICMSUFDest", "vFCP", "vFCPUFDest", "vICMSMono", "vISSQN" -> b = b.subtract(e.getValue());
                    default -> {
                        // PIS/Cofins, II e IS: a calculadora oficial decide pela vigência
                    }
                }
            }
            return b;
        }

        /** Valor da operação (produtos + acréscimos − descontos), com ICMS. */
        public BigDecimal valorOperacao() {
            BigDecimal b = BigDecimal.ZERO;
            for (Map.Entry<String, BigDecimal> e : componentes.entrySet()) {
                switch (e.getKey()) {
                    case "vProd", "vFrete", "vSeg", "vOutro" -> b = b.add(e.getValue());
                    case "vDesc" -> b = b.subtract(e.getValue());
                    default -> {
                        // tributos não somam no valor da operação
                    }
                }
            }
            return b;
        }
    }

    /**
     * Um estabelecimento (CNPJ completo) da empresa nos arquivos: a projeção soma matriz e filiais (mesma raiz), e a
     * tela mostra cada um para o usuário conferir o que entrou.
     */
    public static final class Estabelecimento {
        public final String cnpj;
        public String nome;
        public String uf;
        public Integer municipio;
        /** Nome do município (das notas emitidas), para exibir. */
        public String nomeMunicipio;
        public int notasEmitidas;
        public int notasRecebidas;
        public int escrituracoes;
        /** Escriturações por tipo ("EFD ICMS/IPI", "EFD Contribuições", "ECD", "ECF"): quantidade de arquivos. */
        public final Map<String, Integer> tiposEscrituracao = new TreeMap<>();
        /** Lançamentos de SPED atribuídos a este estabelecimento (somados na projeção). */
        public int lancamentosSped;

        Estabelecimento(String cnpj) {
            this.cnpj = cnpj;
        }

        /** Matriz: ordem 0001 no CNPJ (posições 9 a 12). */
        public boolean matriz() {
            return cnpj != null && cnpj.length() == 14 && cnpj.startsWith("0001", 8);
        }

        int notas() {
            return notasEmitidas + notasRecebidas;
        }

        /**
         * Só aparece no cabeçalho de uma escrituração, sem nota nem lançamento: é o caso da matriz que transmite a EFD
         * Contribuições de uma empresa que opera pela filial.
         */
        public boolean semMovimento() {
            return notas() == 0 && lancamentosSped == 0;
        }
    }

    public String id;
    public String geradoEm;
    /** Estabelecimentos lidos, por CNPJ completo (a matriz primeiro na tela). */
    public final Map<String, Estabelecimento> estabelecimentos = new TreeMap<>();
    public String empresaCnpj;
    public String empresaNome;
    public String uf;
    public Integer municipio;
    /** EFD Contribuições 0110: 1 não cumulativo, 2 cumulativo, 3 ambos; null sem a escrituração. */
    public String incidencia;
    public final Map<Grupo, Soma> grupos = new LinkedHashMap<>();
    public final Map<YearMonth, Apuracao> apuracoes = new TreeMap<>();
    /**
     * Apurações por estabelecimento (CNPJ do registro 0000): a EFD ICMS/IPI é de cada estabelecimento; a EFD
     * Contribuições, centralizada, fica na matriz. {@link #apuracoes} é a soma de todos.
     */
    public final Map<String, Map<YearMonth, Apuracao>> apuracoesPorEstabelecimento = new TreeMap<>();
    /**
     * PIS e Cofins destacados nos XMLs emitidos pela empresa: vendas − devoluções de vendas, por mês. Sem a EFD
     * Contribuições e no regime cumulativo (sem crédito nas compras), é o valor a recolher estimado.
     */
    public static final class PisCofinsNotas {
        /** Destacados nas notas de venda. */
        public BigDecimal pis = BigDecimal.ZERO;
        public BigDecimal cofins = BigDecimal.ZERO;
        /**
         * Base das devoluções de vendas (valor − ICMS). A nota de devolução do cliente não traz o PIS da empresa (o
         * cliente do Simples, por exemplo, emite zerado): o estorno é estimado com as alíquotas do regime cumulativo.
         */
        public BigDecimal baseDevolucoes = BigDecimal.ZERO;
        /** Valor dos serviços das NFS-e emitidas: a NFS-e não destaca PIS/Cofins, que é estimado pelas alíquotas. */
        public BigDecimal baseServicos = BigDecimal.ZERO;

        /** PIS a recolher estimado no regime cumulativo: vendas + 0,65% dos serviços − 0,65% das devoluções. */
        public BigDecimal pisCumulativo() {
            return pis.add(baseServicos.subtract(baseDevolucoes).multiply(new BigDecimal("0.0065")))
                    .setScale(2, java.math.RoundingMode.HALF_EVEN);
        }

        /** Cofins a recolher estimada no regime cumulativo: vendas + 3% dos serviços − 3% das devoluções. */
        public BigDecimal cofinsCumulativo() {
            return cofins.add(baseServicos.subtract(baseDevolucoes).multiply(new BigDecimal("0.03")))
                    .setScale(2, java.math.RoundingMode.HALF_EVEN);
        }
    }

    public final Map<YearMonth, PisCofinsNotas> pisCofinsNotas = new TreeMap<>();
    public final Map<String, Map<YearMonth, PisCofinsNotas>> pisCofinsNotasPorEstabelecimento = new TreeMap<>();
    /** Itens de venda por alíquota do PIS destacada (ex.: "0.65" → 812): indica o regime sem a EFD Contribuições. */
    public final Map<String, Integer> aliquotasPisNotas = new TreeMap<>();

    /** Regime do PIS/Cofins pelas notas: "2" cumulativo (0,65%), "1" não cumulativo (1,65%), null sem como saber. */
    public String incidenciaPelasNotas() {
        String mais = aliquotasPisNotas.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
        if (mais == null) {
            return null;
        }
        BigDecimal a = new BigDecimal(mais);
        return a.compareTo(new BigDecimal("0.65")) == 0 ? "2" : a.compareTo(new BigDecimal("1.65")) == 0 ? "1" : null;
    }

    /** true: sem EFD Contribuições no mês, o PIS e a Cofins vêm das notas (só no regime cumulativo). */
    public boolean pisCofinsDasNotas() {
        String inc = incidencia != null ? incidencia : incidenciaPelasNotas();
        return "2".equals(inc) && !pisCofinsNotas.isEmpty();
    }

    public final List<Inventario> inventarios = new ArrayList<>();
    public final List<ContaContabil> contas = new ArrayList<>();
    /** Lançamentos fora da projeção (remessas, transferências...) por CFOP: valor da operação. */
    public final Map<String, BigDecimal> foraPorCfop = new TreeMap<>();
    public final Map<String, String> arquivos = new LinkedHashMap<>();
    public final List<String> avisos = new ArrayList<>();
    public int documentosXml;
    public int documentosDuplicados;
    public int lancamentosSped;
    public int notasDeTerceiros;

    /** Meses com movimento ou apuração, em ordem. */
    public List<YearMonth> meses() {
        TreeMap<YearMonth, Boolean> m = new TreeMap<>();
        grupos.keySet().forEach(g -> m.put(g.mes(), true));
        apuracoes.keySet().forEach(k -> m.put(k, true));
        return new ArrayList<>(m.keySet());
    }
}
