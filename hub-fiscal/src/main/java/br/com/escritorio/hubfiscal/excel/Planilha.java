package br.com.escritorio.hubfiscal.excel;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.PrintSetup;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.streaming.SXSSFSheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFColor;
import org.apache.poi.xssf.usermodel.XSSFFont;

/**
 * Construtor simples de planilhas .xlsx (Apache POI, modo streaming para volumes grandes), com o visual padrão do
 * hub: cabeçalho destacado, filtros, painel congelado, bordas leves, linhas alternadas, quebra de linha nos textos
 * longos, moeda, cores por status e resultado da calculadora oficial colorido (Aceita/Rejeitada).
 */
public class Planilha implements AutoCloseable {

    /** Definição de coluna. */
    public record Coluna(String titulo, int largura, Tipo tipo) {
        public static Coluna texto(String t, int l) {
            return new Coluna(t, l, Tipo.TEXTO);
        }

        /** Texto que pode ter várias linhas: quebra dentro da célula e aumenta a altura da linha (até 6 linhas). */
        public static Coluna textoLongo(String t, int l) {
            return new Coluna(t, l, Tipo.TEXTO_LONGO);
        }

        /** Resposta da calculadora oficial: "Aceita" em verde, "Rejeitada..." em vermelho, "Não conferida..." em laranja. */
        public static Coluna resultado(String t, int l) {
            return new Coluna(t, l, Tipo.RESULTADO);
        }

        public static Coluna moeda(String t) {
            return new Coluna(t, 14, Tipo.MOEDA);
        }

        public static Coluna numero(String t) {
            return new Coluna(t, 12, Tipo.NUMERO);
        }

        public static Coluna percentual(String t) {
            return new Coluna(t, 11, Tipo.PERCENTUAL);
        }
    }

    /**
     * {@code PERCENTUAL}: o número já em % (ex.: 0,9 = 0,9%), como vem das calculadoras. {@code PROPORCAO}: fração
     * mostrada como % (0,125 = 12,5%), usada nos painéis de resumo.
     */
    public enum Tipo {
        TEXTO, TEXTO_LONGO, RESULTADO, MOEDA, NUMERO, PERCENTUAL, PROPORCAO
    }

    private static final String AZUL = "1F3A5F";
    private static final String BORDA = "D5DBE3";
    private static final String ZEBRA = "F4F6F9";
    private static final String FUNDO_TOTAL = "E3EAF4";
    /** Linhas de total: a primeira célula começa com um destes textos (ex.: "TOTAL GERAL", "Subtotal – ..."). */
    // exatos: a 1ª coluna de várias abas é o nome da empresa, e "TOTAL DISTRIBUIDORA LTDA" não é linha de total
    private static final List<String> PREFIXOS_TOTAL = List.of("TOTAL GERAL", "Subtotal – ");
    /** Altura de uma linha de texto (Calibri 11) e limite de linhas visíveis por célula. */
    private static final float ALTURA_LINHA = 15f;
    private static final int MAX_LINHAS = 6;
    /** Prefixo do texto da coluna de resultado → cor da fonte. */
    private static final Map<String, String> CORES_RESULTADO = new LinkedHashMap<>(Map.of(
            "Aceita", "1E7B34", "Rejeitada", "B42318", "Não conferida", "B54708"));

    private final SXSSFWorkbook wb = new SXSSFWorkbook(200);
    private final CellStyle cabecalho;
    private final CellStyle titulo;
    private final CellStyle subtitulo;
    private final CellStyle negrito;
    private final CellStyle textoQuebra;
    private final Map<String, String> coresStatus = new HashMap<>();
    /** Estilos das células do corpo, criados sob demanda (o Excel limita a quantidade de estilos por arquivo). */
    private final Map<String, CellStyle> estilos = new HashMap<>();

