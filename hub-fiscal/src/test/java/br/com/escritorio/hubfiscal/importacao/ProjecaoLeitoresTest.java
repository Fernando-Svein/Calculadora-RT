package br.com.escritorio.hubfiscal.importacao;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/** Leitores usados pela projeção: SPED (movimento e apurações), ECD/ECF, balancete em PDF e categorias de despesa. */
class ProjecaoLeitoresTest {

    private static final String SPED_ICMS = String.join("\n",
            "|0000|019|0|01012026|31012026|EMPRESA TESTE|11222333000181||SP|123|3550308|||A|1|",
            "|0200|001|ARROZ|||UN|00|10063021|||||",
            // saída própria sem itens: vale o resumo C190 (VL_OPR − ST − IPI e o ICMS)
            "|C100|1|0|CLI|55|00|1|1||10012026|10012026|1000,00|",
            "|C190|000|5102|18,00|1000,00|1000,00|180,00|0|0|0|0||",
            // cancelada: fora
            "|C100|1|0|CLI|55|02|1|2||11012026|11012026|999,00|",
            "|C190|000|5102|18,00|999,00|999,00|179,82|0|0|0|0||",
            // entrada com itens: vale o C170 (NCM pelo 0200 e ICMS do item); data de entrada em fevereiro
            "|C100|0|1|FOR|55|00|1|3||30012026|02022026|500,00|",
            "|C170|1|001||10|UN|500,00|10,00|0|000|2102||500,00|12,00|60,00|0|0|0|0||",
            "|C190|000|2102|12,00|500,00|500,00|60,00|0|0|0|0||",
            "|E110|0|0|0|0|0|0|0|0|0|0|0|1234,56|0|0|",
            "|H005|31122025|638466,79|01|",
            "|9999|12|");

    @Test
    void spedMovimentoComResumoOuItensEApuracao() {
        List<LancamentoFiscal> l = new ArrayList<>();
        SpedProjecaoParser.Leitura s = SpedProjecaoParser.ler(SPED_ICMS.getBytes(StandardCharsets.ISO_8859_1), l::add);
        assertEquals(2, l.size(), "uma saída pelo C190 e uma entrada pelo C170 (a cancelada fica fora)");
        assertEquals(1, s.documentosCancelados());
        LancamentoFiscal venda = l.get(0);
        assertEquals("C190", venda.registro());
        assertEquals("5102", venda.cfop());
        assertNull(venda.ncm());
        assertEquals(0, new BigDecimal("180.00").compareTo(venda.componentes().get("vICMS")));
        LancamentoFiscal compra = l.get(1);
        assertEquals("C170", compra.registro());
        assertTrue(compra.entrada());
        assertEquals("10063021", compra.ncm());
        assertEquals(YearMonth.of(2026, 2), compra.mes(), "na entrada vale a data de entrada (DT_E_S)");
        assertEquals(0, new BigDecimal("10.00").compareTo(compra.componentes().get("vDesc")));
        assertEquals(0, new BigDecimal("60.00").compareTo(compra.componentes().get("vICMS")));
        assertEquals(0, new BigDecimal("1234.56").compareTo(s.apuracoes().get(YearMonth.of(2026, 1)).icms));
        assertEquals(0, new BigDecimal("638466.79").compareTo(s.inventarios().get(0).valor()));
    }

