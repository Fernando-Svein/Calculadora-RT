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

    /** Chave de agrupamento do movimento. {@code simples}: entrada de fornecedor do Simples (crédito não estimado). */
    public record Grupo(YearMonth mes, Tipo tipo, Categoria categoria, int modelo, String ncm, String nbs, String cst,
            String cClassTrib, boolean simples) {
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
                    case "vDesc", "vICMS", "vICMSUFDest", "vFCP", "vFCPUFDest", "vICMSMono" -> b = b.subtract(e.getValue());
                    default -> {
                        // PIS/Cofins, II, IS e ISS: a calculadora oficial decide pela vigência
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

    public String id;
    public String geradoEm;
    public String empresaCnpj;
    public String empresaNome;
    public String uf;
    public Integer municipio;
    /** EFD Contribuições 0110: 1 não cumulativo, 2 cumulativo, 3 ambos; null sem a escrituração. */
    public String incidencia;
    public final Map<Grupo, Soma> grupos = new LinkedHashMap<>();
    public final Map<YearMonth, Apuracao> apuracoes = new TreeMap<>();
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
