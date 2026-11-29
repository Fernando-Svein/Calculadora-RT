package br.com.escritorio.hubfiscal.classificacao;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import br.com.escritorio.hubfiscal.catalogo.BaseOficial.Tipo;
import br.com.escritorio.hubfiscal.importacao.ImportacaoService.Importacao;
import br.com.escritorio.hubfiscal.importacao.LeitoresTest;
import br.com.escritorio.hubfiscal.importacao.SpedParser;

class AgregadoTest {

    private static Map<String, Agregado> agregarSped() throws IOException {
        Importacao imp = new Importacao();
        imp.speds.add(SpedParser.ler(LeitoresTest.recurso("sped-classificacao.txt")));
        return Agregado.agregar(imp);
    }

    @Test
    void cadastroNaoContaComoOcorrenciaEMovimentosSomam() throws IOException {
        Map<String, Agregado> ag = agregarSped();
        Agregado arroz = ag.get("12345678000199|P1");
        assertEquals(2, arroz.ocorrencias, "dois C170; o 0200 não conta");
        assertEquals(0, new BigDecimal("100.00").compareTo(arroz.valor));
        assertEquals(Set.of("5152", "7101"), arroz.cfopsSaida, "transferência e exportação");
        Agregado gasolina = ag.get("12345678000199|P4");
        assertEquals(0, gasolina.ocorrencias, "só cadastrado no 0200");
    }

    @Test
    void chaveDeAnaliseUsaNcmComNfePorPadrao() throws IOException {
        Agregado parafuso = agregarSped().get("12345678000199|P2");
        Agregado.ChaveAnalise k = parafuso.chaveAnalise();
        assertEquals(Tipo.NCM, k.tipo());
        assertEquals("73181500", k.codigo());
        assertEquals(55, k.modelo());
        assertNull(agregarSped().get("12345678000199|P3").chaveAnalise(), "serviço sem NBS no SPED");
    }

    @Test
    void cstECClassTribContadosJuntosEmPar() {
        // produto com venda (200/200004) e transferência (410/410002): antes saía 200/410002, que nenhuma nota usa
        Importacao imp = new Importacao();
        br.com.escritorio.hubfiscal.importacao.DocumentoFiscal d = new br.com.escritorio.hubfiscal.importacao.DocumentoFiscal();
        for (String[] par : new String[][] { { "200", "200004" }, { "200", "200004" }, { "410", "410002" } }) {
            br.com.escritorio.hubfiscal.importacao.ItemFiscal it = new br.com.escritorio.hubfiscal.importacao.ItemFiscal();
            it.codigo = "END1";
            it.ncm = "90213930";
            it.donoCnpj = "11222333000181";
            it.origem = "NF-e";
            it.registro = "det";
            it.ibscbs.put("CST", par[0]);
            it.ibscbs.put("cClassTrib", par[1]);
            d.itens.add(it);
        }
        imp.documentos.add(d);
        Agregado a = Agregado.agregar(imp).get("11222333000181|END1");
        assertEquals(Map.of("200/200004", 2, "410/410002", 1), a.paresNotas);
        assertEquals("200/200004", Agregado.maisFrequente(a.paresNotas));
    }

    @Test
    void maisFrequente() {
        assertEquals("200003", Agregado.maisFrequente(Map.of("000001", 1, "200003", 3)));
        assertNull(Agregado.maisFrequente(Map.of()));
    }
}
