package br.com.escritorio.hubfiscal.importacao;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

/**
 * Leitura de balancete, balanço ou DRE em PDF gerado pelo sistema contábil (com texto; PDF escaneado não tem o que
 * ler). Cada linha com descrição e valores no formato brasileiro ("1.234,56", com D/C ou parênteses) vira uma conta:
 * <ul>
 * <li>com 4 ou mais valores (saldo anterior, débito, crédito, saldo atual), vale o saldo atual;</li>
 * <li>com 1 a 3 valores, vale o último (DRE e balanço costumam trazer só o valor do período).</li>
 * </ul>
 * O tipo (despesa, receita ou estoque) vem da descrição e do código; contas com filhas no mesmo arquivo (pelo código,
 * ex.: 4.1 e 4.1.01) são marcadas como sintéticas. O período vem do texto ("01/01/2026 a 30/09/2026"); o valor é
 * dividido igualmente pelos meses dele. Por ser heurística, a tela mostra tudo para o escritório revisar antes de usar.
 */
public final class BalancetePdfParser {

    /** Resultado: contas, período reconhecido e avisos. */
    public record Leitura(String periodoInicial, String periodoFinal, List<ContaContabil> contas, List<String> avisos) {
    }

    private static final Pattern VALOR = Pattern.compile(
            "(?<![\\d,.])(\\(?-?\\d{1,3}(?:\\.\\d{3})*,\\d{2}\\)?)(\\s*[DdCc](?![A-Za-zÀ-ú]))?");
    private static final Pattern CODIGO = Pattern.compile("^\\s*(\\d+(?:[.\\-]\\d+)*)\\s+(.*)$");
    private static final Pattern PERIODO = Pattern.compile(
            "(\\d{2}/\\d{2}/\\d{4})\\s*(?:a|até|ate|-|–|à)\\s*(\\d{2}/\\d{2}/\\d{4})", Pattern.CASE_INSENSITIVE);
    private static final Pattern PERIODO_MES = Pattern.compile(
            "(\\d{2}/\\d{4})\\s*(?:a|até|ate|-|–|à)\\s*(\\d{2}/\\d{4})", Pattern.CASE_INSENSITIVE);
    private static final Pattern DATA = Pattern.compile("(\\d{2}/\\d{2}/\\d{4})");
    private static final DateTimeFormatter BR = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter MES_BR = DateTimeFormatter.ofPattern("MM/yyyy");
    /** Limite de contas por arquivo (PDF enorme ou que não é balancete). */
    private static final int LIMITE_CONTAS = 5_000;

    private BalancetePdfParser() {
    }

    public static boolean parecePdf(byte[] inicio) {
        return inicio.length >= 5 && inicio[0] == '%' && inicio[1] == 'P' && inicio[2] == 'D' && inicio[3] == 'F' && inicio[4] == '-';
    }

    /**
     * Limites da leitura: um balancete real tem poucas dezenas de páginas e alguns milhares de caracteres por página. Sem
     * eles, um PDF de 4 MB com uma página que descompacta em 1,5 GB de texto prendia uma vaga da fila por 2 minutos
     * (auditoria de 30/11/2026).
     */
    static final int LIMITE_PAGINAS = 300;
    static final int LIMITE_CARACTERES_POR_PAGINA = 100_000;

    /** Leitura interrompida ao passar do limite de caracteres numa página. */
    private static final class PaginaGrandeDemais extends RuntimeException {
        private static final long serialVersionUID = 1L;

        PaginaGrandeDemais() {
            super(null, null, false, false);
        }
    }

    /** Extrator de texto que para de ler a página que passar de {@link #LIMITE_CARACTERES_POR_PAGINA}. */
    private static final class Extrator extends PDFTextStripper {
        private int naPagina;

        @Override
        protected void startPage(org.apache.pdfbox.pdmodel.PDPage page) throws IOException {
            naPagina = 0;
            super.startPage(page);
        }

        @Override
        protected void processTextPosition(org.apache.pdfbox.text.TextPosition text) {
            if (++naPagina > LIMITE_CARACTERES_POR_PAGINA) {
                throw new PaginaGrandeDemais();
            }
            super.processTextPosition(text);
        }
    }

