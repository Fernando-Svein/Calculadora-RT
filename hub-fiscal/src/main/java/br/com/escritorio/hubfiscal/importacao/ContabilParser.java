package br.com.escritorio.hubfiscal.importacao;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import br.com.escritorio.hubfiscal.importacao.SpedParser.Fonte;

/**
 * Leitor das escriturações contábeis do SPED para a projeção: ECD (SPED Contábil) e ECF (Escrituração Contábil Fiscal).
 * <ul>
 * <li>ECD: plano de contas (I050), períodos dos balancetes (I150), saldos por conta (I155) e saldos antes do
 * encerramento do exercício (I350/I355). O movimento mensal de uma conta de resultado é a variação do saldo no mês;
 * no mês do encerramento vale o saldo antes do encerramento (sem ele, a despesa de dezembro sairia zerada).</li>
 * <li>ECF: plano de contas (J050), períodos (K030), saldos das contas de resultado antes do encerramento (K355) e,
 * no Lucro Presumido, a DRE (P030/P150). Os valores são do período (trimestre ou ano) e são divididos igualmente
 * pelos meses dele.</li>
 * </ul>
 * Contas patrimoniais de estoque (descrição com "estoque" ou "mercadoria") entram com o saldo do fim de cada período.
 */
public final class ContabilParser {

    /** Resultado da leitura: contas de despesa, receita e estoque. */
    public record Leitura(String tipo, String nome, String cnpj, String dataInicial, String dataFinal,
            List<ContaContabil> contas, List<String> avisos) {
    }

    private record ContaPlano(String natureza, boolean analitica, String descricao, String superior) {
    }

    private ContabilParser() {
    }

    /** O conteúdo é uma ECD ou ECF (|0000|LECD| ou |0000|LECF|, ignorando BOM)? Devolve "ECD", "ECF" ou null. */
    public static String formato(byte[] inicio) {
        int i = inicio.length >= 3 && (inicio[0] & 0xFF) == 0xEF ? 3 : 0;
        if (inicio.length < i + 11) {
            return null;
        }
        String s = new String(inicio, i, 11, StandardCharsets.ISO_8859_1);
        return s.equals("|0000|LECD|") ? "ECD" : s.equals("|0000|LECF|") ? "ECF" : null;
    }

