package br.com.escritorio.hubfiscal.projecao;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

/**
 * Leitura dos arquivos da projeção (auditoria de 30/11/2026): escrituração repetida ou retificada conta uma vez, o
 * ICMS da matriz e das filiais soma, e SPED dentro de ZIP é lido do disco (não fica inteiro na memória).
 */
class ImportacaoProjecaoTest {

    private static final String CNPJ_MATRIZ = "11222333000181";
    private static final String CNPJ_FILIAL = "11222333000262";

    /** EFD ICMS/IPI de jan/2026: venda de 100.000,00 (ICMS 18.000) e ICMS a recolher de 18.120,00 no E110. */
    private static String sped(String cnpj, String codFin) {
        return String.join("\r\n",
                "|0000|019|" + codFin + "|01012026|31012026|EMPRESA EXEMPLO LTDA|" + cnpj + "||SP|123456789110|3550308|||A|1|",
                "|C001|0|",
                "|C100|1|0|CLI001|55|00|1|10101||10012026|10012026|100000,00|0|0|0|100000,00|",
                "|C190|000|5102|18,00|100000,00|100000,00|18000,00|0|0|0|0||",
                "|C990|4|",
                "|E001|0|",
                "|E110|24000,00|0|0|0|5880,00|0|0|0|0|18120,00|0|18120,00|0|0|",
                "|E990|3|",
                "|9999|9|") + "\r\n";
    }

