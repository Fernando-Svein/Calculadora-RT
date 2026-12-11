package br.com.escritorio.hubfiscal.importacao;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** Compactação das notas guardadas na leitura da projeção (envios com centenas de milhares de NFC-e). */
class DocumentoFiscalTest {

    private static DocumentoFiscal nota(String numero) {
        DocumentoFiscal d = new DocumentoFiscal();
        d.numero = numero;
        d.chave = new String("CHAVE" + numero);
        d.emitenteNome = new String("POSTO TESTE LTDA");
        d.emitenteCnpj = new String("11222333000181");
        ItemFiscal it = new ItemFiscal();
        it.descricao = new String("GASOLINA COMUM");
        it.cfop = new String("5656");
        it.ncm = new String("27101259");
        it.chave = new String("CHAVE" + numero);
        it.componentes.put("vProd", new BigDecimal("100.00"));
        it.componentes.put("vDesc", new BigDecimal("1.50"));
        it.ibscbs.put("CST", "000");
        it.ibscbs.put("cClassTrib", "000001");
        it.ibscbs.put("vBC", "98.50");
        it.ibscbs.put("vazio", null);
        d.itens.add(it);
        return d;
    }

    @Test
    void textosRepetidosViramUmaInstanciaEOsValoresFicamIguais() {
        Map<String, String> textos = new HashMap<>();
        DocumentoFiscal a = nota("1");
        DocumentoFiscal b = nota("2");
        a.compactar(textos);
        b.compactar(textos);

        assertSame(a.emitenteNome, b.emitenteNome);
        assertSame(a.itens.get(0).descricao, b.itens.get(0).descricao);
        assertSame(a.itens.get(0).cfop, b.itens.get(0).cfop);
        assertSame(a.chave, a.itens.get(0).chave, "a chave do item é a mesma da nota");
        assertEquals("GASOLINA COMUM", b.itens.get(0).descricao);

        ItemFiscal it = a.itens.get(0);
        assertEquals(new BigDecimal("100.00"), it.componentes.get("vProd"));
        assertEquals(new BigDecimal("1.50"), it.componentes.get("vDesc"));
        assertEquals("000", it.cstAtual());
        assertEquals("000001", it.cClassTribAtual());
        assertEquals("98.50", it.ibscbs.get("vBC"));
        assertTrue(!it.ibscbs.containsKey("vazio"), "valor nulo sai (o mapa compacto não aceita nulo)");
        assertThrows(UnsupportedOperationException.class, () -> it.componentes.put("vFrete", BigDecimal.ONE));
    }
}