    /** Lê o PDF do disco (o arquivo não é carregado inteiro na memória). */
    public static Leitura ler(Path pdf, String origem) {
        String texto;
        List<String> avisos = new ArrayList<>();
        try (PDDocument doc = Loader.loadPDF(pdf.toFile())) {
            if (doc.isEncrypted()) {
                return new Leitura(null, null, List.of(), List.of("PDF protegido por senha: gere o relatório sem proteção."));
            }
            Extrator s = new Extrator();
            s.setSortByPosition(true);
            if (doc.getNumberOfPages() > LIMITE_PAGINAS) {
                s.setEndPage(LIMITE_PAGINAS);
                avisos.add("PDF com " + doc.getNumberOfPages() + " páginas: só as " + LIMITE_PAGINAS + " primeiras foram lidas.");
            }
            texto = s.getText(doc);
        } catch (PaginaGrandeDemais e) {
            return new Leitura(null, null, List.of(), List.of("PDF com uma página de texto grande demais (mais de "
                    + LIMITE_CARACTERES_POR_PAGINA + " caracteres): não parece um balancete. Envie a ECD/ECF ou o relatório do sistema contábil."));
        } catch (IOException | RuntimeException e) {
            return new Leitura(null, null, List.of(), List.of("não foi possível ler o PDF (" + e.getClass().getSimpleName() + ")."));
        }
        if (texto == null || texto.isBlank()) {
            return new Leitura(null, null, List.of(), List.of("PDF sem texto (imagem escaneada): exporte o relatório do "
                    + "sistema contábil em PDF com texto, ou envie a ECD/ECF."));
        }
        YearMonth[] periodo = periodo(texto);
        if (periodo == null) {
            avisos.add("período do relatório não reconhecido: os valores foram tratados como de um único mês. Confira na revisão.");
        }
        List<ContaContabil> contas = new ArrayList<>();
        for (String linha : texto.split("\\R")) {
            ContaContabil c = conta(linha, origem, periodo);
            if (c != null) {
                contas.add(c);
                if (contas.size() >= LIMITE_CONTAS) {
                    avisos.add("mais de " + LIMITE_CONTAS + " linhas com valores: só as primeiras foram lidas.");
                    break;
                }
            }
        }
        marcarSinteticas(contas);
        if (contas.isEmpty()) {
            avisos.add("nenhuma conta com valor foi reconhecida neste PDF.");
        }
        return new Leitura(periodo == null ? null : periodo[0].toString(), periodo == null ? null : periodo[1].toString(),
                contas, avisos);
    }

    /** Uma linha do relatório como conta, ou null se não tiver descrição e valor. */
    static ContaContabil conta(String linha, String origem, YearMonth[] periodo) {
        Matcher m = VALOR.matcher(linha);
        List<BigDecimal> valores = new ArrayList<>();
        int inicioValores = -1;
        while (m.find()) {
            if (inicioValores < 0) {
                inicioValores = m.start();
            }
            valores.add(valor(m.group(1), m.group(2)));
        }
        if (valores.isEmpty() || inicioValores <= 0) {
            return null;
        }
        String antes = linha.substring(0, inicioValores).trim();
        String codigo = null;
        Matcher mc = CODIGO.matcher(antes);
        if (mc.matches()) {
            codigo = mc.group(1);
            antes = mc.group(2).trim();
        }
        String descricao = antes.replaceAll("^[-–()+=\\s.]+", "").replaceAll("[\\s.:]+$", "").trim();
        if (descricao.length() < 3 || !descricao.matches(".*[A-Za-zÀ-ú]{3}.*") || descricao.matches("(?i).*(p[áa]gina|folha)\\s*\\d.*")) {
            return null;
        }
        // saldo atual (balancete com 4 colunas) ou o valor do período (DRE/balanço): é sempre o último da linha
        BigDecimal v = valores.get(valores.size() - 1);
        ContaContabil c = new ContaContabil();
        c.codigo = codigo;
        c.descricao = descricao;
        c.origem = origem + " (PDF)";
        c.tipo = tipo(codigo, descricao, v);
        if (c.tipo == null || v.signum() == 0) {
            return null;
        }
        BigDecimal abs = v.abs();
        if (periodo == null) {
            c.somar(YearMonth.now(), abs);
            c.criterio = "valor do relatório (período não reconhecido)";
        } else if (c.tipo == ContaContabil.Tipo.ESTOQUE) {
            c.porMes.put(periodo[1], abs);
            c.criterio = "saldo no fim do período do relatório";
        } else {
            ContabilParser.distribuir(c, periodo[0], periodo[1], abs);
            long meses = periodo[0].until(periodo[1], java.time.temporal.ChronoUnit.MONTHS) + 1;
            c.criterio = meses > 1 ? "total do período ÷ " + meses + " meses" : "valor do mês";
        }
        return c;
    }