    @Test
    void icmsComDebitoEspecialStEDifal() {
        String sped = String.join("\n",
                "|0000|019|0|01062026|30062026|EMPRESA TESTE|11222333000181||PA|123|1501402|||A|1|",
                // como no SPED real: a recolher 688.796,16 + débito especial 36.863,75 (= E116 de 725.659,91)
                "|E100|01062026|30062026|",
                "|E110|869734,62|0,00|0,00|0,00|180938,46|0,00|0,00|0,00|0,00|688796,16|0,00|688796,16|0,00|36863,75|",
                "|E200|PA|01062026|30062026|",
                "|E210|1|0|0|0|0|0|1000,00|0|0|1000,00|0|1000,00|0|50,00|",
                "|E300|AM|01062026|30062026|",
                "|E310|1|0,00|198,47|0,00|0,00|0,00|198,47|0,00|198,47|0,00|0,00|0,00|10,00|0,00|0,00|0,00|10,00|0,00|10,00|0,00|0,00|",
                "|9999|8|");
        SpedProjecaoParser.Apuracao a = SpedProjecaoParser.ler(sped.getBytes(StandardCharsets.ISO_8859_1), x -> { })
                .apuracoes().get(YearMonth.of(2026, 6));
        assertEquals(0, new BigDecimal("725659.91").compareTo(a.icmsProprio), "a recolher + débitos especiais");
        assertEquals(0, new BigDecimal("1050.00").compareTo(a.icmsSt));
        assertEquals(0, new BigDecimal("208.47").compareTo(a.icmsDifal), "DIFAL + FCP");
        assertEquals(0, new BigDecimal("726918.38").compareTo(a.icms));
        assertNull(a.icmsSaldoCredor);

        String credor = String.join("\n",
                "|0000|019|0|01092025|30092025|EMPRESA TESTE|11222333000181||PA|123|1501402|||A|1|",
                "|E110|617,31|0|0|0|61713,18|0|0|0|876020,31|0|0|0|937116,18|0|",
                "|9999|3|");
        SpedProjecaoParser.Apuracao b = SpedProjecaoParser.ler(credor.getBytes(StandardCharsets.ISO_8859_1), x -> { })
                .apuracoes().get(YearMonth.of(2025, 9));
        assertEquals(0, BigDecimal.ZERO.compareTo(b.icms), "saldo credor: nada a recolher");
        assertEquals(0, new BigDecimal("937116.18").compareTo(b.icmsSaldoCredor));
        assertEquals(0, new BigDecimal("617.31").compareTo(b.icmsDebitos));
        assertEquals(0, new BigDecimal("61713.18").compareTo(b.icmsCreditos));
        assertEquals(0, new BigDecimal("876020.31").compareTo(b.icmsSaldoAnterior));
    }

    @Test
    void efdContribuicoesApuracaoERegime() {
        String sped = String.join("\n",
                "|0000|006|0|||01022026|28022026|EMPRESA TESTE|11222333000181|SP|3550308||00|0|",
                "|0110|2|1|1||",
                "|M200|0|0|0|0|0|0|0|975,00|0|0|975,00|975,00|",
                "|M210|01|150000,00|150000,00|0|0|150000,00|0,65|0|0|975,00|0|0|0|0|975,00|",
                "|M600|0|0|0|0|0|0|0|4500,00|0|0|4500,00|4500,00|",
                "|9999|6|");
        SpedProjecaoParser.Leitura s = SpedProjecaoParser.ler(sped.getBytes(StandardCharsets.ISO_8859_1), x -> { });
        assertEquals("2", s.incidencia(), "cumulativo");
        SpedProjecaoParser.Apuracao a = s.apuracoes().get(YearMonth.of(2026, 2));
        assertEquals(0, new BigDecimal("975.00").compareTo(a.pis));
        assertEquals(0, new BigDecimal("4500.00").compareTo(a.cofins));
        assertEquals(0, new BigDecimal("150000.00").compareTo(a.receitaBruta));
    }

