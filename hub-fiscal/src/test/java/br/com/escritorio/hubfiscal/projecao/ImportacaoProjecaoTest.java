package br.com.escritorio.hubfiscal.projecao;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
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

import br.com.escritorio.hubfiscal.config.ErroHandler.ErroNegocio;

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

    /** NF-e de venda emitida pelo estabelecimento (com o endereço dele), de 1.000,00. */
    private static MultipartFile nfeEmitida(String nome, int numero, String cnpj, String uf, String cUf, String cMun) {
        String chave = cUf + "2601" + cnpj + "55001" + String.format("%09d", numero) + "1" + String.format("%08d", numero);
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><nfeProc xmlns=\"http://www.portalfiscal.inf.br/nfe\" versao=\"4.00\">"
                + "<NFe><infNFe Id=\"NFe" + chave + "\" versao=\"4.00\"><ide><cUF>" + cUf + "</cUF><mod>55</mod><nNF>" + numero
                + "</nNF><dhEmi>2026-01-10T10:00:00-03:00</dhEmi><tpNF>1</tpNF><cMunFG>" + cMun + "</cMunFG></ide>"
                + "<emit><CNPJ>" + cnpj + "</CNPJ><xNome>EMPRESA EXEMPLO LTDA</xNome><enderEmit><cMun>" + cMun + "</cMun><UF>" + uf
                + "</UF></enderEmit><CRT>3</CRT></emit><dest><CNPJ>99888777000166</CNPJ><xNome>Cliente</xNome></dest>"
                + "<det nItem=\"1\"><prod><cProd>P1</cProd><xProd>Produto</xProd><NCM>30049099</NCM><CFOP>5102</CFOP>"
                + "<uCom>UN</uCom><qCom>1</qCom><vProd>1000.00</vProd></prod><imposto><ICMS><ICMS00><vICMS>0</vICMS></ICMS00></ICMS>"
                + "</imposto></det></infNFe></NFe><protNFe><infProt><chNFe>" + chave + "</chNFe><cStat>100</cStat></infProt>"
                + "</protNFe></nfeProc>";
        return new MockMultipartFile("arquivos", nome, "application/xml", xml.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void matrizEFilialEmUfsDiferentesMostraAMatrizEmQualquerOrdem() {
        // a filial (PA) vem primeiro no envio: antes a projeção mostrava a filial e calculava com o município dela
        DadosProjecao d = importar(nfeEmitida("filial.xml", 1, CNPJ_FILIAL, "PA", "15", "1501402"),
                nfeEmitida("matriz-1.xml", 2, CNPJ_MATRIZ, "AP", "16", "1600303"),
                nfeEmitida("matriz-2.xml", 3, CNPJ_MATRIZ, "AP", "16", "1600303"));
        assertEquals(CNPJ_MATRIZ, d.empresaCnpj);
        assertEquals("AP", d.uf);
        assertEquals(1600303, d.municipio);
        igual("3000.00", janeiro(d).get("vendas")); // as três notas somam
        assertEquals(2, d.estabelecimentos.size());
        assertEquals(1, d.estabelecimentos.get(CNPJ_FILIAL).notasEmitidas);
        assertEquals("PA", d.estabelecimentos.get(CNPJ_FILIAL).uf);
        assertTrue(d.avisos.stream().anyMatch(a -> a.contains("UFs diferentes")), d.avisos.toString());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> estab = (List<Map<String, Object>>) ProjecaoController.resumo(d).get("estabelecimentos");
        assertEquals(Boolean.TRUE, estab.get(0).get("matriz"), "a matriz vem primeiro na tela");

        // só filiais: a que tem mais notas
        DadosProjecao f = importar(nfeEmitida("f2.xml", 4, "11222333000343", "PA", "15", "1501402"),
                nfeEmitida("f1a.xml", 5, CNPJ_FILIAL, "AP", "16", "1600303"), nfeEmitida("f1b.xml", 6, CNPJ_FILIAL, "AP", "16", "1600303"));
        assertEquals(CNPJ_FILIAL, f.empresaCnpj);
        assertEquals(1600303, f.municipio);
    }

    /** NF-e emitida pela matriz com PIS e Cofins destacados: tpNF 1 venda, tpNF 0 entrada (devolução de venda). */
    private static MultipartFile nfeComPis(String nome, int numero, int tpNF, String cfop, String valor, String pPis, String pCofins) {
        BigDecimal v = new BigDecimal(valor);
        BigDecimal vPis = v.multiply(new BigDecimal(pPis)).movePointLeft(2).setScale(2, java.math.RoundingMode.HALF_EVEN);
        BigDecimal vCof = v.multiply(new BigDecimal(pCofins)).movePointLeft(2).setScale(2, java.math.RoundingMode.HALF_EVEN);
        String chave = "16" + "2601" + CNPJ_MATRIZ + "55001" + String.format("%09d", numero) + "1" + String.format("%08d", numero);
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><nfeProc xmlns=\"http://www.portalfiscal.inf.br/nfe\" versao=\"4.00\">"
                + "<NFe><infNFe Id=\"NFe" + chave + "\" versao=\"4.00\"><ide><cUF>16</cUF><mod>55</mod><nNF>" + numero
                + "</nNF><dhEmi>2026-01-10T10:00:00-03:00</dhEmi><tpNF>" + tpNF + "</tpNF><cMunFG>1600303</cMunFG></ide>"
                + "<emit><CNPJ>" + CNPJ_MATRIZ + "</CNPJ><xNome>EMPRESA EXEMPLO LTDA</xNome><enderEmit><cMun>1600303</cMun><UF>AP"
                + "</UF></enderEmit><CRT>3</CRT></emit><dest><CNPJ>99888777000166</CNPJ><xNome>Cliente</xNome></dest>"
                + "<det nItem=\"1\"><prod><cProd>P1</cProd><xProd>Produto</xProd><NCM>30049099</NCM><CFOP>" + cfop + "</CFOP>"
                + "<uCom>UN</uCom><qCom>1</qCom><vProd>" + valor + "</vProd></prod><imposto><ICMS><ICMS00><vICMS>0</vICMS></ICMS00></ICMS>"
                + "<PIS><PISAliq><CST>01</CST><vBC>" + valor + "</vBC><pPIS>" + pPis + "</pPIS><vPIS>" + vPis + "</vPIS></PISAliq></PIS>"
                + "<COFINS><COFINSAliq><CST>01</CST><vBC>" + valor + "</vBC><pCOFINS>" + pCofins + "</pCOFINS><vCOFINS>" + vCof
                + "</vCOFINS></COFINSAliq></COFINS>"
                + "</imposto></det></infNFe></NFe><protNFe><infProt><chNFe>" + chave + "</chNFe><cStat>100</cStat></infProt>"
                + "</protNFe></nfeProc>";
        return new MockMultipartFile("arquivos", nome, "application/xml", xml.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void semEfdContribuicoesNoCumulativoPisECofinsVemDasNotas() {
        // venda de 1.000 (PIS 6,50; Cofins 30,00) e devolução de 200: estorno de 0,65% e 3% sobre 200
        DadosProjecao d = importar(nfeComPis("venda.xml", 1, 1, "5102", "1000.00", "0.6500", "3.0000"),
                nfeComPis("devolucao.xml", 2, 0, "1202", "200.00", "0.6500", "3.0000"));
        assertEquals("2", d.incidenciaPelasNotas());
        Map<String, Object> m = janeiro(d);
        igual("5.20", m.get("pis"));
        igual("24.00", m.get("cofins"));
        assertEquals("notas", m.get("pisCofinsOrigem"));
        assertTrue(d.avisos.stream().anyMatch(a -> a.contains("regime cumulativo")), d.avisos.toString());
    }

    @Test
    void semEfdContribuicoesNoNaoCumulativoODestacadoEhSoReferencia() {
        DadosProjecao d = importar(nfeComPis("venda.xml", 1, 1, "5102", "1000.00", "1.6500", "7.6000"));
        assertEquals("1", d.incidenciaPelasNotas());
        Map<String, Object> m = janeiro(d);
        assertNull(m.get("pis"), "no não cumulativo o destacado não desconta os créditos: o campo fica vazio");
        igual("16.50", m.get("pisNotas"));
        igual("76.00", m.get("cofinsNotas"));
        assertTrue(d.avisos.stream().anyMatch(a -> a.contains("não cumulativo")), d.avisos.toString());
    }

    /** NF-e de venda (CFOP 5102, 500,00) de {@code emitente} para {@code destinatario}, ambos no Amapá. */
    private static MultipartFile nfe(String nome, int numero, String emitente, String destinatario) {
        String chave = "16" + "2601" + emitente + "55001" + String.format("%09d", numero) + "1" + String.format("%08d", numero);
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><nfeProc xmlns=\"http://www.portalfiscal.inf.br/nfe\" versao=\"4.00\">"
                + "<NFe><infNFe Id=\"NFe" + chave + "\" versao=\"4.00\"><ide><cUF>16</cUF><mod>55</mod><nNF>" + numero
                + "</nNF><dhEmi>2026-01-10T10:00:00-03:00</dhEmi><tpNF>1</tpNF><cMunFG>1600303</cMunFG></ide>"
                + "<emit><CNPJ>" + emitente + "</CNPJ><xNome>EMITENTE " + emitente + "</xNome><enderEmit><cMun>1600303</cMun><UF>AP"
                + "</UF></enderEmit><CRT>3</CRT></emit><dest><CNPJ>" + destinatario + "</CNPJ><xNome>Destinatario</xNome></dest>"
                + "<det nItem=\"1\"><prod><cProd>P1</cProd><xProd>Produto</xProd><NCM>30049099</NCM><CFOP>5102</CFOP>"
                + "<uCom>UN</uCom><qCom>1</qCom><vProd>500.00</vProd></prod><imposto><ICMS><ICMS00><vICMS>0</vICMS></ICMS00></ICMS>"
                + "</imposto></det></infNFe></NFe><protNFe><infProt><chNFe>" + chave + "</chNFe><cStat>100</cStat></infProt>"
                + "</protNFe></nfeProc>";
        return new MockMultipartFile("arquivos", nome, "application/xml", xml.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void empresaSaiDasNotasDeSaidaEAsDeEntradaViramCompras() {
        String fornecedor = "44555666000177";
        String cliente = "99888777000166";
        // 1 venda da empresa e 3 compras do mesmo fornecedor: o fornecedor emitiu mais, mas não está em todas as notas
        DadosProjecao d = importar(nfe("saida.xml", 1, CNPJ_MATRIZ, cliente), nfe("entrada-1.xml", 2, fornecedor, CNPJ_MATRIZ),
                nfe("entrada-2.xml", 3, fornecedor, CNPJ_MATRIZ), nfe("entrada-3.xml", 4, fornecedor, CNPJ_MATRIZ));
        assertEquals(CNPJ_MATRIZ, d.empresaCnpj);
        Map<String, Object> m = janeiro(d);
        igual("500.00", m.get("vendas"));
        igual("1500.00", m.get("compras"));
        assertEquals(1, d.estabelecimentos.get(CNPJ_MATRIZ).notasEmitidas);
        assertEquals(3, d.estabelecimentos.get(CNPJ_MATRIZ).notasRecebidas);
        assertEquals(0, d.notasDeTerceiros);

        // nota de outra empresa (nem emitente nem destinatária) fica de fora
        DadosProjecao t = importar(nfe("saida.xml", 1, CNPJ_MATRIZ, cliente), nfe("saida-2.xml", 5, CNPJ_MATRIZ, cliente),
                nfe("outra.xml", 6, fornecedor, "55666777000188"));
        assertEquals(CNPJ_MATRIZ, t.empresaCnpj);
        assertEquals(1, t.notasDeTerceiros);
        assertTrue(t.avisos.stream().anyMatch(a -> a.contains("Nenhum XML de entrada")), t.avisos.toString());
    }

    @Test
    void envioComDuasEmpresasSeparaOsDadosDeCadaUma() {
        String outra = "44555666000177";
        String cliente = "99888777000166";
        List<MultipartFile> arquivos = List.of(arquivo("a.txt", sped(CNPJ_MATRIZ, "0")), arquivo("b.txt", sped(outra, "0")),
                nfe("a-para-b.xml", 1, CNPJ_MATRIZ, outra), nfe("b-para-cliente.xml", 2, outra, cliente));

        List<DadosProjecao> empresas = new ImportacaoProjecao().importarEmpresas(arquivos, null);
        assertEquals(2, empresas.size());
        DadosProjecao a = empresas.get(0);
        DadosProjecao b = empresas.get(1);
        assertEquals(CNPJ_MATRIZ, a.empresaCnpj);
        assertEquals(outra, b.empresaCnpj);

        // A: o SPED dela e a venda para B; a nota de B para o cliente não é dela nem "entre terceiros"
        igual("100500.00", janeiro(a).get("vendas"));
        igual("18120.00", janeiro(a).get("icms"));
        assertEquals(0, a.notasDeTerceiros);
        assertTrue(a.arquivos.get("b.txt").startsWith("Escrituração de outra empresa do envio"), a.arquivos.toString());
        assertTrue(a.avisos.stream().anyMatch(x -> x.startsWith("O envio tem arquivos de 2 empresas")), a.avisos.toString());

        // B: o SPED dela, a venda ao cliente e a compra de A (a mesma nota é venda de A e compra de B)
        igual("100500.00", janeiro(b).get("vendas"));
        igual("500.00", janeiro(b).get("compras"));
        igual("18120.00", janeiro(b).get("icms"));

        // a importação de uma empresa só continua recusando o envio misturado
        assertThrows(ErroNegocio.class, () -> new ImportacaoProjecao().importar(arquivos, null));
    }

    /** Outra empresa (CNPJ válido, para o leitor de PDF reconhecer). */
    private static final String OUTRA = "44555666000181";
    private static final String CLIENTE = "99888777000166";

    @Test
    void notasDeDuasEmpresasSemEscrituracaoViramEscolha() {
        // antes: a empresa de mais notas virava o estudo e as notas da outra caíam como "entre terceiros", sem pergunta
        List<MultipartFile> arquivos = List.of(nfe("a1.xml", 1, CNPJ_MATRIZ, CLIENTE), nfe("a2.xml", 2, CNPJ_MATRIZ, CLIENTE),
                nfe("a3.xml", 3, CNPJ_MATRIZ, CLIENTE), nfe("a4.xml", 4, CNPJ_MATRIZ, CLIENTE),
                nfe("b1.xml", 5, OUTRA, "77666555000144"), nfe("b2.xml", 6, OUTRA, "77666555000144"), nfe("b3.xml", 7, OUTRA, "77666555000144"));
        List<DadosProjecao> empresas = new ImportacaoProjecao().importarEmpresas(arquivos, null);
        assertEquals(2, empresas.size());
        assertEquals(CNPJ_MATRIZ, empresas.get(0).empresaCnpj);
        assertEquals(OUTRA, empresas.get(1).empresaCnpj);
        igual("2000.00", janeiro(empresas.get(0)).get("vendas"));
        igual("1500.00", janeiro(empresas.get(1)).get("vendas"));
        assertEquals(0, empresas.get(0).notasDeTerceiros);
        assertThrows(ErroNegocio.class, () -> new ImportacaoProjecao().importar(arquivos, null));
    }

    @Test
    void spedDeUmaEmpresaENotasDeOutraViramEscolha() {
        List<MultipartFile> arquivos = List.of(arquivo("a.txt", sped(CNPJ_MATRIZ, "0")),
                nfe("b1.xml", 5, OUTRA, CLIENTE), nfe("b2.xml", 6, OUTRA, CLIENTE), nfe("b3.xml", 7, CLIENTE, OUTRA));
        List<DadosProjecao> empresas = new ImportacaoProjecao().importarEmpresas(arquivos, null);
        assertEquals(2, empresas.size());
        DadosProjecao a = empresas.get(0);
        igual("100000.00", janeiro(a).get("vendas")); // só o SPED dela: as notas de B não entram
        assertTrue(a.arquivos.get("b1.xml").contains("de outra empresa do envio"), a.arquivos.toString());
        assertEquals(OUTRA, empresas.get(1).empresaCnpj);
        igual("1000.00", janeiro(empresas.get(1)).get("vendas"));
        igual("500.00", janeiro(empresas.get(1)).get("compras"));
    }

    /** PDF de texto simples, uma linha por item (balancete de teste). */
    private static MultipartFile pdf(String nome, String... linhas) {
        StringBuilder conteudo = new StringBuilder("BT /F1 10 Tf 50 750 Td ");
        for (String l : linhas) {
            conteudo.append('(').append(l).append(") Tj 0 -14 Td ");
        }
        conteudo.append("ET");
        String s = conteudo.toString();
        ByteArrayOutputStream p = new ByteArrayOutputStream();
        List<Integer> off = new java.util.ArrayList<>();
        p.writeBytes("%PDF-1.4\n".getBytes(StandardCharsets.ISO_8859_1));
        String[] objs = { "1 0 obj<</Type/Catalog/Pages 2 0 R>>endobj\n", "2 0 obj<</Type/Pages/Kids[3 0 R]/Count 1>>endobj\n",
                "3 0 obj<</Type/Page/Parent 2 0 R/MediaBox[0 0 612 792]/Contents 4 0 R/Resources<</Font<</F1<</Type/Font/Subtype/Type1/BaseFont/Helvetica>>>>>>>>endobj\n",
                "4 0 obj<</Length " + s.length() + ">>stream\n" + s + "\nendstream endobj\n" };
        for (String o : objs) {
            off.add(p.size());
            p.writeBytes(o.getBytes(StandardCharsets.ISO_8859_1));
        }
        int xref = p.size();
        StringBuilder sb = new StringBuilder("xref\n0 5\n0000000000 65535 f \n");
        off.forEach(o -> sb.append(String.format("%010d 00000 n \n", o)));
        sb.append("trailer<</Size 5/Root 1 0 R>>\nstartxref\n").append(xref).append("\n%%EOF\n");
        p.writeBytes(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
        return new MockMultipartFile("arquivos", nome, "application/pdf", p.toByteArray());
    }

    @Test
    void pdfContabilDeOutraEmpresaFicaForaDoEstudo() {
        MultipartFile daOutra = pdf("balancete-outra.pdf", "BALANCETE DE VERIFICACAO", "OUTRA EMPRESA LTDA - CNPJ: 44.555.666/0001-81",
                "Periodo: 01/01/2026 a 31/01/2026", "4.1.01 Despesas com aluguel 5.000,00");
        MultipartFile daEmpresa = pdf("balancete.pdf", "BALANCETE DE VERIFICACAO", "EMPRESA EXEMPLO LTDA - CNPJ 11.222.333/0001-81",
                "Periodo: 01/01/2026 a 31/01/2026", "4.1.01 Despesas com aluguel 3.000,00");
        DadosProjecao d = importar(arquivo("a.txt", sped(CNPJ_MATRIZ, "0")), daOutra, daEmpresa);
        assertTrue(d.arquivos.get("balancete-outra.pdf").startsWith("PDF de outra empresa (44.555.666/0001-81)"), d.arquivos.toString());
        assertTrue(d.arquivos.get("balancete.pdf").startsWith("PDF contábil"), d.arquivos.toString());
        assertTrue(d.contas.stream().noneMatch(c -> c.total().compareTo(new BigDecimal("5000.00")) == 0), "a conta do PDF da outra empresa não entra");
        assertTrue(d.avisos.stream().anyMatch(a -> a.contains("CNPJ de outra empresa")), d.avisos.toString());

        // PDF sem CNPJ, com uma empresa só no envio: continua entrando
        DadosProjecao s = importar(arquivo("a.txt", sped(CNPJ_MATRIZ, "0")),
                pdf("sem-cnpj.pdf", "BALANCETE", "Periodo: 01/01/2026 a 31/01/2026", "4.1.01 Despesas com aluguel 3.000,00"));
        assertTrue(s.arquivos.get("sem-cnpj.pdf").startsWith("PDF contábil"), s.arquivos.toString());
    }

    @Test
    void matrizQueSoTransmiteAEfdContribuicoesApareceSemMovimento() {
        String contribuicoes = String.join("\r\n",
                "|0000|006|0|||01012026|31012026|EMPRESA EXEMPLO LTDA|" + CNPJ_MATRIZ + "|SP|3550308||00|0|",
                "|0110|2|1|1||",
                "|9999|3|") + "\r\n";
        DadosProjecao d = importar(arquivo("contrib.txt", contribuicoes), arquivo("fil.txt", sped(CNPJ_FILIAL, "0")));
        DadosProjecao.Estabelecimento matriz = d.estabelecimentos.get(CNPJ_MATRIZ);
        DadosProjecao.Estabelecimento filial = d.estabelecimentos.get(CNPJ_FILIAL);
        assertEquals(Map.of("EFD Contribuições", 1), matriz.tiposEscrituracao);
        assertEquals(Map.of("EFD ICMS/IPI", 1), filial.tiposEscrituracao);
        assertTrue(matriz.semMovimento(), "a matriz só transmite a EFD Contribuições");
        assertFalse(filial.semMovimento(), "as vendas do SPED são da filial");
        assertTrue(d.avisos.stream().anyMatch(a -> a.startsWith("a matriz 11.222.333/0001-81 aparece só como quem transmite")),
                d.avisos.toString());
    }

    @Test
    void danfeEmPdfNoEnvioEIgnoradoSemAvisoDeBalancete() {
        String chave = "15260111222333000181550010000015121100015121";
        MultipartFile danfe = pdf("notas/" + chave + "-nfe.pdf", "DANFE", "DOCUMENTO AUXILIAR DA NOTA FISCAL ELETRONICA",
                "EMPRESA EXEMPLO LTDA CNPJ 11.222.333/0001-81", "VALOR TOTAL DA NOTA 1.234,56");
        MultipartFile semXml = pdf("outra-nota.pdf", "DANFE", "CHAVE DE ACESSO", "1526 0111 2223 3300 0181 5500 1000 0099 9911 0009 9999");
        MultipartFile balancete = pdf("balancete.pdf", "BALANCETE DE VERIFICACAO", "EMPRESA EXEMPLO LTDA - CNPJ 11.222.333/0001-81",
                "Periodo: 01/01/2026 a 31/01/2026", "4.1.01 Despesas com aluguel 3.000,00");
        DadosProjecao d = importar(arquivo("a.txt", sped(CNPJ_MATRIZ, "0")), danfe, semXml, balancete);
        assertTrue(d.arquivos.get("notas/" + chave + "-nfe.pdf").startsWith("DANFE (PDF da nota) – ignorado"), d.arquivos.toString());
        assertTrue(d.arquivos.get("outra-nota.pdf").contains("o XML desta nota não veio"), d.arquivos.toString());
        assertTrue(d.arquivos.get("balancete.pdf").startsWith("PDF contábil"), d.arquivos.toString());
        assertTrue(d.avisos.stream().noneMatch(a -> a.contains("nenhuma conta com valor")), d.avisos.toString());
        assertTrue(d.avisos.stream().anyMatch(a -> a.startsWith("2 PDF(s) de nota")), d.avisos.toString());
    }

    @Test
    void listaDeArquivosNaTelaTemLimiteEMostraPrimeiroOQuePedeAtencao() {
        Map<String, String> arquivos = new java.util.LinkedHashMap<>();
        for (int i = 0; i < 1500; i++) {
            arquivos.put("nfce/" + i + ".xml", "NFC-e nº " + i + " – emitida pela empresa, 1 item(ns)");
        }
        arquivos.put("nfce/cancelada.xml", "NFC-e nº 9 – cancelada por evento – fora da projeção");
        Map<String, String> tela = ProjecaoController.arquivosParaTela(arquivos);
        assertEquals(ProjecaoController.ARQUIVOS_NA_TELA, tela.size());
        assertEquals("nfce/cancelada.xml", tela.keySet().iterator().next(), "o que pede atenção vem primeiro");
        Map<String, String> poucos = Map.of("a.xml", "x");
        assertEquals(poucos, ProjecaoController.arquivosParaTela(poucos));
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