    /** Despesa, receita ou estoque pela descrição (e pelo grupo do código); null para as demais contas patrimoniais. */
    static ContaContabil.Tipo tipo(String codigo, String descricao, BigDecimal valor) {
        String d = descricao.toUpperCase(Locale.ROOT);
        if (ContabilParser.ehEstoque(d)) {
            return ContaContabil.Tipo.ESTOQUE;
        }
        boolean deducao = d.contains("DEDU") || d.contains("DEVOLU") || d.contains("CUSTO");
        // "Receita de serviços" é receita mesmo tendo "serviço"; "Fretes sobre vendas" é despesa mesmo tendo "vendas"
        if (d.matches(".*\\bRECEITAS?\\b.*") && !deducao) {
            return ContaContabil.Tipo.RECEITA;
        }
        // plano de contas comum: 3 = resultado/receitas, 4 = custos e despesas
        if (d.matches(".*\\b(DESPESAS?|CUSTOS?|GASTOS?)\\b.*") || CategoriaDespesa.sugerir(descricao) != null
                || codigo != null && codigo.startsWith("4")) {
            return ContaContabil.Tipo.DESPESA;
        }
        if (d.matches(".*\\b(VENDAS?|FATURAMENTO)\\b.*") && !deducao) {
            return ContaContabil.Tipo.RECEITA;
        }
        return null;
    }

    /** Conta com outra do mesmo arquivo "debaixo" dela pelo código (4.1 → 4.1.01) é sintética. */
    static void marcarSinteticas(List<ContaContabil> contas) {
        for (ContaContabil c : contas) {
            if (c.codigo == null) {
                continue;
            }
            String prefixo = c.codigo + ".";
            String prefixo2 = c.codigo + "-";
            c.sintetica = contas.stream().anyMatch(o -> o != c && o.codigo != null
                    && (o.codigo.startsWith(prefixo) || o.codigo.startsWith(prefixo2)));
        }
    }

    private static BigDecimal valor(String numero, String dc) {
        boolean negativo = numero.startsWith("(") || numero.startsWith("-");
        BigDecimal v = new BigDecimal(numero.replaceAll("[()\\-]", "").replace(".", "").replace(',', '.'));
        if (negativo || dc != null && dc.trim().equalsIgnoreCase("C")) {
            v = v.negate();
        }
        return v;
    }

    /** Período do relatório: "dd/mm/aaaa a dd/mm/aaaa", "mm/aaaa a mm/aaaa" ou uma data só (início do ano até ela). */
    static YearMonth[] periodo(String texto) {
        String cab = texto.length() > 3000 ? texto.substring(0, 3000) : texto;
        try {
            Matcher m = PERIODO.matcher(cab);
            if (m.find()) {
                YearMonth a = YearMonth.from(LocalDate.parse(m.group(1), BR));
                YearMonth b = YearMonth.from(LocalDate.parse(m.group(2), BR));
                return b.isBefore(a) ? null : new YearMonth[] { a, b };
            }
            Matcher mm = PERIODO_MES.matcher(cab);
            if (mm.find()) {
                YearMonth a = YearMonth.parse(mm.group(1), MES_BR);
                YearMonth b = YearMonth.parse(mm.group(2), MES_BR);
                return b.isBefore(a) ? null : new YearMonth[] { a, b };
            }
            Matcher d = DATA.matcher(cab);
            if (d.find()) {
                YearMonth b = YearMonth.from(LocalDate.parse(d.group(1), BR));
                return new YearMonth[] { YearMonth.of(b.getYear(), 1), b };
            }
        } catch (RuntimeException e) {
            return null;
        }
        return null;
    }
}
