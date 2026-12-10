package br.com.escritorio.hubfiscal.projecao;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

import br.com.escritorio.hubfiscal.projecao.ResultadoProjecao.Cenario;
import br.com.escritorio.hubfiscal.projecao.ResultadoProjecao.Mes;
import br.com.escritorio.hubfiscal.projecao.ResultadoProjecao.PorEstabelecimento;
import br.com.escritorio.hubfiscal.relatorio.EstudoPdf;

/** Matriz e filial: o PDF e a planilha mostram cada estabelecimento e o consolidado da empresa. */
class RelatoriosPorEstabelecimentoTest {

    private static Mes mes(String m, int vendas) {
        Mes x = new Mes();
        x.mes = m;
        x.baseVendas = BigDecimal.valueOf(vendas);
        x.debitoCbs = BigDecimal.valueOf(vendas).multiply(new BigDecimal("0.088"));
        x.cbsRecolher = x.debitoCbs;
        x.cargaCenario = x.debitoCbs;
        return x;
    }

    private static PorEstabelecimento estab(String cnpj, String uf, int municipio, String nome, int vendas) {
        PorEstabelecimento e = new PorEstabelecimento();
        e.cnpj = cnpj;
        e.matriz = cnpj.startsWith("0001", 8);
        e.uf = uf;
        e.municipio = municipio;
        e.nomeMunicipio = nome;
        e.meses.add(mes("2027-01", vendas));
        e.total = mes("Total", vendas);
        return e;
    }

    private static ResultadoProjecao resultado() {
        ResultadoProjecao r = new ResultadoProjecao();
        r.empresa.put("cnpj", "11222333000181");
        r.empresa.put("nome", "Empresa Teste");
        Cenario c = new Cenario();
        c.id = "c1";
        c.rotulo = "CBS 8,8%";
        c.ano = 2027;
        c.substituiPisCofins = true;
        c.meses.add(mes("2027-01", 1500));
        c.total = mes("Total", 1500);
        c.estabelecimentos.add(estab("11222333000181", "AA", 1, "Cidade Um", 1000));
        c.estabelecimentos.add(estab("11222333000262", "BB", 2, null, 500));
        r.cenarios.add(c);
        return r;
    }

    @Test
    void pdfTemPaginaPorEstabelecimentoComConsolidado() throws Exception {
        byte[] pdf = EstudoPdf.gerar(resultado(), "c1", null, null);
        String texto;
        try (PDDocument d = Loader.loadPDF(pdf)) {
            texto = new PDFTextStripper().getText(d);
        }
        assertTrue(texto.contains("Resultado por estabelecimento e consolidado"), texto);
        assertTrue(texto.contains("Matriz 11.222.333/0001-81 (Cidade Um/AA)"), texto);
        assertTrue(texto.contains("Filial 11.222.333/0002-62 (BB, município 2)"), texto);
        assertTrue(texto.contains("Consolidado (empresa)"), texto);
    }

    @Test
    void semNotasDeCompraOPdfMostraCreditoNaoEstimadoEOEstornoSeparado() throws Exception {
        ResultadoProjecao r = resultado();
        Cenario c = r.cenarios.get(0);
        c.semNotasDeCompra = true;
        c.total.devolucaoCompraCbs = new BigDecimal("47.29");
        String texto;
        try (PDDocument d = Loader.loadPDF(EstudoPdf.gerar(r, "c1", null, null))) {
            texto = new PDFTextStripper().getText(d);
        }
        assertTrue(texto.contains("não estimado"), texto);
        assertTrue(texto.contains("Estorno: devoluções de compra"), texto);
        assertTrue(ProjecaoExcel.gerar(r).length > 0);
    }

    @Test
    void pdfMostraVendasPorClassificacaoEBeneficiosAConfirmar() throws Exception {
        ResultadoProjecao r = resultado();
        Cenario c = r.cenarios.get(0);
        c.atividadeEmpresa = "Produtos para saúde / médico-hospitalares";
        c.classificacoesVendas.add(new ResultadoProjecao.ClassificacaoVendas("200030", "Dispositivos médicos", "Redução 60%",
                ProjecaoService.ORIGEM_SUGESTAO, 3, new BigDecimal("1000")));
        c.classificacoesVendas.add(new ResultadoProjecao.ClassificacaoVendas("000001", "Integral", "Alíquota cheia",
                ProjecaoService.ORIGEM_NOTA, 2, new BigDecimal("500")));
        c.beneficiosNaoAplicados.add(new ResultadoProjecao.BeneficioNaoAplicado("90189099", "200004", "Alíquota zero",
                "alíquota zero: só entra com a confirmação do contador", "200030", new BigDecimal("51.50")));
        String texto;
        try (PDDocument d = Loader.loadPDF(EstudoPdf.gerar(r, "c1", null, null))) {
            texto = new PDFTextStripper().getText(d);
        }
        assertTrue(texto.contains("Vendas por classificação aplicada"), texto);
        assertTrue(texto.contains("Redução 60%"), texto);
        assertTrue(texto.contains("Alíquota zero: confirmar"), texto);
        assertTrue(ProjecaoExcel.gerar(r).length > 0);
    }

    @Test
    void pdfSeparaVendasDeMercadoriasEServicos() throws Exception {
        ResultadoProjecao r = resultado();
        Cenario c = r.cenarios.get(0);
        String vendas = ClassificadorOperacao.Tipo.VENDA.rotulo();
        c.porCategoria.add(new ResultadoProjecao.Linha(vendas, ClassificadorOperacao.Categoria.MERCADORIA.rotulo(), 3,
                new BigDecimal("1000.00"), new BigDecimal("104.00"), new BigDecimal("1.00")));
        c.porCategoria.add(new ResultadoProjecao.Linha(vendas, ClassificadorOperacao.Categoria.SERVICO.rotulo(), 2,
                new BigDecimal("3000.00"), new BigDecimal("124.80"), new BigDecimal("1.20")));
        c.porCategoria.add(new ResultadoProjecao.Linha(ClassificadorOperacao.Tipo.DEVOLUCAO_VENDA.rotulo(), "", 1,
                new BigDecimal("100.00"), new BigDecimal("10.40"), new BigDecimal("0.10")));
        String texto;
        try (PDDocument d = Loader.loadPDF(EstudoPdf.gerar(r, "c1", null, null))) {
            texto = new PDFTextStripper().getText(d);
        }
        assertTrue(texto.contains("Vendas: mercadorias e serviços"), texto);
        assertTrue(texto.contains("75,0% das vendas"), texto);
        assertTrue(texto.contains("218,40"), "total da CBS = vendas − devoluções: " + texto);

        // sem serviço, a página não aparece
        c.porCategoria.remove(1);
        try (PDDocument d = Loader.loadPDF(EstudoPdf.gerar(r, "c1", null, null))) {
            texto = new PDFTextStripper().getText(d);
        }
        assertTrue(!texto.contains("Vendas: mercadorias e serviços"), texto);
    }

    @Test
    void planilhaGeraComEstabelecimentos() {
        byte[] xlsx = ProjecaoExcel.gerar(resultado());
        assertTrue(xlsx.length > 0);
    }
}
