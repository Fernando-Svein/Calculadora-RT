package br.com.escritorio.hubfiscal.classificacao;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import br.com.escritorio.hubfiscal.classificacao.LinhaClassificacao.Operacao;
import br.com.escritorio.hubfiscal.classificacao.ParametrizacaoExcel.Situacao;

/** Situação de cada linha da planilha do ERP (casos do lote real de produtos hospitalares). */
class ParametrizacaoExcelTest {

    private static LinhaClassificacao item(String codigo, StatusClassificacao s, Map<String, String> oficial, Operacao... ops) {
        LinhaClassificacao l = new LinhaClassificacao();
        l.codigo = codigo;
        l.descricao = "Produto " + codigo;
        l.donoCnpj = "12345678000199";
        l.donoNome = "EMPRESA";
        l.nomenclatura = "90183929";
        l.cstSugerido = "200";
        l.cClassTribSugerido = "200030";
        l.oficialSugerido = "Aceita";
        l.revisar = s == StatusClassificacao.REVISAR ? "O NCM consta em mais de um anexo." : null;
        l.oficialPorPar.putAll(oficial);
        l.operacoes.addAll(List.of(ops));
        return l.definirStatus(s);
    }

    private static Operacao op(String cfop, String cst, String cct) {
        return new Operacao(cfop, cst, cct, 2, new BigDecimal("100.00"));
    }

    private static ResultadoClassificacao resultado() {
        ResultadoClassificacao r = new ResultadoClassificacao();
        r.dataReferencia = "2026-10-15";
        r.geradoEm = "15/10/2026";
        r.descricoesClassTrib.put("200030", "Venda dos dispositivos médicos (Anexo IV)");
        r.linhas.add(item("A", StatusClassificacao.CONFERIDO, Map.of("200/200030", "Aceita", "410/410002", "Aceita"),
                op("5102", "200", "200030"), op("6152", "410", "410002")));
        r.linhas.add(item("B", StatusClassificacao.CONFERIDO, Map.of("200/200030", "Aceita"), op("5917", "200", "200030")));
        r.linhas.add(item("C", StatusClassificacao.DIVERGENTE, Map.of("200/200030", "Rejeitada: REG-011 – NCM não vinculada"),
                op("5102", "200", "200030")));
        r.linhas.add(item("D", StatusClassificacao.REVISAR, Map.of("200/200030", "Aceita"), op("6108", "200", "200030")));
        r.linhas.add(item("E", StatusClassificacao.SUGERIDO, Map.of(), op("5102", null, null)));
        return r;
    }

    @Test
    void situacaoDeCadaOperacao() {
        Map<String, Situacao> s = ParametrizacaoExcel.linhas(resultado()).stream()
                .collect(Collectors.toMap(x -> x.item().codigo + "/" + x.op().cfop(), ParametrizacaoExcel.Linha::situacao));
        assertEquals(Situacao.PRONTO, s.get("A/5102"), "venda aceita e conferida");
        assertEquals(Situacao.PRONTO, s.get("A/6152"), "transferência com 410002, como o CFOP indica");
        assertEquals(Situacao.CONFERIR, s.get("B/5917"), "remessa em consignação com 200030: o CFOP indica 410999");
        assertEquals(Situacao.CORRIGIR, s.get("C/5102"), "rejeitada pela Receita (REG-011)");
        assertEquals(Situacao.DECIDIR, s.get("D/6108"), "venda de item em revisão (dois anexos)");
        assertEquals(Situacao.DECIDIR, s.get("E/5102"), "nota sem classificação");
    }

    @Test
    void soAsLinhasProntasTrazemOQueParametrizar() throws IOException {
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(ParametrizacaoExcel.gerar(resultado())))) {
            assertEquals("Resumo", wb.getSheetName(0));
            Sheet sh = wb.getSheet("Parametrização ERP");
            List<String> ordem = List.of("Empresa", "CNPJ", "Descrição do item", "NCM/NBS", "Código do item", "CFOP",
                    "Operação", "Itens nas notas", "Valor nas notas", "CST nas notas", "CST a parametrizar",
                    "cClassTrib nas notas", "cClassTrib a parametrizar", "Descrição do cClassTrib", "O que fazer",
                    "Situação");
            Row cab = sh.getRow(0);
            assertEquals(ordem.size(), cab.getLastCellNum(), "colunas na ordem pedida pelo escritório");
            for (int i = 0; i < ordem.size(); i++) {
                assertEquals(ordem.get(i), cab.getCell(i).getStringCellValue());
            }
            int situacao = ordem.indexOf("Situação");
            int aParam = ordem.indexOf("cClassTrib a parametrizar");
            int oQueFazer = ordem.indexOf("O que fazer");
            assertEquals(6, sh.getLastRowNum(), "cabeçalho + 6 linhas (A tem duas operações)");
            for (int i = 1; i <= sh.getLastRowNum(); i++) {
                Row r = sh.getRow(i);
                boolean pronto = "Pronto".equals(r.getCell(situacao).getStringCellValue());
                String aParametrizar = r.getCell(aParam) == null ? "" : r.getCell(aParam).toString();
                assertEquals(pronto, !aParametrizar.isEmpty(), "linha " + i + ": só Pronto traz o cClassTrib a parametrizar");
            }
            assertEquals("Corrigir", sh.getRow(1).getCell(situacao).getStringCellValue(), "o que exige ação vem primeiro");
            assertTrue(sh.getRow(1).getCell(oQueFazer).getStringCellValue().contains("REG-011"));
        }
    }
}