    private static MultipartFile arquivo(String nome, String conteudo) {
        return new MockMultipartFile("arquivos", nome, "text/plain", conteudo.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static Map<String, Object> janeiro(DadosProjecao d) {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> meses = (List<Map<String, Object>>) ProjecaoController.resumo(d).get("meses");
        return meses.stream().filter(m -> "2026-01".equals(m.get("mes"))).findFirst().orElseThrow();
    }

    private static void igual(String esperado, Object valor) {
        assertEquals(0, new BigDecimal(esperado).compareTo((BigDecimal) valor), "esperado " + esperado + ", veio " + valor);
    }

    private static DadosProjecao importar(MultipartFile... arquivos) {
        return new ImportacaoProjecao().importar(List.of(arquivos), null);
    }

    @Test
    void umSpedDeReferencia() {
        Map<String, Object> m = janeiro(importar(arquivo("mat.txt", sped(CNPJ_MATRIZ, "0"))));
        igual("100000.00", m.get("vendas"));
        igual("18120.00", m.get("icms"));
    }

    @Test
    void mesmoSpedDuasVezesContaUmaVez() {
        DadosProjecao d = importar(arquivo("mat.txt", sped(CNPJ_MATRIZ, "0")), arquivo("copia.txt", sped(CNPJ_MATRIZ, "0")));
        Map<String, Object> m = janeiro(d);
        igual("100000.00", m.get("vendas"));
        igual("18120.00", m.get("icms"));
        assertTrue(d.arquivos.get("copia.txt").startsWith("Ignorado: mesma escrituração de mat.txt"), d.arquivos.toString());
        assertTrue(d.avisos.stream().anyMatch(a -> a.startsWith("copia.txt:")), d.avisos.toString());
    }

    @Test
    void retificadoraSubstituiAOriginalEmQualquerOrdem() {
        String retificada = sped(CNPJ_MATRIZ, "1").replace("100000,00|100000,00|18000,00", "120000,00|120000,00|21600,00")
                .replace("|C100|1|0|CLI001|55|00|1|10101||10012026|10012026|100000,00|", "|C100|1|0|CLI001|55|00|1|10101||10012026|10012026|120000,00|");
        for (boolean retificadoraPrimeiro : new boolean[] { false, true }) {
            MultipartFile orig = arquivo("original.txt", sped(CNPJ_MATRIZ, "0"));
            MultipartFile ret = arquivo("retificadora.txt", retificada);
            DadosProjecao d = retificadoraPrimeiro ? importar(ret, orig) : importar(orig, ret);
            igual("120000.00", janeiro(d).get("vendas"));
            assertEquals("Ignorado: substituído pela retificadora retificadora.txt", d.arquivos.get("original.txt"));
        }
    }

    @Test
    void icmsDaMatrizEDaFilialSoma() {
        Map<String, Object> m = janeiro(importar(arquivo("mat.txt", sped(CNPJ_MATRIZ, "0")), arquivo("fil.txt", sped(CNPJ_FILIAL, "0"))));
        igual("200000.00", m.get("vendas"));
        igual("36240.00", m.get("icms"));
        igual("36240.00", m.get("icmsProprio"));
    }

    @Test
    void spedDentroDoZipLidoDoDiscoEApagadoNoFim() throws IOException {
        ByteArrayOutputStream zip = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(zip)) {
            z.putNextEntry(new ZipEntry("escrituracoes/mat.txt"));
            z.write(sped(CNPJ_MATRIZ, "0").getBytes(StandardCharsets.ISO_8859_1));
            z.putNextEntry(new ZipEntry("escrituracoes/fil.txt"));
            z.write(sped(CNPJ_FILIAL, "0").getBytes(StandardCharsets.ISO_8859_1));
        }
        Path tmp = Path.of(System.getProperty("java.io.tmpdir"));
        long antes = temporarios(tmp);
        DadosProjecao d = importar(new MockMultipartFile("arquivos", "speds.zip", "application/zip", zip.toByteArray()),
                // o mesmo SPED da matriz também solto: conta uma vez
                arquivo("mat-solto.txt", sped(CNPJ_MATRIZ, "0")));
        Map<String, Object> m = janeiro(d);
        igual("200000.00", m.get("vendas"));
        igual("36240.00", m.get("icms"));
        assertEquals("ZIP com 2 arquivo(s)", d.arquivos.get("speds.zip"));
        assertEquals(antes, temporarios(tmp), "os temporários do ZIP são apagados ao fim da leitura");
    }

    private static long temporarios(Path dir) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(p -> p.getFileName().toString().startsWith("hub-projecao-")).count();
        }
    }

    @Test
    void cabecalhoDoRegistro0000() {
        ImportacaoProjecao.Cabecalho icms = ImportacaoProjecao.cabecalho("SPED",
                "|0000|019|1|01012026|31012026|EMPRESA|" + CNPJ_MATRIZ + "||SP|1|3550308|||A|1|");
        assertEquals(CNPJ_MATRIZ, icms.cnpj());
        assertTrue(icms.retificadora());
        assertEquals("EFD ICMS/IPI|" + CNPJ_MATRIZ + "|01012026-31012026", icms.escrituracao());

        ImportacaoProjecao.Cabecalho contrib = ImportacaoProjecao.cabecalho("SPED",
                "|0000|006|0|0||01012026|31012026|EMPRESA|" + CNPJ_MATRIZ + "|SP|3550308||00|1|");
        assertEquals(CNPJ_MATRIZ, contrib.cnpj());
        assertFalse(contrib.retificadora());
        assertTrue(contrib.escrituracao().startsWith("EFD Contribuições|"));

        // CNPJ alfanumérico (julho de 2026 em diante)
        ImportacaoProjecao.Cabecalho alfa = ImportacaoProjecao.cabecalho("SPED",
                "|0000|019|0|01012026|31012026|EMPRESA|12ABC34501DE35||SP|1|3550308|||A|1|");
        assertEquals("12ABC34501DE35", alfa.cnpj());

        ImportacaoProjecao.Cabecalho ecf = ImportacaoProjecao.cabecalho("ECF",
                "|0000|LECF|0011|" + CNPJ_MATRIZ + "|EMPRESA|0|0|||01012025|31122025|S|123|1|");
        assertTrue(ecf.retificadora());
        assertNull(ImportacaoProjecao.cabecalho("SPED", "|0000|019|0|01012026|31012026|PRODUTOR|||SP|"), "sem CNPJ");
    }
}