    public Planilha() {
        Font fCab = wb.createFont();
        fCab.setBold(true);
        fCab.setColor(IndexedColors.WHITE.getIndex());
        XSSFCellStyle cab = (XSSFCellStyle) wb.createCellStyle();
        cab.setFont(fCab);
        cab.setFillForegroundColor(cor(AZUL));
        cab.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        cab.setVerticalAlignment(VerticalAlignment.CENTER);
        cab.setWrapText(true);
        bordas(cab);
        cabecalho = cab;

        XSSFFont fTit = (XSSFFont) wb.createFont();
        fTit.setBold(true);
        fTit.setFontHeightInPoints((short) 15);
        fTit.setColor(cor(AZUL));
        titulo = wb.createCellStyle();
        titulo.setFont(fTit);

        XSSFFont fSub = (XSSFFont) wb.createFont();
        fSub.setBold(true);
        fSub.setFontHeightInPoints((short) 12);
        fSub.setColor(cor(AZUL));
        subtitulo = wb.createCellStyle();
        subtitulo.setFont(fSub);

        Font fNeg = wb.createFont();
        fNeg.setBold(true);
        negrito = wb.createCellStyle();
        negrito.setFont(fNeg);
        negrito.setVerticalAlignment(VerticalAlignment.TOP);

        textoQuebra = wb.createCellStyle();
        textoQuebra.setWrapText(true);
        textoQuebra.setVerticalAlignment(VerticalAlignment.TOP);
    }

    /** Cor de fundo (RGB hex) usada para uma palavra de status. */
    public void corStatus(String status, String rgbHex) {
        coresStatus.put(status, rgbHex);
    }

    private static XSSFColor cor(String h) {
        String s = h.replace("#", "");
        return new XSSFColor(new byte[] { (byte) Integer.parseInt(s.substring(0, 2), 16),
                (byte) Integer.parseInt(s.substring(2, 4), 16), (byte) Integer.parseInt(s.substring(4, 6), 16) }, null);
    }

    private static void bordas(XSSFCellStyle s) {
        for (var lado : List.<java.util.function.Consumer<BorderStyle>>of(s::setBorderTop, s::setBorderBottom,
                s::setBorderLeft, s::setBorderRight)) {
            lado.accept(BorderStyle.THIN);
        }
        XSSFColor c = cor(BORDA);
        s.setTopBorderColor(c);
        s.setBottomBorderColor(c);
        s.setLeftBorderColor(c);
        s.setRightBorderColor(c);
    }

    /**
     * Estilo de uma célula do corpo: tipo da coluna, linha alternada, cor de status (fundo) e cor do resultado
     * (fonte); {@code negritoLinha} para linhas de total.
     */
    private CellStyle estilo(Tipo tipo, boolean zebra, String corFundo, String corFonte, boolean negritoLinha) {
        String chave = tipo + "|" + zebra + "|" + corFundo + "|" + corFonte + "|" + negritoLinha;
        return estilos.computeIfAbsent(chave, k -> {
            XSSFCellStyle s = (XSSFCellStyle) wb.createCellStyle();
            bordas(s);
            s.setVerticalAlignment(VerticalAlignment.TOP);
            String fundo = corFundo != null ? corFundo : negritoLinha ? FUNDO_TOTAL : zebra ? ZEBRA : null;
            if (fundo != null) {
                s.setFillForegroundColor(cor(fundo));
                s.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            }
            switch (tipo) {
                case MOEDA -> s.setDataFormat(wb.createDataFormat().getFormat("#,##0.00"));
                case NUMERO -> s.setDataFormat(wb.createDataFormat().getFormat("#,##0.####"));
                case PERCENTUAL -> {
                    s.setDataFormat(wb.createDataFormat().getFormat("0.00##"));
                    s.setAlignment(HorizontalAlignment.RIGHT);
                }
                case PROPORCAO -> s.setDataFormat(wb.createDataFormat().getFormat("0.0%"));
                case TEXTO_LONGO, RESULTADO -> s.setWrapText(true);
                default -> {
                }
            }
            if (corFundo != null || corFonte != null || negritoLinha) {
                XSSFFont f = (XSSFFont) wb.createFont();
                f.setBold(corFundo != null || negritoLinha);
                if (corFonte != null) {
                    f.setColor(cor(corFonte));
                }
                s.setFont(f);
            }
            return s;
        });
    }

    /**
     * Acrescenta ao resumo de um lote as seções "Arquivos lidos" (nome → o que foi encontrado)
     * e, se houver, "Avisos".
     */
    public static void secoesArquivosEAvisos(List<String[]> resumo, Map<String, String> arquivos, List<String> avisos) {
        resumo.add(new String[] { "" });
        resumo.add(new String[] { "Arquivos lidos" });
        arquivos.forEach((k, v) -> resumo.add(new String[] { k, v }));
        if (!avisos.isEmpty()) {
            resumo.add(new String[] { "" });
            resumo.add(new String[] { "Avisos" });
            avisos.forEach(a -> resumo.add(new String[] { "", a }));
        }
    }