    @Test
    void ecdMovimentoMensalEEncerramento() {
        String ecd = String.join("\n",
                "|0000|LECD|01012026|31122026|EMPRESA TESTE|11222333000181|SP||3550308|",
                "|I050|01012020|04|A|4|4.1.01|4.1|ALUGUEIS|",
                "|I050|01012020|04|A|4|3.1.01|3.1|RECEITA DE VENDAS|",
                "|I050|01012020|01|A|4|1.1.04|1.1|ESTOQUE DE MERCADORIAS|",
                "|I150|01112026|30112026|",
                "|I155|4.1.01||5000,00|D|1000,00|0|6000,00|D|",
                "|I155|3.1.01||9000,00|C|0|3000,00|12000,00|C|",
                "|I155|1.1.04||100,00|D|0|0|100,00|D|",
                "|I150|01122026|31122026|",
                // dezembro: o encerramento zera a conta; o movimento vem do saldo antes do encerramento (I355)
                "|I155|4.1.01||6000,00|D|1500,00|7500,00|0|D|",
                "|I350|31122026|",
                "|I355|4.1.01||7500,00|D|",
                "|9999|12|");
        assertEquals("ECD", ContabilParser.formato(ecd.getBytes(StandardCharsets.ISO_8859_1)));
        ContabilParser.Leitura l = ContabilParser.ler(ecd.getBytes(StandardCharsets.ISO_8859_1), "ecd.txt");
        ContaContabil aluguel = l.contas().stream().filter(c -> "4.1.01".equals(c.codigo)).findFirst().orElseThrow();
        assertEquals(ContaContabil.Tipo.DESPESA, aluguel.tipo);
        assertEquals(0, new BigDecimal("1000.00").compareTo(aluguel.porMes.get(YearMonth.of(2026, 11))));
        assertEquals(0, new BigDecimal("1500.00").compareTo(aluguel.porMes.get(YearMonth.of(2026, 12))),
                "dezembro pelo saldo antes do encerramento, não zerado");
        ContaContabil receita = l.contas().stream().filter(c -> "3.1.01".equals(c.codigo)).findFirst().orElseThrow();
        assertEquals(ContaContabil.Tipo.RECEITA, receita.tipo);
        assertEquals(0, new BigDecimal("3000.00").compareTo(receita.porMes.get(YearMonth.of(2026, 11))), "receita positiva");
        assertTrue(l.contas().stream().anyMatch(c -> c.tipo == ContaContabil.Tipo.ESTOQUE));
    }

    @Test
    void balancetePdfTipoPeriodoESinal() {
        YearMonth[] p = BalancetePdfParser.periodo("BALANCETE - Período: 01/01/2026 a 31/03/2026");
        assertEquals(YearMonth.of(2026, 1), p[0]);
        assertEquals(YearMonth.of(2026, 3), p[1]);
        ContaContabil frete = BalancetePdfParser.conta("4.2.02 Fretes sobre vendas 0,00 3.000,00 0,00 3.000,00 D", "b.pdf", p);
        assertEquals(ContaContabil.Tipo.DESPESA, frete.tipo, "\"vendas\" não faz da despesa de frete uma receita");
        assertEquals(0, new BigDecimal("3000.00").compareTo(frete.total()));
        assertEquals(3, frete.porMes.size(), "valor do período dividido pelos 3 meses");
        ContaContabil receita = BalancetePdfParser.conta("3.1.02 Receita de serviços (12.500,00)", "b.pdf", p);
        assertEquals(ContaContabil.Tipo.RECEITA, receita.tipo, "\"serviços\" não faz da receita uma despesa");
        assertEquals(0, new BigDecimal("12500.00").compareTo(receita.total()));
        assertNull(BalancetePdfParser.conta("Página 2 de 5", "b.pdf", p));
    }

    @Test
    void categoriasSemFalsoPositivo() {
        assertEquals(CategoriaDespesa.ENERGIA, CategoriaDespesa.sugerir("Energia elétrica"));
        assertEquals(CategoriaDespesa.FINANCEIRAS, CategoriaDespesa.sugerir("Encargos financeiros"), "não é folha");
        assertTrue(CategoriaDespesa.sugerir("Comissões sobre vendas") != CategoriaDespesa.TRIBUTOS, "\"iss\" de comissões não é ISS");
        assertEquals(CategoriaDespesa.TRIBUTOS, CategoriaDespesa.sugerir("ISS sobre serviços"));
        assertEquals(CategoriaDespesa.FOLHA, CategoriaDespesa.sugerir("Salários e ordenados"));
    }
}
