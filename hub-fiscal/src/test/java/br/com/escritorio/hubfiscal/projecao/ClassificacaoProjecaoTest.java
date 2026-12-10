package br.com.escritorio.hubfiscal.projecao;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.Map;

import org.junit.jupiter.api.Test;

import br.com.escritorio.hubfiscal.projecao.ClassificadorOperacao.Categoria;
import br.com.escritorio.hubfiscal.projecao.ClassificadorOperacao.Tipo;
import br.com.escritorio.hubfiscal.projecao.DadosProjecao.Grupo;
import br.com.escritorio.hubfiscal.projecao.DadosProjecao.Soma;

/** Mesmo NCM, mesmo tratamento: a classificação que a empresa usa nas notas vale para as notas do NCM sem ela. */
class ClassificacaoProjecaoTest {

    private static void grupo(DadosProjecao d, Tipo tipo, String ncm, String cct, int valor) {
        Soma s = new Soma();
        s.somar(Map.of("vProd", BigDecimal.valueOf(valor)));
        d.grupos.put(new Grupo(YearMonth.of(2026, 1), tipo, Categoria.MERCADORIA, 55, ncm, null, null, cct, false, null), s);
    }

    @Test
    void classificacaoPredominanteDasNotasPorNcmELado() {
        DadosProjecao d = new DadosProjecao();
        grupo(d, Tipo.VENDA, "38221990", "000001", 900);
        grupo(d, Tipo.VENDA, "38221990", "200030", 100);
        grupo(d, Tipo.VENDA, "38221990", null, 5000);
        grupo(d, Tipo.COMPRA, "38221990", "200030", 700);
        grupo(d, Tipo.VENDA, "90189099", null, 50);
        Map<String, String[]> m = ProjecaoService.classificacaoDasNotas(d);
        assertArrayEquals(new String[] { "000001", "000" }, m.get("S|NCM38221990"));
        assertArrayEquals(new String[] { "200030", "200" }, m.get("E|NCM38221990"));
        assertNull(m.get("S|NCM90189099"));
    }

    @Test
    void tratamentoDaTabelaOficial() {
        assertEquals("Alíquota cheia", ProjecaoService.tratamento(Map.of("codigo", "000001")));
        assertEquals("Redução 60%", ProjecaoService.tratamento(Map.of("codigo", "200030", "percentualReducaoCbs", 60,
                "percentualReducaoIbsUf", 60)));
        assertEquals("Alíquota zero", ProjecaoService.tratamento(Map.of("codigo", "200004", "percentualReducaoCbs", 100,
                "percentualReducaoIbsUf", 100)));
        assertEquals("Redução CBS 60% / IBS 30%", ProjecaoService.tratamento(Map.of("codigo", "200099",
                "percentualReducaoCbs", 60, "percentualReducaoIbsUf", 30)));
    }
}