    /** Aba de resumo em formato chave/valor; um par com um só elemento vira subtítulo. */
    public Sheet abaResumo(String nome, String tituloTexto, List<String[]> pares) {
        Resumo r = novoResumo(nome, tituloTexto);
        r.pares(pares);
        return r.aba();
    }

    public Resumo novoResumo(String nome, String tituloTexto) {
        return new Resumo(wb.createSheet(nome), tituloTexto);
    }

    /**
     * Aba de resumo montada de cima para baixo: pares chave/valor, subtítulos e pequenas tabelas (até 5 colunas).
     * A coluna A traz a chave; o valor ocupa B a E (mescladas), onde cabem as tabelas.
     */
    public final class Resumo {

        private static final int[] LARGURAS = { 38, 13, 11, 18, 58 };
        private final SXSSFSheet sh;
        private int linha = 2;

        private Resumo(SXSSFSheet sh, String tituloTexto) {
            this.sh = sh;
            for (int i = 0; i < LARGURAS.length; i++) {
                sh.setColumnWidth(i, LARGURAS[i] * 256);
            }
            Cell c0 = sh.createRow(0).createCell(0);
            c0.setCellValue(tituloTexto);
            c0.setCellStyle(titulo);
            sh.setDisplayGridlines(false);
        }

        public Sheet aba() {
            return sh;
        }

        /** Mesmo formato de {@link Planilha#abaResumo}: {""} = linha em branco, {"x"} = subtítulo, {"a", "b"} = par. */
        public Resumo pares(List<String[]> pares) {
            for (String[] p : pares) {
                if (p.length == 1) {
                    if (p[0].isEmpty()) {
                        vazio();
                    } else {
                        subtitulo(p[0]);
                    }
                } else {
                    par(p[0], p[1]);
                }
            }
            return this;
        }

        public Resumo vazio() {
            linha++;
            return this;
        }

        public Resumo subtitulo(String texto) {
            Cell c = sh.createRow(linha++).createCell(0);
            c.setCellValue(texto);
            c.setCellStyle(subtitulo);
            return this;
        }

        public Resumo par(String chave, String valor) {
            Row r = sh.createRow(linha);
            Cell a = r.createCell(0);
            a.setCellValue(chave == null ? "" : chave);
            a.setCellStyle(negrito);
            Cell b = r.createCell(1);
            String v = valor == null ? "" : valor;
            b.setCellValue(v);
            b.setCellStyle(textoQuebra);
            sh.addMergedRegion(new CellRangeAddress(linha, linha, 1, LARGURAS.length - 1));
            int largura = 0;
            for (int i = 1; i < LARGURAS.length; i++) {
                largura += LARGURAS[i];
            }
            r.setHeightInPoints(Math.max(linhasDeTexto(v, largura), linhasDeTexto(chave, LARGURAS[0])) * ALTURA_LINHA);
            linha++;
            return this;
        }

        /**
         * Tabela no corpo do resumo. A coluna 0 é colorida pelo status quando o texto é um status conhecido;
         * {@code comTotal} deixa a última linha em negrito.
         */
        public Resumo tabela(List<String> titulos, List<Tipo> tipos, List<Object[]> linhas, boolean comTotal) {
            Row cab = sh.createRow(linha++);
            cab.setHeightInPoints(20);
            for (int i = 0; i < titulos.size(); i++) {
                Cell c = cab.createCell(i);
                c.setCellValue(titulos.get(i));
                c.setCellStyle(cabecalho);
            }
            for (int n = 0; n < linhas.size(); n++) {
                Object[] l = linhas.get(n);
                boolean total = comTotal && n == linhas.size() - 1;
                Row row = sh.createRow(linha++);
                int altura = 1;
                for (int i = 0; i < titulos.size() && i < l.length; i++) {
                    String corFundo = i == 0 && l[0] != null ? coresStatus.get(String.valueOf(l[0])) : null;
                    escrever(row.createCell(i), l[i], tipos.get(i), estilo(tipos.get(i), false, corFundo, null, total));
                    if (tipos.get(i) == Tipo.TEXTO_LONGO && l[i] != null) {
                        altura = Math.max(altura, linhasDeTexto(String.valueOf(l[i]), LARGURAS[i]));
                    }
                }
                row.setHeightInPoints(altura * ALTURA_LINHA);
            }
            return this;
        }
    }

    /**
     * Aba tabular. {@code colunaStatus} indica a coluna (índice) colorida pelo
     * status, ou -1.
     */
    public void abaTabela(String nome, List<Coluna> colunas, List<Object[]> linhas, int colunaStatus) {
        abaTabela(nome, colunas, linhas, colunaStatus, colunaStatus >= 0 ? colunaStatus + 1 : 0);
    }

