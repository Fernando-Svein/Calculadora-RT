package br.com.escritorio.hubfiscal.projecao;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

/** A leitura dos XMLs em paralelo dá o mesmo resultado da leitura numa thread só (e mede o tempo das duas). */
class LeituraParalelaTest {

    private static final String EMPRESA = "11222333000181";

    static String nfe(int numero, String emitente, String destinatario, int itens) {
        String chave = "15" + "2601" + emitente + "55001" + String.format("%09d", numero) + "1" + String.format("%08d", numero);
        StringBuilder det = new StringBuilder();
        for (int i = 1; i <= itens; i++) {
            det.append("<det nItem=\"").append(i).append("\"><prod><cProd>P").append(i).append("</cProd><xProd>Produto ").append(i % 7)
                    .append("</xProd><NCM>3004909").append(i % 10).append("</NCM><CFOP>5102</CFOP><uCom>UN</uCom><qCom>1</qCom><vProd>")
                    .append(100 + i).append(".00</vProd></prod><imposto><ICMS><ICMS00><vICMS>0</vICMS></ICMS00></ICMS></imposto></det>");
        }
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><nfeProc xmlns=\"http://www.portalfiscal.inf.br/nfe\" versao=\"4.00\">"
                + "<NFe><infNFe Id=\"NFe" + chave + "\" versao=\"4.00\"><ide><cUF>15</cUF><mod>55</mod><nNF>" + numero
                + "</nNF><dhEmi>2026-0" + (1 + numero % 9) + "-10T10:00:00-03:00</dhEmi><tpNF>1</tpNF><cMunFG>1501402</cMunFG></ide>"
                + "<emit><CNPJ>" + emitente + "</CNPJ><xNome>EMPRESA EXEMPLO LTDA</xNome><enderEmit><cMun>1501402</cMun><UF>PA</UF>"
                + "</enderEmit><CRT>3</CRT></emit><dest><CNPJ>" + destinatario + "</CNPJ><xNome>Cliente</xNome></dest>" + det
                + "</infNFe></NFe><protNFe><infProt><chNFe>" + chave + "</chNFe><cStat>100</cStat></infProt></protNFe></nfeProc>";
    }

    static MultipartFile zip(int notas, int itens) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(b)) {
            for (int i = 1; i <= notas; i++) {
                z.putNextEntry(new ZipEntry("nfe/" + i + ".xml"));
                // notas repetidas (mesma chave) e algumas entre terceiros, para conferir a ordem do resultado
                int numero = i % 50 == 0 ? i - 1 : i;
                String emitente = i % 97 == 0 ? "55666777000190" : EMPRESA;
                z.write(nfe(numero, emitente, "99888777000166", itens).getBytes(StandardCharsets.UTF_8));
                z.closeEntry();
            }
            z.putNextEntry(new ZipEntry("nao-e-nota.xml"));
            z.write("<?xml version=\"1.0\"?><outro/>".getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
        }
        return new MockMultipartFile("arquivos", "notas.zip", "application/zip", b.toByteArray());
    }

    private static DadosProjecao ler(MultipartFile f, int threads) {
        int antes = ImportacaoProjecao.threadsXml;
        ImportacaoProjecao.threadsXml = threads;
        try {
            return new ImportacaoProjecao().importar(List.of(f), null);
        } finally {
            ImportacaoProjecao.threadsXml = antes;
        }
    }

    @Test
    void paraleloIgualAoSequencial() throws Exception {
        MultipartFile f = zip(600, 3);
        DadosProjecao um = ler(f, 1);
        DadosProjecao varios = ler(f, 4);
        assertEquals(ProjecaoController.resumo(um).get("meses").toString(), ProjecaoController.resumo(varios).get("meses").toString());
        assertEquals(um.arquivos, varios.arquivos);
        assertEquals(um.avisos, varios.avisos);
        assertEquals(um.documentosXml, varios.documentosXml);
        assertEquals(um.documentosDuplicados, varios.documentosDuplicados);
        assertEquals(um.notasDeTerceiros, varios.notasDeTerceiros);
    }

    @Test
    void medirTempo() throws Exception {
        if (System.getProperty("medir") == null) {
            return;
        }
        MultipartFile f = zip(20_000, 5);
        ler(f, Runtime.getRuntime().availableProcessors()); // aquece a JVM
        for (int t : new int[] { 1, Runtime.getRuntime().availableProcessors() }) {
            long ini = System.nanoTime();
            ler(f, t);
            System.out.println("MEDICAO threads=" + t + " " + (System.nanoTime() - ini) / 1_000_000 + " ms");
        }
    }
}
