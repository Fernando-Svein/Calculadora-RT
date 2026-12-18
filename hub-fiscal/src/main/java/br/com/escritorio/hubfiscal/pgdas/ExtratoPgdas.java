package br.com.escritorio.hubfiscal.pgdas;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import br.com.escritorio.hubfiscal.config.ErroHandler.ErroNegocio;

/**
 * Leitura do "Extrato do Simples Nacional" do PGDAS-D em PDF, para a Precificação: período, receitas (RPA, RBT12 e o
 * histórico dos meses anteriores) e o débito de cada atividade com as parcelas (ICMS-ST, monofásico).
 *
 * <p>Nome empresarial e CNPJ não saem daqui: o CNPJ básico só serve para conferir se o extrato é da empresa
 * escolhida na tela.
 */
public final class ExtratoPgdas {

    private ExtratoPgdas() {
    }

    /** O extrato tem poucas páginas; mesmo com muitos estabelecimentos, 50 bastam. */
    static final int LIMITE_PAGINAS = 50;
    static final int LIMITE_CARACTERES_POR_PAGINA = 50_000;

    public record Parcela(BigDecimal valor, boolean substituicaoIcms, boolean monofasico, String detalhe) {
    }

    /** Débito declarado de uma atividade. {@code tributos}: IRPJ, CSLL, COFINS, PIS/Pasep, INSS/CPP, ICMS, IPI, ISS. */
    public record Atividade(String descricao, boolean revenda, BigDecimal receita, Map<String, BigDecimal> tributos,
            BigDecimal total, List<Parcela> parcelas) {
    }

    public record Mes(String mes, BigDecimal valor) {
    }

    /**
     * Extrato interpretado. {@code rbt12} é a do PA do extrato (definiu a alíquota daquele mês);
     * {@code rbt12Proximo} é a do mês seguinte ({@code paProximo}) = 11 meses do histórico + RPA, ou null se faltar
     * algum mês no histórico. {@code prova}: RBT12 − receita do mês que sai da janela + RPA (deve dar
     * {@code rbt12Proximo}). {@code confereEmpresa}: null se a tela não mandou empresa.
     */
    public record Extrato(String pa, String uf, String fatorR, BigDecimal rpa, BigDecimal rbt12, List<Mes> historico,
            String paProximo, BigDecimal rbt12Proximo, String inicioJanela, BigDecimal somaOnzeMeses, String mesQueSai,
            BigDecimal valorQueSai, BigDecimal prova, List<Atividade> atividades, BigDecimal totalDebito,
            Boolean confereEmpresa, List<String> avisos) {
    }

    /** Extrator que para na página que passar do limite de caracteres (PDF malicioso que descompacta em gigabytes). */
    private static final class Extrator extends PDFTextStripper {
        private int naPagina;

        @Override
        protected void startPage(PDPage page) throws IOException {
            naPagina = 0;
            super.startPage(page);
        }

        @Override
        protected void processTextPosition(TextPosition text) {
            if (++naPagina > LIMITE_CARACTERES_POR_PAGINA) {
                throw new ErroNegocio("O PDF tem uma página de texto grande demais: não parece um extrato do PGDAS-D.");
            }
            super.processTextPosition(text);
        }
    }

