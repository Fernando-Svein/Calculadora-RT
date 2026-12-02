package br.com.escritorio.hubfiscal.classificacao;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

class ClassificacaoExcelTest {

    private static LinhaClassificacao linha(String codigo, StatusClassificacao s, String valor, String oficialAtual) {
        LinhaClassificacao l = new LinhaClassificacao();
        l.codigo = codigo;
        l.descricao = "Item " + codigo;
        l.donoCnpj = "12345678000199";
        l.donoNome = "EMPRESA TESTE LTDA";
        l.nomenclatura = "10063021";
        l.valorTotal = new BigDecimal(valor);
        l.oficialAtual = oficialAtual;
        l.oficialSugerido = "Aceita";
        l.revisar = s == StatusClassificacao.CONFERIDO ? null : "Revisar o item " + codigo;
        return l.definirStatus(s);
    }

    private static XSSFWorkbook gerar() throws IOException {
        ResultadoClassificacao r = new ResultadoClassificacao();
        r.dataReferencia = "2026-03-10";
        r.geradoEm = "10/03/2026 10:00";
        r.conferenciaOficial = "4 combinação(ões) conferidas: 3 aceita(s), 1 rejeitada(s), 0 não conferida(s).";
        r.linhas = new ArrayList<>(List.of(
                linha("A", StatusClassificacao.CONFERIDO, "500.00", "Aceita"),
                linha("B", StatusClassificacao.REVISAR, "900.00", "Aceita"),
                linha("C", StatusClassificacao.DIVERGENTE, "100.00", "Rejeitada: REG-011 – NCM não vinculada"),
                linha("D", StatusClassificacao.DIVERGENTE, "300.00", "Rejeitada: REG-005 – não encontrada")));
        r.totalItens = r.linhas.size();
        r.contagemStatus.putAll(StatusClassificacao.contagemZerada());
        r.linhas.forEach(l -> r.contagemStatus.merge(l.status.name(), 1, Integer::sum));
        return new XSSFWorkbook(new ByteArrayInputStream(ClassificacaoExcel.gerar(r)));
    }

    private static String texto(Sheet sh, int linha, int coluna) {
        Row r = sh.getRow(linha);
        return r == null || r.getCell(coluna) == null ? "" : r.getCell(coluna).toString();
    }

    @Test
    void abasNaOrdemDeTrabalho() throws IOException {
        try (XSSFWorkbook wb = gerar()) {
            assertEquals("Resumo", wb.getSheetName(0));
            assertEquals("Pendências", wb.getSheetName(1));
            assertEquals("Classificação", wb.getSheetName(2));
            assertEquals("Alternativas por item", wb.getSheetName(3));
        }
    }

    @Test
    void pendenciasSoComOQueExigeAcaoEDivergentesPorValor() throws IOException {
        try (XSSFWorkbook wb = gerar()) {
            Sheet p = wb.getSheet("Pendências");
            assertEquals(3, p.getLastRowNum(), "cabeçalho + 3 pendências (o conferido fica de fora)");
            assertEquals("D", texto(p, 1, 1), "divergente de maior valor primeiro");
            assertEquals("C", texto(p, 2, 1));
            assertEquals("B", texto(p, 3, 1), "revisar depois dos divergentes");
        }
    }

    /** Ordem pedida pelo escritório, igual nas abas Pendências e Classificação; as demais colunas vêm depois. */
    private static final List<String> ORDEM = List.of("Empresa", "Código do item", "Descrição do item", "NCM/NBS",
            "CST nas notas", "cClassTrib nas notas", "cClassTrib sugerido", "Alternativas do anexo",
            "Calculadora oficial (cClassTrib das notas)", "Valor total", "Status", "O que revisar",
            "Calculadora oficial (cClassTrib sugerido)");

    @Test
    void colunasNaOrdemDoEscritorio() throws IOException {
        try (XSSFWorkbook wb = gerar()) {
            for (String aba : List.of("Pendências", "Classificação")) {
                Sheet sh = wb.getSheet(aba);
                for (int i = 0; i < ORDEM.size(); i++) {
                    assertEquals(ORDEM.get(i), texto(sh, 0, i), aba + ", coluna " + (i + 1));
                }
                // empresa, código e descrição continuam visíveis ao rolar para o lado
                assertEquals(3, sh.getPaneInformation().getVerticalSplitLeftColumn(), aba + ": colunas congeladas");
                assertEquals(1, sh.getPaneInformation().getHorizontalSplitTopRow(), aba + ": cabeçalho congelado");
            }
            assertEquals(13, wb.getSheet("Pendências").getRow(0).getLastCellNum());
            assertEquals(28, wb.getSheet("Classificação").getRow(0).getLastCellNum(), "nenhuma coluna perdida");
        }
    }