    /**
     * Aba tabular com o número de colunas congeladas à esquerda informado (as que ficam visíveis ao rolar para o lado),
     * independente da posição da coluna de status.
     */
    public void abaTabela(String nome, List<Coluna> colunas, List<Object[]> linhas, int colunaStatus, int colunasFixas) {
        SXSSFSheet sh = wb.createSheet(nome);
        Row cab = sh.createRow(0);
        cab.setHeightInPoints(32);
        for (int i = 0; i < colunas.size(); i++) {
            Cell c = cab.createCell(i);
            c.setCellValue(colunas.get(i).titulo());
            c.setCellStyle(cabecalho);
            sh.setColumnWidth(i, Math.min(255, colunas.get(i).largura()) * 256);
        }
        int r = 1;
        for (Object[] linha : linhas) {
            boolean zebra = r % 2 == 0;
            boolean total = linha.length > 0 && linha[0] instanceof String s0 && PREFIXOS_TOTAL.stream().anyMatch(s0::startsWith);
            Row row = sh.createRow(r++);
            int altura = 1;
            for (int i = 0; i < colunas.size() && i < linha.length; i++) {
                Coluna col = colunas.get(i);
                Object v = linha[i];
                String texto = v == null ? null : String.valueOf(v);
                String corFundo = i == colunaStatus && texto != null ? coresStatus.get(texto) : null;
                String corFonte = col.tipo() == Tipo.RESULTADO && texto != null ? corResultado(texto) : null;
                escrever(row.createCell(i), v, col.tipo(), estilo(col.tipo(), zebra, corFundo, corFonte, total));
                if ((col.tipo() == Tipo.TEXTO_LONGO || col.tipo() == Tipo.RESULTADO) && texto != null) {
                    altura = Math.max(altura, linhasDeTexto(texto, col.largura()));
                }
            }
            if (altura > 1) {
                row.setHeightInPoints(altura * ALTURA_LINHA);
            }
        }
        sh.createFreezePane(Math.max(0, colunasFixas), 1);
        if (!colunas.isEmpty()) {
            sh.setAutoFilter(new CellRangeAddress(0, Math.max(r - 1, 1), 0, colunas.size() - 1));
        }
        // impressão: paisagem, com o cabeçalho repetido em todas as páginas
        sh.getPrintSetup().setLandscape(true);
        sh.getPrintSetup().setPaperSize(PrintSetup.A4_PAPERSIZE);
        sh.setRepeatingRows(CellRangeAddress.valueOf("1:1"));
    }

    private static String corResultado(String texto) {
        return CORES_RESULTADO.entrySet().stream().filter(e -> texto.startsWith(e.getKey())).map(Map.Entry::getValue)
                .findFirst().orElse(null);
    }

    /** Linhas que o texto ocupa numa coluna de {@code largura} caracteres (limitado a {@link #MAX_LINHAS}). */
    static int linhasDeTexto(String texto, int largura) {
        if (texto == null || texto.isEmpty()) {
            return 1;
        }
        int linhas = 0;
        for (String parte : texto.split("\n", -1)) {
            linhas += Math.max(1, (int) Math.ceil(parte.length() / (double) Math.max(largura - 1, 1)));
            if (linhas >= MAX_LINHAS) {
                return MAX_LINHAS;
            }
        }
        return linhas;
    }

    /** Grava o valor na célula: números (inclusive texto numérico em coluna numérica) viram número; o resto, texto. */
    private static void escrever(Cell c, Object v, Tipo t, CellStyle s) {
        c.setCellStyle(s);
        if (v == null) {
            return;
        }
        boolean numerica = t == Tipo.MOEDA || t == Tipo.NUMERO || t == Tipo.PERCENTUAL || t == Tipo.PROPORCAO;
        if (v instanceof BigDecimal b) {
            c.setCellValue(b.doubleValue());
        } else if (v instanceof Number n) {
            c.setCellValue(n.doubleValue());
        } else {
            String texto = String.valueOf(v);
            if (numerica) {
                try {
                    c.setCellValue(new BigDecimal(texto).doubleValue());
                    return;
                } catch (NumberFormatException e) {
                    // cai para texto
                }
            }
            c.setCellValue(texto.length() > 32000 ? texto.substring(0, 32000) : texto);
        }
    }

    public byte[] bytes() {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void close() {
        try {
            wb.close();
        } catch (IOException e) {
            // ignora
        }
    }
}