    /** Lê o PDF e interpreta o extrato. {@code cnpjEmpresa}: CNPJ da empresa da tela (opcional), para conferir. */
    public static Extrato ler(byte[] pdf, String cnpjEmpresa) {
        String texto;
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            if (doc.isEncrypted()) {
                throw new ErroNegocio("PDF protegido por senha: baixe o extrato de novo no PGDAS-D, sem proteção.");
            }
            Extrator s = new Extrator();
            s.setSortByPosition(true);
            s.setEndPage(LIMITE_PAGINAS);
            texto = s.getText(doc);
        } catch (IOException e) {
            throw new ErroNegocio("Não foi possível ler o PDF. O arquivo pode estar corrompido.");
        }
        return interpretar(texto, cnpjEmpresa);
    }

    private static final String V = "(\\d{1,3}(?:\\.\\d{3})*,\\d{2})";
    private static final Pattern PA = Pattern.compile("Per[ií]odo de Apura[cç][aã]o \\(PA\\):\\s*(\\d{2}/\\d{4})");
    private static final Pattern RPA = Pattern.compile("Receita Bruta do PA \\(RPA\\)[^\\d\\n]*" + V + "\\s+" + V + "\\s+" + V);
    private static final Pattern RBT12 = Pattern.compile("\\(RBT12\\)\\s+" + V + "\\s+" + V + "\\s+" + V);
    private static final Pattern UF = Pattern.compile("\\bUF:\\s*([A-Z]{2})\\b");
    private static final Pattern FATOR_R = Pattern.compile("Fator r\\s*=\\s*([^\\n]+)");
    private static final Pattern CNPJ_BASICO = Pattern.compile("CNPJ B[aá]sico:\\s*([\\d./-]+)");
    private static final Pattern MES_VALOR = Pattern.compile("(\\d{2}/\\d{4})\\s+" + V);
    private static final Pattern CAB_ATIVIDADE = Pattern.compile("Valor do D[ée]bito por Tributo para a Atividade \\(R\\$\\):");
    private static final Pattern FIM_ATIVIDADE = Pattern.compile(
            "Informa[cç][oõ]es por Estabelecimento|CNPJ Estabelecimento:|\\d\\) Total Geral da Empresa");
    private static final Pattern RECEITA = Pattern.compile("Receita Bruta Informada:\\s*R\\$\\s*" + V);
    /** Linha de títulos (IRPJ ... Total) seguida da linha de valores. */
    private static final Pattern TABELA = Pattern.compile("((?:[A-Z][A-Za-z/]*[ ]+)+Total)[ ]*\\n[ ]*((?:" + V + "[ ]+)*" + V + ")");
    private static final Pattern PARCELA = Pattern.compile("Parcela \\d+:");
    private static final Pattern VALOR_PARCELA = Pattern.compile("R\\$\\s*" + V);
    private static final Pattern ST = Pattern.compile("Substitui[cç][aã]o tribut[aá]ria[^:\\n]*:([^\\n]*)", Pattern.CASE_INSENSITIVE);
    private static final Pattern MONO = Pattern.compile("monof[aá]sica[^:\\n]*:([^\\n]*)", Pattern.CASE_INSENSITIVE);
    private static final Pattern TOTAL_GERAL = Pattern.compile("Total Geral da Empresa");

    static Extrato interpretar(String bruto, String cnpjEmpresa) {
        String t = normalizar(bruto);
        Matcher pa = PA.matcher(t);
        Matcher rbt = RBT12.matcher(t);
        if (!pa.find() || !rbt.find()) {
            throw new ErroNegocio("Não encontrei o período nem a RBT12 neste arquivo. Envie o \"Extrato do Simples Nacional\" "
                    + "do PGDAS-D em PDF (o que o portal gera depois da apuração).");
        }
        List<String> avisos = new ArrayList<>();
        String periodo = pa.group(1);
        BigDecimal rbt12 = valor(rbt.group(3));
        Matcher rpaM = RPA.matcher(t);
        BigDecimal rpa = rpaM.find() ? valor(rpaM.group(3)) : null;
        Matcher ufM = UF.matcher(t);
        String uf = ufM.find() ? ufM.group(1) : null;
        Matcher fr = FATOR_R.matcher(t);
        String fatorR = fr.find() ? fr.group(1).trim() : null;

        Map<String, BigDecimal> historico = historico(t);

        // RBT12 do mês seguinte ao PA: os 11 meses anteriores ao PA + a receita do PA
        int mes = Integer.parseInt(periodo.substring(0, 2));
        int ano = Integer.parseInt(periodo.substring(3));
        String paProximo = chave(mes == 12 ? 1 : mes + 1, mes == 12 ? ano + 1 : ano);
        BigDecimal soma = BigDecimal.ZERO;
        boolean completo = rpa != null;
        String inicio = null;
        for (int i = 1; i <= 11; i++) {
            String k = mesesAntes(mes, ano, i);
            if (i == 11) {
                inicio = k;
            }
            BigDecimal v = historico.get(k);
            if (v == null) {
                completo = false;
            } else {
                soma = soma.add(v);
            }
        }
        String mesQueSai = chave(mes, ano - 1);
        BigDecimal valorQueSai = historico.get(mesQueSai);
        BigDecimal rbt12Proximo = completo ? soma.add(rpa) : null;
        BigDecimal prova = rpa != null && valorQueSai != null ? rbt12.subtract(valorQueSai).add(rpa) : null;
        if (rpa == null) {
            avisos.add("Receita do PA não encontrada: a RBT12 do mês seguinte não pôde ser projetada.");
        } else if (!completo) {
            avisos.add("O histórico do extrato não tem os 11 meses anteriores ao PA (empresa recente?): foi usada a RBT12 "
                    + "do próprio extrato. Confira e, se preciso, informe a RBT12.");
        }

        List<Atividade> atividades = atividades(t);
        if (atividades.isEmpty()) {
            avisos.add("Nenhuma atividade com receita encontrada no extrato.");
        }
        BigDecimal totalDebito = null;
        Matcher tg = TOTAL_GERAL.matcher(t);
        if (tg.find()) {
            Map<String, BigDecimal> tab = tabela(t.substring(tg.end()));
            totalDebito = tab == null ? null : tab.get("Total");
        }

        Boolean confere = null;
        String digitos = cnpjEmpresa == null ? "" : cnpjEmpresa.replaceAll("\\D", "");
        Matcher cb = CNPJ_BASICO.matcher(t);
        if (digitos.length() >= 8 && cb.find()) {
            String basico = cb.group(1).replaceAll("\\D", "");
            confere = basico.length() >= 8 && basico.substring(0, 8).equals(digitos.substring(0, 8));
        }

        List<Mes> meses = historico.entrySet().stream().map(e -> new Mes(e.getKey(), e.getValue())).toList();
        return new Extrato(periodo, uf, fatorR, rpa, rbt12, meses, completo ? paProximo : null, rbt12Proximo,
                completo ? inicio : null, completo ? soma : null, mesQueSai, valorQueSai, prova, atividades, totalDebito,
                confere, avisos);
    }

    /** Sem rodapés de página, sem as linhas de ponto e com espaços simples. */
    private static String normalizar(String s) {
        StringBuilder sb = new StringBuilder();
        for (String linha : s.replace("\r", "").split("\n")) {
            String l = linha.replace(' ', ' ').replaceAll("[ \\t]+", " ").trim();
            if (l.isEmpty() || l.equals(".") || l.matches("P[aá]gina \\d+")) {
                continue;
            }
            sb.append(l).append('\n');
        }
        return sb.toString();
    }

    /** Receitas brutas anteriores por mês: mercado interno + externo. */
    private static Map<String, BigDecimal> historico(String t) {
        int ini = t.indexOf("Receitas Brutas Anteriores");
        String trecho = ini < 0 ? "" : t.substring(ini);
        int fim = trecho.indexOf("Folha de Sal");
        if (fim > 0) {
            trecho = trecho.substring(0, fim);
        }
        // ordenado pela data (aaaa/mm), mas a chave mostrada continua mm/aaaa
        Map<String, BigDecimal> porMes = new TreeMap<>((a, b) -> (a.substring(3) + a.substring(0, 2))
                .compareTo(b.substring(3) + b.substring(0, 2)));
        Matcher m = MES_VALOR.matcher(trecho);
        while (m.find()) {
            porMes.merge(m.group(1), valor(m.group(2)), BigDecimal::add);
        }
        return porMes;
    }

    private static List<Atividade> atividades(String t) {
        List<Atividade> lista = new ArrayList<>();
        Matcher cab = CAB_ATIVIDADE.matcher(t);
        List<Integer> inicios = new ArrayList<>();
        while (cab.find()) {
            inicios.add(cab.end());
        }
        for (int i = 0; i < inicios.size(); i++) {
            String trecho = t.substring(inicios.get(i), i + 1 < inicios.size() ? inicios.get(i + 1) : t.length());
            Matcher fim = FIM_ATIVIDADE.matcher(trecho);
            if (fim.find()) {
                trecho = trecho.substring(0, fim.start());
            }
            Matcher rec = RECEITA.matcher(trecho);
            if (!rec.find()) {
                continue;
            }
            String descricao = trecho.substring(0, rec.start()).replaceAll("\\s+", " ").trim();
            BigDecimal receita = valor(rec.group(1));
            if (receita.signum() <= 0) {
                continue;
            }
            String depois = trecho.substring(rec.end());
            Map<String, BigDecimal> tributos = tabela(depois);
            BigDecimal total = tributos == null ? null : tributos.remove("Total");
            List<Parcela> parcelas = parcelas(depois);
            if (parcelas.isEmpty()) {
                parcelas = List.of(new Parcela(receita, false, false, ""));
            }
            boolean revenda = descricao.toLowerCase(Locale.ROOT).startsWith("revenda de mercadorias");
            lista.add(new Atividade(descricao, revenda, receita, tributos == null ? Map.of() : tributos, total, parcelas));
        }
        return lista;
    }

    /** Primeira tabela "IRPJ CSLL ... Total" do trecho: título → valor (null se as colunas não casarem). */
    private static Map<String, BigDecimal> tabela(String trecho) {
        Matcher m = TABELA.matcher(trecho);
        if (!m.find()) {
            return null;
        }
        String[] titulos = m.group(1).trim().split(" ");
        String[] valores = m.group(2).trim().split(" ");
        if (titulos.length != valores.length) {
            return null;
        }
        Map<String, BigDecimal> mapa = new LinkedHashMap<>();
        for (int i = 0; i < titulos.length; i++) {
            mapa.put(titulos[i], valor(valores[i]));
        }
        return mapa;
    }

    private static List<Parcela> parcelas(String trecho) {
        List<Parcela> lista = new ArrayList<>();
        String[] partes = PARCELA.split(trecho);
        for (int i = 1; i < partes.length; i++) {
            String q = partes[i];
            Matcher v = VALOR_PARCELA.matcher(q);
            if (!v.find()) {
                continue;
            }
            Matcher st = ST.matcher(q);
            Matcher mono = MONO.matcher(q);
            boolean temSt = st.find() && st.group(1).toUpperCase(Locale.ROOT).contains("ICMS");
            boolean temMono = mono.find() && mono.group(1).toUpperCase(Locale.ROOT).matches(".*(PIS|COFINS).*");
            String detalhe = q.substring(v.end()).replaceAll("\\s+", " ").trim();
            if (detalhe.length() > 300) {
                detalhe = detalhe.substring(0, 300) + "…";
            }
            lista.add(new Parcela(valor(v.group(1)), temSt, temMono, detalhe));
        }
        return lista;
    }

    private static BigDecimal valor(String s) {
        return new BigDecimal(s.replace(".", "").replace(',', '.'));
    }

    private static String chave(int mes, int ano) {
        return String.format("%02d/%d", mes, ano);
    }

    private static String mesesAntes(int mes, int ano, int n) {
        int m = mes - n;
        int a = ano;
        while (m < 1) {
            m += 12;
            a--;
        }
        return chave(m, a);
    }
}
