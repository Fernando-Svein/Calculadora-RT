package br.com.escritorio.hubfiscal.pgdas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

import br.com.escritorio.hubfiscal.config.ErroHandler.ErroNegocio;

/** Extrato do PGDAS-D no formato do texto que o PDFBox extrai (empresa e números fictícios). */
class ExtratoPgdasTest {

    private static final String EXTRATO = """
            Extrato do Simples Nacional
            Gerado em 10/03/2026 09:00:00
            PGDAS-D 2018 Versão 2.2.27
            1) Informações do Contribuinte
            CNPJ Básico: 11.222.333 Nome Empresarial: COMERCIO FICTICIO LTDA
            2) Informações da Apuração 11222333202602001
            Período de Apuração (PA): 02/2026
            2.1 Discriminativo de Receitas
            Total de Receitas Brutas (R$) Mercado Interno Mercado Externo Total
            Receita Bruta do PA (RPA) - Competência 150.000,00 0,00 150.000,00
            Receita bruta acumulada nos doze meses anteriores ao PA
            (RBT12) 1.210.000,00 0,00 1.210.000,00
            Receita bruta acumulada nos doze meses anteriores ao PA
            proporcionalizada (RBT12p)
            .
            2.2) Receitas Brutas Anteriores (R$)
            2.2.1) Mercado Interno
            02/2025 100.000,00 03/2025 100.000,00 04/2025 100.000,00 05/2025 100.000,00
            06/2025 100.000,00 07/2025 100.000,00 08/2025 100.000,00 09/2025 100.000,00
            10/2025 100.000,00 11/2025 100.000,00 12/2025 100.000,00 01/2026 100.000,00
            2.2.2) Mercado Externo
            02/2025 0,00 03/2025 0,00 04/2025 0,00 05/2025 0,00
            06/2025 0,00 07/2025 0,00 08/2025 0,00 09/2025 0,00
            10/2025 0,00 11/2025 0,00 12/2025 0,00 01/2026 10.000,00
            2.3) Folha de Salários Anteriores (R$)
            Nenhuma
            2.4) Fator r
            Fator r = Não se aplica
            3) Informações dos Estabelecimentos - valores referentes às Receitas Informadas
            CNPJ Estabelecimento: 11.222.333/0001-81
            Município: BELEM UF: PA
                                                                                      Página 1
            Valor do Débito por Tributo para a Atividade (R$):
            Revenda de mercadorias, exceto para o exterior - Sem substituição tributária/tributação
            monofásica/antecipação com encerramento de tributação
            Receita Bruta Informada: R$ 100.000,00
            IRPJ CSLL COFINS PIS/Pasep INSS/CPP ICMS IPI ISS Total
            420,00 267,00 973,00 211,00 3.208,00 2.559,00 0,00 0,00 7.638,00
            Parcela 1: R$ 100.000,00
            .
            Valor do Débito por Tributo para a Atividade (R$):
            Revenda de mercadorias, exceto para o exterior - Com substituição tributária/tributação
            monofásica/antecipação com encerramento de tributação
            Receita Bruta Informada: R$ 50.000,00
            IRPJ CSLL COFINS PIS/Pasep INSS/CPP ICMS IPI ISS Total
            210,00 134,00 487,00 105,00 1.604,00 0,00 0,00 0,00 2.540,00
            Parcela 1: R$ 50.000,00
            Substituição tributária de: ICMS
            Informações por Estabelecimento
            Valor Informado: 150.000,00
            4) Total Geral da Empresa
            Total do Débito Declarado (exigível + suspenso) (R$)
            IRPJ CSLL COFINS PIS/Pasep INSS/CPP ICMS IPI ISS Total
            630,00 401,00 1.460,00 316,00 4.812,00 2.559,00 0,00 0,00 10.178,00
            """;

    @Test
    void leReceitasProjetaRbt12EAtividades() {
        ExtratoPgdas.Extrato e = ExtratoPgdas.interpretar(EXTRATO, "11.222.333/0001-81");
        assertEquals("02/2026", e.pa());
        assertEquals("PA", e.uf());
        assertEquals(new BigDecimal("150000.00"), e.rpa());
        assertEquals(new BigDecimal("1210000.00"), e.rbt12());
        // mercado interno + externo no mesmo mês
        assertEquals(new BigDecimal("110000.00"), e.historico().get(e.historico().size() - 1).valor());
        assertEquals("01/2026", e.historico().get(e.historico().size() - 1).mes());
        // RBT12 de 03/2026 = 03/2025 a 01/2026 (11 meses) + RPA de 02/2026
        assertEquals("03/2026", e.paProximo());
        assertEquals("03/2025", e.inicioJanela());
        assertEquals(new BigDecimal("1110000.00"), e.somaOnzeMeses());
        assertEquals(new BigDecimal("1260000.00"), e.rbt12Proximo());
        assertEquals("02/2025", e.mesQueSai());
        assertEquals(0, e.prova().compareTo(e.rbt12Proximo()), "prova: RBT12 − mês que sai + RPA");
        assertTrue(e.confereEmpresa());

        assertEquals(2, e.atividades().size());
        ExtratoPgdas.Atividade a = e.atividades().get(0);
        assertTrue(a.revenda());
        assertTrue(a.descricao().contains("Sem substituição"), a.descricao());
        assertEquals(new BigDecimal("7638.00"), a.total());
        assertEquals(new BigDecimal("2559.00"), a.tributos().get("ICMS"));
        assertFalse(a.parcelas().get(0).substituicaoIcms());
        ExtratoPgdas.Parcela st = e.atividades().get(1).parcelas().get(0);
        assertTrue(st.substituicaoIcms());
        assertFalse(st.monofasico());
        assertEquals(new BigDecimal("10178.00"), e.totalDebito());
        assertTrue(e.avisos().isEmpty(), e.avisos().toString());
    }

    @Test
    void outraEmpresaEHistoricoIncompleto() {
        String semMeses = EXTRATO.replaceAll("03/2025 [\\d.,]+ ", "");
        ExtratoPgdas.Extrato e = ExtratoPgdas.interpretar(semMeses, "99888777000100");
        assertFalse(e.confereEmpresa());
        assertNull(e.rbt12Proximo());
        assertNull(e.paProximo());
        assertTrue(e.avisos().stream().anyMatch(x -> x.contains("11 meses")), e.avisos().toString());
        assertNull(ExtratoPgdas.interpretar(EXTRATO, null).confereEmpresa(), "sem empresa na tela, não confere");
    }

    @Test
    void naoEhExtrato() {
        assertThrows(ErroNegocio.class, () -> ExtratoPgdas.interpretar("Balancete de verificação\n1.1 Caixa 100,00", null));
    }
}
