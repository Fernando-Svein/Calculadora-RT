package br.com.escritorio.hubfiscal.importacao;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import br.com.escritorio.hubfiscal.importacao.SpedParser.Fonte;
import br.com.escritorio.hubfiscal.infra.Valores;

/**
 * Leitura do SPED para a projeção da Reforma (Simulador Regime Regular → Projeção): o movimento de entradas e saídas
 * com os componentes da base, as apurações do período (PIS, Cofins e ICMS a recolher) e o inventário.
 * <p>
 * EFD ICMS/IPI: notas (C100 com os itens C170, ou o resumo por CFOP C190 quando a nota não tem itens, como nas saídas
 * com NF-e própria), energia (C500/C590), fretes (D100/D190), comunicação (D500/D590), cupom fiscal (C405/C490), SAT
 * (C800/C850), apuração do ICMS (E110) e inventário (H005). EFD Contribuições: serviços (A100/A170), apuração do PIS e
 * da Cofins (M200/M600) e receita bruta (M210). Os demais registros são pulados sem dividir campos.
 * <p>
 * Os lançamentos são entregues um a um a {@code destino}, que agrega: o arquivo é lido em fluxo e nada do movimento
 * fica guardado aqui (SPED de centenas de MB).
 */
public final class SpedProjecaoParser {

    /** Apuração de um mês (valores a recolher). Campos null: o arquivo do mês não foi enviado. */
    public static final class Apuracao {
        public BigDecimal pis;
        public BigDecimal cofins;
        /** ICMS a recolher do mês: próprio + ST + DIFAL/FCP (soma dos campos abaixo). */
        public BigDecimal icms;
        /** E110: ICMS a recolher (VL_ICMS_RECOLHER) + débitos especiais (DEB_ESP). */
        public BigDecimal icmsProprio;
        /** E210: ICMS-ST a recolher (VL_ICMS_RECOL_ST) + débitos especiais (DEB_ESP_ST). */
        public BigDecimal icmsSt;
        /** E310: DIFAL e FCP a recolher (VL_RECOL_DIFAL, DEB_ESP_DIFAL, VL_RECOL_FCP, DEB_ESP_FCP). */
        public BigDecimal icmsDifal;
        /** E110: saldo credor a transportar (VL_SLD_CREDOR_TRANSPORTAR): explica um ICMS próprio zerado. */
        public BigDecimal icmsSaldoCredor;
        /** E110: débitos (VL_TOT_DEBITOS + ajustes e estornos de crédito), para explicar o valor a recolher. */
        public BigDecimal icmsDebitos;
        /** E110: créditos (VL_TOT_CREDITOS + ajustes, como antecipações, e estornos de débito). */
        public BigDecimal icmsCreditos;
        /** E110: saldo credor do período anterior (VL_SLD_CREDOR_ANT). */
        public BigDecimal icmsSaldoAnterior;
        /** Receita bruta da EFD Contribuições (M210), para a conciliação com as vendas. */
        public BigDecimal receitaBruta;

        /** Soma uma parcela do ICMS (vários E110/E210/E310 no mesmo arquivo somam). */
        void somarIcms(String parte, BigDecimal v) {
            BigDecimal x = Valores.zeroSeNulo(v);
            switch (parte) {
                case "proprio" -> icmsProprio = Valores.zeroSeNulo(icmsProprio).add(x);
                case "st" -> icmsSt = Valores.zeroSeNulo(icmsSt).add(x);
                case "difal" -> icmsDifal = Valores.zeroSeNulo(icmsDifal).add(x);
                default -> throw new IllegalArgumentException(parte);
            }
            icms = Valores.zeroSeNulo(icms).add(x);
        }
    }

    /** Inventário (H005): data e valor total do estoque. */
    public record Inventario(String data, BigDecimal valor) {
    }

    /**
     * Resultado da leitura (sem o movimento, entregue a {@code destino}).
     *
     * @param tipo        "EFD ICMS/IPI" ou "EFD Contribuições"
     * @param incidencia  EFD Contribuições, 0110 (COD_INC_TRIB): 1 não cumulativo, 2 cumulativo, 3 ambos
     * @param lancamentos quantos lançamentos foram entregues
     */
    public record Leitura(String tipo, String nome, String cnpj, String uf, Integer municipio, String dataInicial,
            String dataFinal, String incidencia, Map<YearMonth, Apuracao> apuracoes, List<Inventario> inventarios,
            int lancamentos, int documentosCancelados, List<String> avisos) {
    }

