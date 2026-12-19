package br.com.escritorio.hubfiscal.projecao;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import br.com.escritorio.hubfiscal.cenario.CenarioCbsService;
import br.com.escritorio.hubfiscal.importacao.ContaContabil;
import br.com.escritorio.hubfiscal.importacao.LancamentoFiscal;
import br.com.escritorio.hubfiscal.projecao.ClassificadorOperacao.Categoria;
import br.com.escritorio.hubfiscal.projecao.ClassificadorOperacao.Natureza;
import br.com.escritorio.hubfiscal.projecao.ClassificadorOperacao.Tipo;

/** Regras da projeção que não dependem da calculadora: natureza pelo CFOP e rateio das despesas do balancete. */
class ProjecaoRegrasTest {

    private static Natureza nat(String cfop, boolean entrada, boolean doEmitente) {
        return ClassificadorOperacao.classificar(new LancamentoFiscal(null, YearMonth.of(2026, 1), entrada, cfop, doEmitente, 55,
                null, null, null, null, Map.of("vProd", BigDecimal.TEN), "C190", false, null));
    }

    @Test
    void naturezaPeloCfopDaEmpresa() {
        assertEquals(Tipo.VENDA, nat("5102", false, false).tipo());
        assertEquals(new Natureza(Tipo.VENDA, Categoria.ATIVO), nat("5551", false, false), "venda de ativo também tem IBS/CBS");
        assertEquals(Tipo.DEVOLUCAO_VENDA, nat("1202", true, false).tipo());
        assertEquals(new Natureza(Tipo.COMPRA, Categoria.USO_CONSUMO), nat("1556", true, false), "1.556 é compra");
        assertEquals(Tipo.DEVOLUCAO_COMPRA, nat("5556", false, false).tipo(), "5.556 é devolução da compra");
        assertEquals(new Natureza(Tipo.COMPRA, Categoria.ENERGIA), nat("1253", true, false));
        assertEquals(new Natureza(Tipo.COMPRA, Categoria.TRANSPORTE), nat("2353", true, false));
        assertEquals(new Natureza(Tipo.COMPRA, Categoria.IMPORTACAO), nat("3102", true, false));
        assertEquals(Tipo.FORA, nat("5910", false, false).tipo(), "bonificação fora");
        assertEquals(Tipo.FORA, nat("1949", true, false).tipo(), "outras entradas fora");
    }

    @Test
    void naturezaPeloCfopDoEmitenteNoXmlDeTerceiro() {
        assertEquals(new Natureza(Tipo.COMPRA, Categoria.MERCADORIA), nat("6102", true, true), "venda do fornecedor é compra");
        assertEquals(Tipo.DEVOLUCAO_VENDA, nat("5202", true, true).tipo(), "devolução emitida pelo cliente");
        assertEquals(Tipo.FORA, nat("5915", true, true).tipo(), "remessa do fornecedor fora");
    }

    @Test
    void servicoSemCfopPeloSentido() {
        assertEquals(new Natureza(Tipo.COMPRA, Categoria.SERVICO), nat(null, true, false));
        assertEquals(new Natureza(Tipo.VENDA, Categoria.SERVICO), nat(null, false, false));
    }

    @Test
    void cbsDe2027ComAReducaoDoAdct() {
        // ADCT, art. 127, parágrafo único: em 2027 e 2028 a CBS é reduzida em 0,1 p.p. (10,5% → 10,4%)
        assertEquals(0, new BigDecimal("10.4").compareTo(ProjecaoService.cbsEm2027(new BigDecimal("10.5"))));
        assertEquals(0, new BigDecimal("8.7").compareTo(ProjecaoService.cbsEm2027(new BigDecimal("8.8"))));
        assertEquals(0, BigDecimal.ZERO.compareTo(ProjecaoService.cbsEm2027(new BigDecimal("0.05"))), "nunca negativa");
        assertEquals(0, new BigDecimal("0.1").compareTo(ProjecaoService.IBS_2027_UF.add(ProjecaoService.IBS_2027_MUN)));
        // só em 2027 e 2028: fora desses anos vale a alíquota de referência cheia
        BigDecimal tcu = new BigDecimal("10.5");
        assertEquals(0, tcu.compareTo(CenarioCbsService.cbsNoAno(tcu, 2026)));
        assertEquals(0, new BigDecimal("10.4").compareTo(CenarioCbsService.cbsNoAno(tcu, 2028)));
        assertEquals(0, tcu.compareTo(CenarioCbsService.cbsNoAno(tcu, 2029)));
    }