    public static Leitura ler(byte[] conteudo, String origem) {
        try {
            return ler(() -> new ByteArrayInputStream(conteudo), origem);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static Leitura ler(Fonte fonte, String origem) throws IOException {
        String tipo = null;
        String nome = null;
        String cnpj = null;
        String dtIni = null;
        String dtFin = null;
        Map<String, ContaPlano> plano = new HashMap<>();
        // saldos assinados (devedor +, credor −) por conta e período: [inicial, final]
        Map<String, Map<YearMonth[], BigDecimal[]>> saldos = new LinkedHashMap<>();
        Map<String, BigDecimal> antesEncerramento = new HashMap<>();
        YearMonth mesEncerramento = null;
        YearMonth[] periodo = null;
        List<String[]> dreP150 = new ArrayList<>();
        YearMonth[] periodoP = null;
        int[] foraDoLeiaute = { 0 };

        try (BufferedReader leitor = new BufferedReader(
                new InputStreamReader(SpedParser.semBom(fonte.abrir()), SpedParser.codificacao(fonte)), 1 << 16)) {
            String linha;
            while ((linha = leitor.readLine()) != null) {
                if (linha.length() < 6 || linha.charAt(0) != '|') {
                    continue;
                }
                String reg = linha.substring(1, 5);
                if (!(reg.equals("0000") || reg.equals("I050") || reg.equals("I150") || reg.equals("I155")
                        || reg.equals("I350") || reg.equals("I355") || reg.equals("J050") || reg.equals("K030")
                        || reg.equals("K155") || reg.equals("K355") || reg.equals("P030") || reg.equals("P150"))) {
                    continue;
                }
                String[] f = linha.split("\\|", -1);
                switch (reg) {
                    case "0000" -> {
                        tipo = SpedParser.campo(f, 2);
                        if ("LECD".equals(tipo)) {
                            // |0000|LECD|DT_INI|DT_FIN|NOME|CNPJ|...
                            dtIni = SpedParser.dataSped(SpedParser.campo(f, 3));
                            dtFin = SpedParser.dataSped(SpedParser.campo(f, 4));
                            nome = SpedParser.campo(f, 5);
                            cnpj = SpedParser.campo(f, 6);
                        } else {
                            // |0000|LECF|COD_VER|CNPJ|NOME|IND_SIT_INI_PER|SIT_ESPECIAL|PAT_REMAN_CIS|DT_SIT_ESP|DT_INI|DT_FIN|...
                            cnpj = SpedParser.campo(f, 4);
                            nome = SpedParser.campo(f, 5);
                            dtIni = SpedParser.dataSped(SpedParser.campo(f, 10));
                            dtFin = SpedParser.dataSped(SpedParser.campo(f, 11));
                        }
                    }
                    case "I050", "J050" -> {
                        // |I050|DT_ALT|COD_NAT|IND_CTA|NIVEL|COD_CTA|COD_CTA_SUP|CTA|
                        String cod = SpedParser.campo(f, 6);
                        if (cod != null) {
                            plano.put(cod, new ContaPlano(SpedParser.campo(f, 3), "A".equals(SpedParser.campo(f, 4)),
                                    SpedParser.campo(f, 8), SpedParser.campo(f, 7)));
                        }
                    }
                    case "I150", "K030" -> periodo = new YearMonth[] { mes(SpedParser.campo(f, 2)), mes(SpedParser.campo(f, 3)) };
                    case "I155", "K155" -> {
                        // |I155|COD_CTA|COD_CCUS|VL_SLD_INI|IND_DC_INI|VL_DEB|VL_CRED|VL_SLD_FIN|IND_DC_FIN|
                        if (periodo != null && periodo[0] != null) {
                            BigDecimal ini = assinado(f, 4, 5, foraDoLeiaute);
                            BigDecimal fim = assinado(f, 8, 9, foraDoLeiaute);
                            saldos.computeIfAbsent(SpedParser.campo(f, 2), k -> new LinkedHashMap<>())
                                    .merge(periodo, new BigDecimal[] { ini, fim },
                                            (a, b) -> new BigDecimal[] { a[0].add(b[0]), a[1].add(b[1]) });
                        }
                    }
                    case "K355" -> {
                        // ECF: |K355|COD_CTA|COD_CCUS|VL_SLD_FIN|IND_VL_SLD_FIN| — resultado do período antes do encerramento
                        if (periodo != null && periodo[0] != null) {
                            BigDecimal fim = assinado(f, 4, 5, foraDoLeiaute);
                            saldos.computeIfAbsent(SpedParser.campo(f, 2), k -> new LinkedHashMap<>())
                                    .merge(periodo, new BigDecimal[] { BigDecimal.ZERO, fim },
                                            (a, b) -> new BigDecimal[] { a[0].add(b[0]), a[1].add(b[1]) });
                        }
                    }
                    case "I350" -> mesEncerramento = mes(SpedParser.campo(f, 2));
                    case "I355" -> {
                        // |I355|COD_CTA|COD_CCUS|VL_CTA|IND_DC|
                        antesEncerramento.merge(SpedParser.campo(f, 2), assinado(f, 4, 5, foraDoLeiaute), BigDecimal::add);
                    }
                    case "P030" -> periodoP = new YearMonth[] { mes(SpedParser.campo(f, 2)), mes(SpedParser.campo(f, 3)) };
                    case "P150" -> {
                        // |P150|CODIGO|DESCRICAO|TIPO|NIVEL|COD_NAT|COD_CTA_SUP|VALOR|IND_VALOR|
                        if ("A".equals(SpedParser.campo(f, 4)) && periodoP != null) {
                            BigDecimal v = assinado(f, 8, 9, foraDoLeiaute);
                            dreP150.add(new String[] { SpedParser.campo(f, 2), SpedParser.campo(f, 3), v.toPlainString(),
                                    periodoP[0] == null ? null : periodoP[0].toString(),
                                    periodoP[1] == null ? null : periodoP[1].toString() });
                        }
                    }
                    default -> {
                        // não usado
                    }
                }
            }
        }
        boolean ecd = "LECD".equals(tipo);
        List<ContaContabil> contas = new ArrayList<>();
        for (Map.Entry<String, Map<YearMonth[], BigDecimal[]>> e : saldos.entrySet()) {
            ContaPlano p = plano.get(e.getKey());
            if (p == null || !p.analitica()) {
                continue;
            }
            boolean resultado = "04".equals(p.natureza());
            boolean estoque = "01".equals(p.natureza()) && ehEstoque(p.descricao());
            if (!resultado && !estoque) {
                continue;
            }
            ContaContabil c = new ContaContabil();
            c.codigo = e.getKey();
            c.descricao = p.descricao();
            c.origem = origem + (ecd ? " (ECD)" : " (ECF)");
            for (Map.Entry<YearMonth[], BigDecimal[]> s : e.getValue().entrySet()) {
                YearMonth[] per = s.getKey();
                YearMonth fim = per[1] == null ? per[0] : per[1];
                if (estoque) {
                    c.porMes.put(fim, s.getValue()[1]);
                    continue;
                }
                BigDecimal fimPer = s.getValue()[1];
                if (ecd && mesEncerramento != null && mesEncerramento.equals(fim) && antesEncerramento.containsKey(e.getKey())) {
                    fimPer = antesEncerramento.get(e.getKey()); // saldo antes dos lançamentos de encerramento
                }
                // ECD: o saldo das contas de resultado acumula no exercício (movimento = variação no período);
                // ECF (K355): o valor já é o do período
                BigDecimal movimento = ecd ? fimPer.subtract(s.getValue()[0]) : fimPer;
                distribuir(c, per[0], fim, movimento);
            }
            c.criterio = estoque ? "saldo no fim do período" : ecd ? "movimento mensal da ECD" : "resultado do período da ECF ÷ meses";
            if (estoque) {
                c.tipo = ContaContabil.Tipo.ESTOQUE;
                contas.add(c);
                continue;
            }
            BigDecimal total = c.total();
            if (total.signum() == 0) {
                continue;
            }
            // despesa: saldo devedor (+); receita: credor (−), guardada positiva
            c.tipo = total.signum() > 0 ? ContaContabil.Tipo.DESPESA : ContaContabil.Tipo.RECEITA;
            if (c.tipo == ContaContabil.Tipo.RECEITA) {
                c.porMes.replaceAll((m, v) -> v.negate());
            }
            contas.add(c);
        }
        // ECF do Lucro Presumido: DRE (P150) quando não há contas K355
        if (contas.stream().noneMatch(x -> x.tipo != ContaContabil.Tipo.ESTOQUE)) {
            for (String[] d : dreP150) {
                ContaContabil c = new ContaContabil();
                c.codigo = d[0];
                c.descricao = d[1];
                c.origem = origem + " (ECF – DRE)";
                c.criterio = "DRE da ECF ÷ meses do período";
                BigDecimal v = new BigDecimal(d[2]);
                if (v.signum() == 0) {
                    continue;
                }
                c.tipo = v.signum() > 0 ? ContaContabil.Tipo.DESPESA : ContaContabil.Tipo.RECEITA;
                distribuir(c, d[3] == null ? null : YearMonth.parse(d[3]), d[4] == null ? null : YearMonth.parse(d[4]), v.abs());
                contas.add(c);
            }
        }
        List<String> avisos = new ArrayList<>();
        if (foraDoLeiaute[0] > 0) {
            avisos.add(foraDoLeiaute[0] + " valor(es) com ponto decimal foram desconsiderados (o leiaute do SPED usa vírgula).");
        }
        if (contas.isEmpty()) {
            avisos.add("nenhuma conta de resultado ou de estoque com saldo foi encontrada (confira se é a escrituração completa).");
        }
        return new Leitura(ecd ? "ECD" : "ECF", nome, cnpj, dtIni, dtFin, contas, avisos);
    }

    static boolean ehEstoque(String descricao) {
        String d = descricao == null ? "" : descricao.toUpperCase(Locale.ROOT);
        return d.contains("ESTOQUE") || d.contains("MERCADORIAS PARA REVENDA") || d.contains("MERCADORIA PARA REVENDA");
    }

    /** Divide {@code valor} igualmente pelos meses de {@code ini} a {@code fim} (o último mês leva os centavos que sobram). */
    static void distribuir(ContaContabil c, YearMonth ini, YearMonth fim, BigDecimal valor) {
        if (ini == null) {
            return;
        }
        YearMonth f = fim == null || fim.isBefore(ini) ? ini : fim;
        int meses = (int) (ini.until(f, java.time.temporal.ChronoUnit.MONTHS) + 1);
        BigDecimal parte = valor.divide(BigDecimal.valueOf(meses), 2, RoundingMode.HALF_EVEN);
        BigDecimal resto = valor.subtract(parte.multiply(BigDecimal.valueOf(meses)));
        for (int i = 0; i < meses; i++) {
            c.somar(ini.plusMonths(i), i == meses - 1 ? parte.add(resto) : parte);
        }
    }

    private static BigDecimal assinado(String[] f, int iValor, int iSinal, int[] foraDoLeiaute) {
        BigDecimal v = SpedParser.decimalSped(SpedParser.campo(f, iValor), foraDoLeiaute);
        if (v == null) {
            return BigDecimal.ZERO;
        }
        return "C".equalsIgnoreCase(SpedParser.campo(f, iSinal)) ? v.negate() : v;
    }

    private static YearMonth mes(String ddMMaaaa) {
        String iso = SpedParser.dataSped(ddMMaaaa);
        try {
            return iso == null ? null : YearMonth.from(LocalDate.parse(iso));
        } catch (RuntimeException e) {
            return null;
        }
    }
}