    @Test
    void empresaChamadaTotalNaoViraLinhaDeTotal() throws IOException {
        ResultadoClassificacao r = new ResultadoClassificacao();
        r.dataReferencia = "2026-03-10";
        r.geradoEm = "10/03/2026 10:00";
        LinhaClassificacao l = linha("A", StatusClassificacao.REVISAR, "10.00", "Aceita");
        l.donoNome = "TOTAL DISTRIBUIDORA LTDA";
        r.linhas = new ArrayList<>(List.of(l));
        r.totalItens = 1;
        r.contagemStatus.putAll(StatusClassificacao.contagemZerada());
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(ClassificacaoExcel.gerar(r)))) {
            XSSFCell nome = wb.getSheet("Classificação").getRow(1).getCell(0);
            assertEquals("TOTAL DISTRIBUIDORA LTDA", nome.getStringCellValue());
            assertFalse(nome.getCellStyle().getFont().getBold(), "linha comum, não em negrito como total");
        }
    }

    @Test
    void resumoComPainelPorStatus() throws IOException {
        try (XSSFWorkbook wb = gerar()) {
            Sheet r = wb.getSheet("Resumo");
            int cab = -1;
            for (int i = 0; i <= r.getLastRowNum(); i++) {
                if ("Status".equals(texto(r, i, 0)) && "Itens".equals(texto(r, i, 1))) {
                    cab = i;
                }
            }
            assertTrue(cab > 0, "tabela de status no resumo");
            assertEquals("Divergente", texto(r, cab + 1, 0));
            assertEquals(2.0, r.getRow(cab + 1).getCell(1).getNumericCellValue());
            assertEquals(0.5, r.getRow(cab + 1).getCell(2).getNumericCellValue(), 1e-9, "50% dos itens");
            assertEquals(400.0, r.getRow(cab + 1).getCell(3).getNumericCellValue(), "valor dos divergentes");
            assertEquals("Total", texto(r, cab + 7, 0));
            assertTrue(texto(r, cab + 7, 4).startsWith("3 item(ns)"), "pendências no total");
            boolean conferencia = false;
            for (int i = 0; i <= r.getLastRowNum(); i++) {
                conferencia |= "Conferência na calculadora oficial".equals(texto(r, i, 0));
            }
            assertTrue(conferencia);
        }
    }

    @Test
    void classificacaoFormatadaParaLeitura() throws IOException {
        try (XSSFWorkbook wb = gerar()) {
            Sheet c = wb.getSheet("Classificação");
            assertEquals("Status", texto(c, 0, 10));
            assertEquals("O que revisar", texto(c, 0, 11));
            assertEquals("CNPJ", texto(c, 0, 13));
            assertEquals("12.345.678/0001-99", texto(c, 1, 13), "CNPJ formatado");
            XSSFCell revisar = (XSSFCell) c.getRow(2).getCell(11);
            assertTrue(revisar.getCellStyle().getWrapText(), "texto longo quebra na célula");
            int colOficial = 8;
            assertEquals("Calculadora oficial (cClassTrib das notas)", texto(c, 0, colOficial));
            XSSFCell rejeitada = null;
            XSSFCell aceita = null;
            for (int i = 1; i <= c.getLastRowNum(); i++) {
                XSSFCell x = (XSSFCell) c.getRow(i).getCell(colOficial);
                if (x.getStringCellValue().startsWith("Rejeitada")) {
                    rejeitada = x;
                } else if ("Aceita".equals(x.getStringCellValue())) {
                    aceita = x;
                }
            }
            assertEquals("FFB42318", rejeitada.getCellStyle().getFont().getXSSFColor().getARGBHex(), "rejeitada em vermelho");
            assertEquals("FF1E7B34", aceita.getCellStyle().getFont().getXSSFColor().getARGBHex(), "aceita em verde");
            assertEquals(CellType.NUMERIC, c.getRow(1).getCell(9).getCellType(), "valor como número");
            assertFalse(c.getPrintSetup().getLandscape() == false, "impressão em paisagem");
        }
    }
}
