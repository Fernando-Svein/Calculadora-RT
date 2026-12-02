package br.com.escritorio.hubfiscal.classificacao;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import br.com.escritorio.hubfiscal.config.ErroHandler.ErroNegocio;
import br.com.escritorio.hubfiscal.importacao.DocumentoFiscal;
import br.com.escritorio.hubfiscal.importacao.ImportacaoService.Importacao;
import br.com.escritorio.hubfiscal.importacao.ItemFiscal;
import br.com.escritorio.hubfiscal.importacao.SpedParser.ResultadoSped;

class FiltroSaidasTest {

    private static final String MATRIZ = "11222333000181";
    private static final String FILIAL = "11222333000262";
    private static final String FORNECEDOR = "99888777000100";

    private static DocumentoFiscal nota(String arquivo, String emitente, Integer tpNF, String codigo, String cfop) {
        DocumentoFiscal d = new DocumentoFiscal();
        d.arquivo = arquivo;
        d.origem = "NF-e";
        d.numero = arquivo;
        d.modelo = 55;
        d.emitenteCnpj = emitente;
        d.tipoNota = tpNF;
        ItemFiscal it = new ItemFiscal();
        it.registro = "det";
        it.origem = "NF-e";
        it.donoCnpj = emitente;
        it.codigo = codigo;
        it.ncm = "10063021";
        it.cfop = cfop;
        d.itens.add(it);
        return d;
    }

    private static ItemFiscal sped(String registro, String codigo, String cfop) {
        ItemFiscal it = ItemFiscal.semGrupos();
        it.registro = registro;
        it.origem = "EFD ICMS/IPI";
        it.donoCnpj = MATRIZ;
        it.codigo = codigo;
        it.cfop = cfop;
        return it;
    }

    private static Importacao lote() {
        Importacao imp = new Importacao();
        imp.documentos.add(nota("venda-matriz", MATRIZ, 1, "P1", "5102"));
        imp.documentos.add(nota("venda-filial", FILIAL, 1, "P1", "5102"));
        imp.documentos.add(nota("entrada-propria", MATRIZ, 0, "P9", "1202"));
        imp.documentos.add(nota("compra-fornecedor", FORNECEDOR, 1, "F1", "5102"));
        return imp;
    }

    private static Map<String, Agregado> agregar(Importacao imp) {
        return Agregado.agregar(imp);
    }

    @Test
    void comEmpresaFicamSoAsSaidasDaMatrizEDasFiliais() {
        Importacao r = FiltroSaidas.aplicar(lote(), "11.222.333/0001-81");
        assertEquals(List.of("venda-matriz", "venda-filial"), r.documentos.stream().map(d -> d.arquivo).toList());
        Map<String, Agregado> ag = agregar(r);
        assertEquals(2, ag.size(), "cada filial com o próprio cadastro");
        assertTrue(ag.containsKey(MATRIZ + "|P1"));
        assertTrue(ag.containsKey(FILIAL + "|P1"));
        assertTrue(r.arquivos.get("compra-fornecedor").contains("nota de entrada"));
        assertTrue(r.arquivos.get("entrada-propria").contains("tpNF = 0"));
    }

    @Test
    void escolherAFilialTambemTrazAMatriz() {
        Importacao r = FiltroSaidas.aplicar(lote(), FILIAL);
        assertEquals(2, r.documentos.size());
    }

    @Test
    void semEmpresaSoSaiATpNfZeroEAvisa() {
        Importacao r = FiltroSaidas.aplicar(lote(), null);
        assertEquals(List.of("venda-matriz", "venda-filial", "compra-fornecedor"),
                r.documentos.stream().map(d -> d.arquivo).toList());
        assertTrue(r.avisos.stream().anyMatch(a -> a.startsWith("Nenhuma empresa escolhida")));
    }

    @Test
    void spedSemMovimentosDeEntradaNemCadastroSoDeEntrada() {
        Importacao imp = new Importacao();
        List<ItemFiscal> cadastro = List.of(sped("0200", "P1", null), sped("0200", "INS", null),
                sped("0200", "SEMMOV", null), sped("0200", "XML", null));
        List<ItemFiscal> movimentos = List.of(sped("C170", "P1", "5102"), sped("C170", "P1", "1102"),
                sped("C170", "INS", "1556"), sped("C170", "XML", "1102"));
        imp.speds.add(new ResultadoSped("EFD ICMS/IPI", "Matriz", MATRIZ, "2026-01-01", "2026-01-31", cadastro,
                movimentos, "SP", 3550308, null, List.of()));
        imp.speds.add(new ResultadoSped("EFD ICMS/IPI", "Outra", FORNECEDOR, "2026-01-01", "2026-01-31", List.of(),
                List.of(), "SP", 3550308, null, List.of()));
        imp.documentos.add(nota("venda-xml", MATRIZ, 1, "XML", "5102"));

        Importacao r = FiltroSaidas.aplicar(imp, MATRIZ);
        assertEquals(1, r.speds.size(), "SPED de outra empresa fica de fora");
        ResultadoSped s = r.speds.get(0);
        assertEquals(List.of("P1"), s.movimentos().stream().map(i -> i.codigo).toList());
        assertEquals(List.of("P1", "SEMMOV", "XML"), s.cadastro().stream().map(i -> i.codigo).toList(),
                "sai só o item que aparece apenas em entradas (INS); o vendido por XML fica");
        Agregado p1 = agregar(r).get(MATRIZ + "|P1");
        assertTrue(p1.cfopsEntrada.isEmpty());
    }

    @Test
    void empresaSemNenhumaNotaNoLoteAvisaEmVezDeVoltarVazio() {
        ErroNegocio e = assertThrows(ErroNegocio.class, () -> FiltroSaidas.aplicar(lote(), "11444777000161"));
        assertTrue(e.getMessage().contains("11.444.777/0001-61"), e.getMessage());
    }

    @Test
    void notaCanceladaNaoEntraNoCadastroClassificado() {
        Importacao imp = new Importacao();
        imp.documentos.add(nota("valida", MATRIZ, 1, "P1", "5102"));
        DocumentoFiscal cancelada = nota("cancelada", MATRIZ, 1, "P1", "5102");
        cancelada.situacao = "Nota cancelada (evento)";
        imp.documentos.add(cancelada);
        DocumentoFiscal soCancelada = nota("so-cancelada", MATRIZ, 1, "P2", "5102");
        soCancelada.situacao = "Nota cancelada (evento)";
        imp.documentos.add(soCancelada);
        Map<String, Agregado> ag = agregar(FiltroSaidas.aplicar(imp, MATRIZ));
        assertEquals(1, ag.get(MATRIZ + "|P1").ocorrencias, "a nota cancelada não conta");
        assertTrue(!ag.containsKey(MATRIZ + "|P2"), "produto só de nota cancelada não é classificado");
    }

    @Test
    void raiz() {
        assertEquals("11222333", FiltroSaidas.raiz("11.222.333/0002-62"));
        assertEquals("12345678901", FiltroSaidas.raiz("123.456.789-01"));
        assertEquals(null, FiltroSaidas.raiz(""));
    }
}