    @Test
    void despesaRateadaQuandoOPeriodoNaoCoincide() {
        ContaContabil c = new ContaContabil();
        c.somar(YearMonth.of(2025, 12), new BigDecimal("900.00"));
        List<YearMonth> origem = List.of(YearMonth.of(2026, 1), YearMonth.of(2026, 2), YearMonth.of(2026, 3));
        Map<YearMonth, BigDecimal> v = ProjecaoService.valoresPorMes(c, origem);
        assertEquals(3, v.size());
        v.values().forEach(x -> assertEquals(0, new BigDecimal("300.00").compareTo(x)));
        ContaContabil m = new ContaContabil();
        m.somar(YearMonth.of(2025, 2), new BigDecimal("50.00"));
        assertEquals(Map.of(YearMonth.of(2026, 2), new BigDecimal("50.00")), ProjecaoService.valoresPorMes(m, origem),
                "mesmo mês do ano em outro ano: usa o valor do mês");
    }

    private static ContaContabil despesa(String codigo, String descricao) {
        ContaContabil c = new ContaContabil();
        c.codigo = codigo;
        c.descricao = descricao;
        c.tipo = ContaContabil.Tipo.DESPESA;
        c.somar(YearMonth.of(2026, 1), new BigDecimal("1000.00"));
        return c;
    }

    @Test
    void apoioAdministrativoTratadoComoFolhaSaiDoCredito() {
        List<ContaContabil> contas = List.of(despesa("488", "Serviços de Apoio Administrativo"), despesa("410", "Aluguel"),
                despesa("420", "Serviços de terceiros PJ"));
        List<ProjecaoService.DespesaPedida> marcadas = List.of(new ProjecaoService.DespesaPedida(0, "000001", 91),
                new ProjecaoService.DespesaPedida(1, "000001", 91), new ProjecaoService.DespesaPedida(2, "000001", 91));
        List<ContaContabil> retiradas = new java.util.ArrayList<>();
        List<ProjecaoService.DespesaPedida> ficam = ProjecaoService.semApoioAdministrativo(marcadas, contas, retiradas);
        assertEquals(List.of(1, 2), ficam.stream().map(ProjecaoService.DespesaPedida::conta).toList());
        assertEquals(List.of("488"), retiradas.stream().map(c -> c.codigo).toList());
    }

    @Test
    void reconheceAContaDeApoioAdministrativo() {
        for (String d : new String[] { "SERVIÇOS DE APOIO ADMINISTRATIVO", "Serv. apoio administrativo", "Apoio Adm.",
                "Serviços de apoio-administrativo" }) {
            assertEquals(true, br.com.escritorio.hubfiscal.importacao.CategoriaDespesa.apoioAdministrativo(d), d);
        }
        assertEquals(false, br.com.escritorio.hubfiscal.importacao.CategoriaDespesa.apoioAdministrativo("Serviços administrativos"),
                "só a conta de apoio administrativo");
        assertEquals(false, br.com.escritorio.hubfiscal.importacao.CategoriaDespesa.apoioAdministrativo(null));
    }

    @Test
    void periodoDoHistoricoQueCruzaOAnoVaiDoMaisAntigoAoMaisRecente() {
        // os meses chegam na ordem do mês do ano: janeiro/2026 ... novembro/2026, dezembro/2025
        List<YearMonth> meses = new java.util.ArrayList<>();
        for (int m = 1; m <= 11; m++) {
            meses.add(YearMonth.of(2026, m));
        }
        meses.add(YearMonth.of(2025, 12));
        assertEquals("2025-12 a 2026-11", ProjecaoService.periodoDoHistorico(meses));
        assertEquals("2026-01 a 2026-10", ProjecaoService.periodoDoHistorico(List.of(YearMonth.of(2026, 1), YearMonth.of(2026, 10))));
    }
}
