package br.com.escritorio.hubfiscal.cenario;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;

import br.com.escritorio.hubfiscal.config.HubProperties;
import tools.jackson.databind.JsonNode;

/**
 * Pedágio no cenário de CBS: os trechos seguem a regra da calculadora oficial (parcela exata pela quilometragem e
 * centavos pelo maior resto), e não a proporção tirada da alíquota efetiva de 4 casas, que errava até 2 centavos.
 */
class PedagioCenarioTest {

    private static CenarioCbsService servico(String aliquota) {
        HubProperties props = new HubProperties("http://127.0.0.1:1/api", "http://127.0.0.1:1/api", null, 2, 60, null, null,
                new HubProperties.CenarioCbs(new BigDecimal(aliquota), "Cenário CBS", new BigDecimal("8.8")), null, null, null, null,
                1, 5, null, null, 0);
        return new CenarioCbsService(props, null);
    }

    /** Resposta no formato da calculadora oficial (CBS de teste 0,90%), com 4 trechos de 3, 5, 7 e 11 km. */
    private static final String OFICIAL = """
            {"baseCalculo":4567.89,"extensaoTotal":26,
             "total":{"cbsTotal":{"baseCalculo":"4567.89","valorApurado":"41.11","valorDevido":"41.11","valorTributo":"41.11"},
                      "ibsEstadualTotal":{"valorTributo":"4.57"}},
             "trechos":[
              {"numero":1,"baseCalculo":4567.89,"extensaoTrecho":3,"cbs":{"aliquota":0.9,"aliquotaEfetiva":0.1038,"tributoCalculado":4.74},
               "ibsEstadual":{"aliquota":0.1,"aliquotaEfetiva":0.0115,"tributoCalculado":0.53}},
              {"numero":2,"baseCalculo":4567.89,"extensaoTrecho":5,"cbs":{"aliquota":0.9,"aliquotaEfetiva":0.1731,"tributoCalculado":7.90},
               "ibsEstadual":{"aliquota":0.1,"aliquotaEfetiva":0.0192,"tributoCalculado":0.88}},
              {"numero":3,"baseCalculo":4567.89,"extensaoTrecho":7,"cbs":{"aliquota":0.9,"aliquotaEfetiva":0.2423,"tributoCalculado":11.07},
               "ibsEstadual":{"aliquota":0.1,"aliquotaEfetiva":0.0269,"tributoCalculado":1.23}},
              {"numero":4,"baseCalculo":4567.89,"extensaoTrecho":11,"cbs":{"aliquota":0.9,"aliquotaEfetiva":0.3808,"tributoCalculado":17.40},
               "ibsEstadual":{"aliquota":0.1,"aliquotaEfetiva":0.0423,"tributoCalculado":1.93}}]}
            """;

    @Test
    void trechosPelaQuilometragemComCentavosPeloMaiorResto() {
        JsonNode r = servico("10.5").pedagio(OFICIAL.getBytes(StandardCharsets.UTF_8));
        // 4.567,89 × 10,5% = 479,628 → 479,63; exatas 55,3417 / 92,2362 / 129,1307 / 202,9197; truncadas somam 479,61;
        // os 2 centavos vão aos maiores restos (11 km: 0,0097; 5 km: 0,0062)
        String[] esperado = { "55.34", "92.24", "129.13", "202.92" };
        for (int i = 0; i < 4; i++) {
            assertEquals(0, new BigDecimal(esperado[i]).compareTo(r.path("trechos").get(i).path("cbs").path("tributoCalculado").decimalValue()),
                    "trecho " + (i + 1));
        }
        assertEquals("479.63", r.path("total").path("cbsTotal").path("valorTributo").asString());
        assertEquals("479.63", r.path("total").path("cbsTotal").path("valorDevido").asString());
        // alíquota efetiva informativa: 10,5% × 3/26 = 1,21153… → 1,2115
        assertEquals(0, new BigDecimal("1.2115").compareTo(r.path("trechos").get(0).path("cbs").path("aliquotaEfetiva").decimalValue()));
        // IBS não muda
        assertEquals("4.57", r.path("total").path("ibsEstadualTotal").path("valorTributo").asString());
    }

    @Test
    void rateioIgualAoDaCalculadoraOficial() {
        // empate de resto: o centavo vai à primeira posição; total = soma exata arredondada uma vez
        assertEquals(List.of(new BigDecimal("0.34"), new BigDecimal("0.33"), new BigDecimal("0.33")),
                CenarioCbsService.ratear(List.of(new BigDecimal("0.33333333"), new BigDecimal("0.33333333"), new BigDecimal("0.33333333"))));
        // maior resto ganha o centavo: 0,3333334 tem o maior resto
        assertEquals(List.of(new BigDecimal("0.33"), new BigDecimal("0.33"), new BigDecimal("0.34")),
                CenarioCbsService.ratear(List.of(new BigDecimal("0.3333333"), new BigDecimal("0.3333333"), new BigDecimal("0.3333334"))));
        assertEquals(List.of(new BigDecimal("14.00"), new BigDecimal("7.00")),
                CenarioCbsService.ratear(List.of(new BigDecimal("14.000"), new BigDecimal("7.000"))));
    }
}