    private static final Set<String> USADOS = Set.of("0000", "0110", "0200", "C100", "C170", "C190", "C400", "C405",
            "C490", "C500", "C590", "C800", "C850", "D100", "D190", "D500", "D590", "A100", "A170", "E110", "E210", "E310", "H005",
            "M200", "M210", "M600", "9999");

    /** COD_SIT de documento cancelado, denegado ou inutilizado: fora do movimento. */
    private static final Set<String> SITUACAO_FORA = Set.of("02", "03", "04", "05");

    private SpedProjecaoParser() {
    }

    /** Documento em leitura: o cabeçalho (C100, D100...) e os lançamentos dele, gravados quando o próximo começa. */
    private static final class Documento {
        String chave;
        YearMonth mes;
        boolean entrada;
        Integer modelo;
        boolean fora;
        final List<LancamentoFiscal> itens = new ArrayList<>(); // C170 (com NCM)
        final List<LancamentoFiscal> resumo = new ArrayList<>(); // C190/D190/C590... (por CFOP)
    }

    public static Leitura ler(byte[] conteudo, Consumer<LancamentoFiscal> destino) {
        try {
            return ler(() -> new ByteArrayInputStream(conteudo), destino);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static Leitura ler(Fonte fonte, Consumer<LancamentoFiscal> destino) throws IOException {
        String tipo = "EFD";
        boolean contribuicoes = false;
        String nome = null;
        String cnpj = null;
        String uf = null;
        Integer municipio = null;
        String dtIni = null;
        String dtFin = null;
        String incidencia = null;
        YearMonth mesArquivo = null;
        Map<YearMonth, Apuracao> apuracoes = new LinkedHashMap<>();
        List<Inventario> inventarios = new ArrayList<>();
        Map<String, String[]> cadastro = new HashMap<>(); // código do item → {NCM, descrição}
        int[] foraDoLeiaute = { 0 };
        int[] lancamentos = { 0 };
        int cancelados = 0;
        boolean encerrado = false;
        Documento doc = null;
        Consumer<LancamentoFiscal> contar = l -> {
            lancamentos[0]++;
            destino.accept(l);
        };

        try (BufferedReader leitor = new BufferedReader(
                new InputStreamReader(SpedParser.semBom(fonte.abrir()), SpedParser.codificacao(fonte)), 1 << 16)) {
            String linha;
            while ((linha = leitor.readLine()) != null) {
                if (linha.length() < 6 || linha.charAt(0) != '|' || linha.charAt(5) != '|'
                        || !USADOS.contains(linha.substring(1, 5))) {
                    continue;
                }
                String[] f = linha.split("\\|", -1);
                String reg = f[1];
                // novo cabeçalho de documento (ou fim do bloco): grava o documento anterior
                if (doc != null && (reg.length() == 4 && reg.endsWith("00") || reg.equals("C405") || reg.equals("9999")
                        || reg.startsWith("E") || reg.startsWith("H") || reg.startsWith("M"))) {
                    gravar(doc, contar);
                    doc = null;
                }
                switch (reg) {
                    case "0000" -> {
                        if ("LECD".equals(f.length > 2 ? f[2] : null) || "LECF".equals(f.length > 2 ? f[2] : null)) {
                            throw new IllegalArgumentException("escrituração contábil (ECD/ECF), não fiscal");
                        }
                        // CNPJ numérico ou alfanumérico (a partir de julho de 2026)
                        if (f.length > 9 && f[4].matches("\\d{8}") && f[7].matches(SpedParser.CNPJ)) {
                            tipo = "EFD ICMS/IPI";
                            dtIni = SpedParser.dataSped(f[4]);
                            dtFin = SpedParser.dataSped(f[5]);
                            nome = f[6];
                            cnpj = f[7];
                            uf = SpedParser.campo(f, 9);
                            municipio = Valores.inteiro(SpedParser.campo(f, 11));
                        } else if (f.length > 10) {
                            tipo = "EFD Contribuições";
                            contribuicoes = true;
                            dtIni = SpedParser.dataSped(f[6]);
                            dtFin = SpedParser.dataSped(f[7]);
                            nome = f[8];
                            cnpj = f[9];
                            uf = SpedParser.campo(f, 10);
                            municipio = Valores.inteiro(SpedParser.campo(f, 11));
                        }
                        mesArquivo = mes(dtIni);
                    }
                    case "0110" -> incidencia = SpedParser.campo(f, 2);
                    case "0200" -> {
                        String cod = SpedParser.campo(f, 2);
                        if (cod != null) {
                            cadastro.put(cod, new String[] { SpedParser.somenteDigitos(SpedParser.campo(f, 8)),
                                    SpedParser.campo(f, 3) });
                        }
                    }
                    // ---------------------------------------------------------------- EFD ICMS/IPI
                    case "C100" -> {
                        if (!contribuicoes) {
                            doc = cabecalho(f, 2, 5, 6, 9, 10, 11);
                            cancelados += doc.fora ? 1 : 0;
                        }
                    }
                    case "C170" -> {
                        if (doc != null && !doc.fora) {
                            String[] cad = cadastro.getOrDefault(SpedParser.campo(f, 3), new String[2]);
                            Map<String, BigDecimal> c = new LinkedHashMap<>();
                            poe(c, "vProd", dec(f, 7, foraDoLeiaute));
                            poe(c, "vDesc", dec(f, 8, foraDoLeiaute));
                            poe(c, "vICMS", dec(f, 15, foraDoLeiaute));
                            doc.itens.add(lancamento(doc, SpedParser.campo(f, 11), cad[0], c, "C170", cad[1]));
                        }
                    }
                    case "C190", "C590", "D190", "D590" -> {
                        if (doc != null && !doc.fora) {
                            // |C190|CST|CFOP|ALIQ|VL_OPR|VL_BC|VL_ICMS|VL_BC_ST|VL_ICMS_ST|VL_RED_BC|VL_IPI|...
                            BigDecimal opr = Valores.zeroSeNulo(dec(f, 5, foraDoLeiaute));
                            if (reg.equals("C190")) {
                                opr = opr.subtract(Valores.zeroSeNulo(dec(f, 9, foraDoLeiaute)))
                                        .subtract(Valores.zeroSeNulo(dec(f, 11, foraDoLeiaute)));
                            }
                            Map<String, BigDecimal> c = new LinkedHashMap<>();
                            poe(c, "vProd", opr);
                            poe(c, "vICMS", dec(f, 7, foraDoLeiaute));
                            doc.resumo.add(lancamento(doc, SpedParser.campo(f, 3), null, c, reg, null));
                        }
                    }
                    case "C500" -> {
                        if (!contribuicoes) {
                            doc = cabecalho(f, 2, 5, 6, -1, 11, 12);
                            doc.modelo = 66; // energia elétrica: NF3e no leiaute novo
                        }
                    }
                    case "D100" -> {
                        if (!contribuicoes) {
                            doc = cabecalho(f, 2, 5, 6, 10, 11, 12);
                            doc.modelo = 57;
                        }
                    }
                    case "D500" -> {
                        if (!contribuicoes) {
                            doc = cabecalho(f, 2, 5, 6, -1, 10, 11);
                            doc.modelo = 62; // comunicação/telecomunicação: NFCom no leiaute novo
                        }
                    }
                    case "C405" -> {
                        // redução Z do cupom fiscal (ECF): os valores vêm no resumo C490
                        if (!contribuicoes) {
                            doc = new Documento();
                            doc.mes = mes(SpedParser.dataSped(SpedParser.campo(f, 2)));
                            doc.modelo = 65;
                        }
                    }
                    case "C490" -> {
                        if (doc != null && !doc.fora) {
                            Map<String, BigDecimal> c = new LinkedHashMap<>();
                            poe(c, "vProd", dec(f, 5, foraDoLeiaute));
                            poe(c, "vICMS", dec(f, 7, foraDoLeiaute));
                            doc.resumo.add(lancamento(doc, SpedParser.campo(f, 3), null, c, reg, null));
                        }
                    }
                    case "C800" -> {
                        // CF-e SAT: |C800|COD_MOD|COD_SIT|NUM_CFE|DT_DOC|...
                        if (!contribuicoes) {
                            doc = new Documento();
                            doc.fora = SITUACAO_FORA.contains(SpedParser.campo(f, 3));
                            doc.mes = mes(SpedParser.dataSped(SpedParser.campo(f, 5)));
                            doc.modelo = 65;
                            cancelados += doc.fora ? 1 : 0;
                        }
                    }
                    case "C850" -> {
                        if (doc != null && !doc.fora) {
                            Map<String, BigDecimal> c = new LinkedHashMap<>();
                            poe(c, "vProd", dec(f, 5, foraDoLeiaute));
                            poe(c, "vICMS", dec(f, 7, foraDoLeiaute));
                            doc.resumo.add(lancamento(doc, SpedParser.campo(f, 3), null, c, reg, null));
                        }
                    }
                    // |E110|VL_TOT_DEBITOS|...|VL_SLD_APURADO(11)|VL_TOT_DED|VL_ICMS_RECOLHER(13)|VL_SLD_CREDOR_TRANSPORTAR(14)|DEB_ESP(15)|
                    case "E110" -> {
                        if (mesArquivo != null) {
                            Apuracao a = apuracoes.computeIfAbsent(mesArquivo, k -> new Apuracao());
                            a.somarIcms("proprio", Valores.zeroSeNulo(dec(f, 13, foraDoLeiaute))
                                    .add(Valores.zeroSeNulo(dec(f, 15, foraDoLeiaute))));
                            a.icmsDebitos = Valores.zeroSeNulo(a.icmsDebitos).add(somar(f, foraDoLeiaute, 2, 3, 4, 5));
                            a.icmsCreditos = Valores.zeroSeNulo(a.icmsCreditos).add(somar(f, foraDoLeiaute, 6, 7, 8, 9));
                            a.icmsSaldoAnterior = Valores.zeroSeNulo(a.icmsSaldoAnterior).add(somar(f, foraDoLeiaute, 10));
                            BigDecimal credor = dec(f, 14, foraDoLeiaute);
                            if (credor != null && credor.signum() > 0) {
                                a.icmsSaldoCredor = Valores.zeroSeNulo(a.icmsSaldoCredor).add(credor);
                            }
                        }
                    }
                    // |E210|IND_MOV_ST|...|VL_ICMS_RECOL_ST(13)|VL_SLD_CRED_ST_TRANSPORTAR(14)|DEB_ESP_ST(15)|
                    case "E210" -> {
                        if (mesArquivo != null) {
                            BigDecimal v = Valores.zeroSeNulo(dec(f, 13, foraDoLeiaute)).add(Valores.zeroSeNulo(dec(f, 15, foraDoLeiaute)));
                            if (v.signum() != 0) {
                                apuracoes.computeIfAbsent(mesArquivo, k -> new Apuracao()).somarIcms("st", v);
                            }
                        }
                    }
                    // |E310|IND_MOV|...|VL_RECOL_DIFAL(10)|VL_SLD_CRED_TRANSP(11)|DEB_ESP_DIFAL(12)|...|VL_RECOL_FCP(20)|...|DEB_ESP_FCP(22)|
                    case "E310" -> {
                        if (mesArquivo != null) {
                            BigDecimal v = somar(f, foraDoLeiaute, 10, 12, 20, 22);
                            if (v.signum() != 0) {
                                apuracoes.computeIfAbsent(mesArquivo, k -> new Apuracao()).somarIcms("difal", v);
                            }
                        }
                    }
                    case "H005" -> {
                        BigDecimal v = dec(f, 3, foraDoLeiaute);
                        if (v != null) {
                            inventarios.add(new Inventario(SpedParser.dataSped(SpedParser.campo(f, 2)), v));
                        }
                    }
                    // ---------------------------------------------------------------- EFD Contribuições
                    case "A100" -> {
                        if (contribuicoes) {
                            // |A100|IND_OPER|IND_EMIT|COD_PART|COD_SIT|SER|SUB|NUM_DOC|CHV_NFSE|DT_DOC|DT_EXE_SERV|...
                            doc = new Documento();
                            doc.entrada = "0".equals(SpedParser.campo(f, 2));
                            doc.fora = SITUACAO_FORA.contains(SpedParser.campo(f, 5));
                            doc.mes = mes(SpedParser.dataSped(SpedParser.campo(f, 10)));
                            doc.modelo = 91;
                            cancelados += doc.fora ? 1 : 0;
                        }
                    }
                    case "A170" -> {
                        if (doc != null && !doc.fora) {
                            Map<String, BigDecimal> c = new LinkedHashMap<>();
                            poe(c, "vProd", dec(f, 5, foraDoLeiaute));
                            poe(c, "vDesc", dec(f, 6, foraDoLeiaute));
                            String[] cad = cadastro.getOrDefault(SpedParser.campo(f, 3), new String[2]);
                            // serviço sem CFOP: o sentido vem do A100 (prestado = saída)
                            doc.itens.add(lancamento(doc, null, null, c, "A170", cad[1]));
                        }
                    }
                    case "M200", "M600" -> {
                        if (mesArquivo != null) {
                            Apuracao a = apuracoes.computeIfAbsent(mesArquivo, k -> new Apuracao());
                            BigDecimal v = dec(f, 13, foraDoLeiaute);
                            if (reg.equals("M200")) {
                                a.pis = v;
                            } else {
                                a.cofins = v;
                            }
                        }
                    }
                    case "M210" -> {
                        if (mesArquivo != null) {
                            Apuracao a = apuracoes.computeIfAbsent(mesArquivo, k -> new Apuracao());
                            BigDecimal v = dec(f, 3, foraDoLeiaute);
                            if (v != null) {
                                a.receitaBruta = Valores.zeroSeNulo(a.receitaBruta).add(v);
                            }
                        }
                    }
                    case "9999" -> encerrado = true;
                    default -> {
                        // registro só usado para fechar o documento anterior
                    }
                }
            }
            if (doc != null) {
                gravar(doc, contar);
            }
        }
        List<String> avisos = new ArrayList<>();
        if (!encerrado) {
            avisos.add("arquivo incompleto: falta o registro 9999, que encerra o SPED. Confira se todos os movimentos foram lidos.");
        }
        if (foraDoLeiaute[0] > 0) {
            avisos.add(foraDoLeiaute[0] + " valor(es) com ponto decimal foram desconsiderados (o leiaute do SPED usa vírgula).");
        }
        if (uf != null && !uf.matches("[A-Za-z]{2}")) {
            uf = null;
        }
        return new Leitura(tipo, nome, cnpj, uf == null ? null : uf.toUpperCase(), municipio, dtIni, dtFin, incidencia,
                apuracoes, inventarios, lancamentos[0], cancelados, avisos);
    }

    /** Cabeçalho de documento; índices dos campos IND_OPER, COD_MOD, COD_SIT, chave, DT_DOC e DT_E_S (-1: não há). */
    private static Documento cabecalho(String[] f, int iOper, int iMod, int iSit, int iChave, int iData, int iEntrada) {
        Documento d = new Documento();
        d.entrada = "0".equals(SpedParser.campo(f, iOper));
        d.modelo = Valores.inteiro(SpedParser.campo(f, iMod));
        d.fora = SITUACAO_FORA.contains(SpedParser.campo(f, iSit));
        d.chave = iChave < 0 ? null : SpedParser.campo(f, iChave);
        String data = SpedParser.dataSped(SpedParser.campo(f, iData));
        String entradaEm = SpedParser.dataSped(SpedParser.campo(f, iEntrada));
        // na entrada vale a data de entrada/aquisição (quando informada), que é a do crédito
        d.mes = mes(d.entrada && entradaEm != null ? entradaEm : data);
        return d;
    }

    private static LancamentoFiscal lancamento(Documento d, String cfop, String ncm, Map<String, BigDecimal> comp,
            String registro, String descricao) {
        return new LancamentoFiscal(d.chave, d.mes, d.entrada, cfop, false, d.modelo, ncm, null, null, null, comp,
                registro, false, descricao);
    }

    /** Itens (C170, com NCM) quando a nota tem; senão o resumo por CFOP (C190 e afins). */
    private static void gravar(Documento d, Consumer<LancamentoFiscal> destino) {
        if (d.fora || d.mes == null) {
            return;
        }
        (d.itens.isEmpty() ? d.resumo : d.itens).forEach(destino);
    }

    private static BigDecimal dec(String[] f, int i, int[] foraDoLeiaute) {
        return SpedParser.decimalSped(SpedParser.campo(f, i), foraDoLeiaute);
    }

    private static BigDecimal somar(String[] f, int[] foraDoLeiaute, int... campos) {
        BigDecimal v = BigDecimal.ZERO;
        for (int i : campos) {
            v = v.add(Valores.zeroSeNulo(dec(f, i, foraDoLeiaute)));
        }
        return v;
    }

    private static void poe(Map<String, BigDecimal> c, String chave, BigDecimal v) {
        if (v != null && v.signum() != 0) {
            c.put(chave, v);
        }
    }

    private static YearMonth mes(String iso) {
        try {
            return iso == null ? null : YearMonth.from(LocalDate.parse(iso));
        } catch (RuntimeException e) {
            return null;
        }
    }
}
