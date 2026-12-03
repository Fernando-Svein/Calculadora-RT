package br.com.escritorio.hubfiscal.importacao;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import br.com.escritorio.hubfiscal.importacao.ImportacaoService.Importacao;
import br.com.escritorio.hubfiscal.importacao.SpedParser.ResultadoSped;

/**
 * Importação de lotes: notas repetidas, notas canceladas por evento, arquivos incompletos e valores fora do leiaute
 * (casos encontrados na auditoria com arquivos reais e corrompidos).
 */
class ImportacaoTest {

    private final ImportacaoService servico = new ImportacaoService();

    static String chave(int n) {
        return String.format("35261112345678000195550010%09d1%08d", n, n);
    }

    static byte[] nfe(int n, String cStat) {
        String c = chave(n);
        return ("<?xml version=\"1.0\" encoding=\"UTF-8\"?><nfeProc xmlns=\"http://www.portalfiscal.inf.br/nfe\" versao=\"4.00\">"
                + "<NFe><infNFe Id=\"NFe" + c + "\" versao=\"4.00\"><ide><mod>55</mod><nNF>" + n + "</nNF>"
                + "<dhEmi>2026-11-10T10:00:00-03:00</dhEmi><tpNF>1</tpNF><cMunFG>3550308</cMunFG></ide>"
                + "<emit><CNPJ>12345678000195</CNPJ><xNome>Emitente</xNome><enderEmit><UF>SP</UF></enderEmit><CRT>3</CRT></emit>"
                + "<det nItem=\"1\"><prod><cProd>P1</cProd><xProd>Parafuso</xProd><NCM>73181500</NCM><CFOP>5102</CFOP>"
                + "<uCom>UN</uCom><qCom>1</qCom><vProd>100.00</vProd></prod><imposto><IBSCBS><CST>000</CST>"
                + "<cClassTrib>000001</cClassTrib></IBSCBS></imposto></det></infNFe></NFe>"
                + "<protNFe><infProt><chNFe>" + c + "</chNFe><cStat>" + cStat + "</cStat></infProt></protNFe></nfeProc>")
                .getBytes(StandardCharsets.UTF_8);
    }

    static byte[] eventoCancelamento(int n, String cStatRetorno) {
        String c = chave(n);
        return ("<?xml version=\"1.0\"?><procEventoNFe xmlns=\"http://www.portalfiscal.inf.br/nfe\" versao=\"1.00\">"
                + "<evento versao=\"1.00\"><infEvento Id=\"ID110111" + c + "01\"><chNFe>" + c + "</chNFe>"
                + "<tpEvento>110111</tpEvento><nSeqEvento>1</nSeqEvento></infEvento></evento>"
                + "<retEvento versao=\"1.00\"><infEvento><cStat>" + cStatRetorno + "</cStat><tpEvento>110111</tpEvento>"
                + "<chNFe>" + c + "</chNFe></infEvento></retEvento></procEventoNFe>").getBytes(StandardCharsets.UTF_8);
    }

    static byte[] zip(String[] nomes, byte[]... conteudos) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(b)) {
            for (int i = 0; i < nomes.length; i++) {
                z.putNextEntry(new ZipEntry(nomes[i]));
                z.write(conteudos[i]);
                z.closeEntry();
            }
        }
        return b.toByteArray();
    }

    static MultipartFile arquivo(String nome, byte[] conteudo) {
        return new MockMultipartFile("arquivos", nome, "application/octet-stream", conteudo);
    }

    static String sped(String valor, boolean comEncerramento) {
        return "|0000|020|0|01112026|30112026|EMPRESA TESTE|12345678000195||SP|1||3550308|||A|1|\r\n"
                + "|0200|P1|PARAFUSO||||00|73181500||||0||\r\n"
                + "|C100|1|0|11222333000181|55|00|1|1|" + chave(99) + "|10112026|10112026|" + valor + "|0|\r\n"
                + "|C170|1|P1||1|UN|" + valor + "|0|0|000|5102||0|\r\n"
                + (comEncerramento ? "|9999|5|\r\n" : "");
    }

    @Test
    void notaRepetidaContaUmaVezSo() {
        Importacao imp = servico.importar(List.of(arquivo("a.xml", nfe(1, "100")), arquivo("b.xml", nfe(1, "100")),
                arquivo("c.xml", nfe(2, "100"))));
        assertEquals(2, imp.documentos.size(), "a mesma chave enviada duas vezes vira um documento só");
        assertTrue(imp.arquivos.get("b.xml").startsWith("Nota repetida"), imp.arquivos.toString());
        VendasPorNcm.Resumo v = VendasPorNcm.calcular(imp, c -> null);
        assertEquals(0, new BigDecimal("200.00").compareTo(v.valorLiquido()), "R$ 200,00 (antes contava R$ 300,00)");
    }

    @Test
    void eventoDeCancelamentoHomologadoTiraANotaDasVendas() {
        Importacao imp = servico.importar(List.of(arquivo("n1.xml", nfe(1, "100")), arquivo("n2.xml", nfe(2, "100")),
                arquivo("canc.xml", eventoCancelamento(2, "135"))));
        DocumentoFiscal n2 = imp.documentos.stream().filter(d -> d.chave.equals(chave(2))).findFirst().orElseThrow();
        assertNotNull(n2.situacao, "a nota com evento de cancelamento fica marcada (não é auditada)");
        assertTrue(n2.situacao.contains("cancelada"), n2.situacao);
        VendasPorNcm.Resumo v = VendasPorNcm.calcular(imp, c -> null);
        assertEquals(0, new BigDecimal("100.00").compareTo(v.valorLiquido()), "só a nota não cancelada é venda");
        assertTrue(imp.avisos.stream().anyMatch(a -> a.contains("cancelamento")), imp.avisos.toString());
    }

    @Test
    void eventoSemHomologacaoNaoCancela() {
        Importacao imp = servico.importar(List.of(arquivo("n1.xml", nfe(1, "100")),
                arquivo("canc.xml", eventoCancelamento(1, "573")))); // 573 = rejeição: duplicidade de evento
        assertNull(imp.documentos.get(0).situacao, "evento rejeitado pela SEFAZ não cancela a nota");
    }

    @Test
    void cancelamentoDentroDoZipEDeNotaForaDoLote() throws IOException {
        byte[] z = zip(new String[] { "n1.xml", "canc1.xml", "canc9.xml" }, nfe(1, "100"), eventoCancelamento(1, "135"),
                eventoCancelamento(9, "135"));
        Importacao imp = servico.importar(List.of(arquivo("lote.zip", z)));
        assertNotNull(imp.documentos.get(0).situacao);
        assertTrue(imp.avisos.stream().anyMatch(a -> a.contains("não estão entre os arquivos enviados")), imp.avisos.toString());
    }

    @Test
    void zipCortadoAvisaEAproveitaOQueFoiLido() throws IOException {
        byte[] z = zip(new String[] { "n1.xml", "n2.xml" }, nfe(1, "100"), nfe(2, "100"));
        byte[] cortado = Arrays.copyOf(z, z.length * 2 / 3); // corta no meio do segundo arquivo
        Importacao imp = servico.importar(List.of(arquivo("cortado.zip", cortado)));
        assertEquals(1, imp.documentos.size());
        assertTrue(imp.avisos.stream().anyMatch(a -> a.contains("ZIP incompleto ou corrompido")), imp.avisos.toString());
    }

    @Test
    void zipDoWindowsComSubpastasAcentuadas() throws IOException {
        // "Enviar para → Pasta compactada" grava os nomes em CP850, sem a marca de UTF-8; antes nenhum XML era lido
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(b, java.nio.charset.Charset.forName("IBM850"))) {
            z.putNextEntry(new ZipEntry("NOTAS SAÍDAS/"));
            z.closeEntry();
            z.putNextEntry(new ZipEntry("NOTAS SAÍDAS/Março/n1.xml"));
            z.write(nfe(1, "100"));
            z.closeEntry();
            z.putNextEntry(new ZipEntry("NOTAS SAÍDAS/Março/Devoluções/n2.xml"));
            z.write(nfe(2, "100"));
            z.closeEntry();
        }
        Importacao imp = servico.importar(List.of(arquivo("saidas.zip", b.toByteArray())));
        assertEquals(2, imp.documentos.size(), imp.arquivos + " " + imp.avisos);
        assertTrue(imp.arquivos.containsKey("saidas.zip/NOTAS SAÍDAS/Março/Devoluções/n2.xml"), imp.arquivos.toString());
        assertTrue(imp.avisos.isEmpty(), imp.avisos.toString());
        // ZIP com nomes em UTF-8 (7-Zip, WinRAR, Mac) e subpastas continua lido
        Importacao utf8 = servico.importar(List.of(arquivo("u.zip",
                zip(new String[] { "Saídas/Março/n3.xml", "Saídas/Abril/sub/n4.xml" }, nfe(3, "100"), nfe(4, "100")))));
        assertEquals(2, utf8.documentos.size(), utf8.arquivos.toString());
        assertTrue(utf8.arquivos.containsKey("u.zip/Saídas/Março/n3.xml"), utf8.arquivos.toString());
    }

    /**
     * RAR4 sem compressão ("store"), montado byte a byte: o 7-Zip lê RAR mas não cria, e assim o teste não depende de
     * um binário no repositório. Nomes com "/" e sistema de origem Unix.
     */
    static byte[] rar(String[] nomes, byte[]... conteudos) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.writeBytes(new byte[] { 'R', 'a', 'r', '!', 0x1A, 0x07, 0x00 });
        java.nio.ByteBuffer main = java.nio.ByteBuffer.allocate(13).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        main.putShort((short) 0).put((byte) 0x73).putShort((short) 0).putShort((short) 13).putShort((short) 0).putInt(0);
        b.writeBytes(comCrc(main.array()));
        for (int i = 0; i < nomes.length; i++) {
            byte[] nome = nomes[i].getBytes(StandardCharsets.US_ASCII);
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(conteudos[i]);
            java.nio.ByteBuffer h = java.nio.ByteBuffer.allocate(32 + nome.length).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            h.putShort((short) 0).put((byte) 0x74).putShort((short) 0x8000).putShort((short) (32 + nome.length))
                    .putInt(conteudos[i].length).putInt(conteudos[i].length).put((byte) 3).putInt((int) crc.getValue())
                    .putInt(0x5B820000).put((byte) 20).put((byte) 0x30).putShort((short) nome.length).putInt(0x81A4)
                    .put(nome);
            b.writeBytes(comCrc(h.array()));
            b.writeBytes(conteudos[i]);
        }
        java.nio.ByteBuffer fim = java.nio.ByteBuffer.allocate(7).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        fim.putShort((short) 0).put((byte) 0x7B).putShort((short) 0x4000).putShort((short) 7);
        b.writeBytes(comCrc(fim.array()));
        return b.toByteArray();
    }

    private static byte[] comCrc(byte[] cabecalho) {
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(cabecalho, 2, cabecalho.length - 2);
        cabecalho[0] = (byte) crc.getValue();
        cabecalho[1] = (byte) (crc.getValue() >> 8);
        return cabecalho;
    }

    @Test
    void rarComSubpastasSoltoOuDentroDoZip() throws IOException {
        org.junit.jupiter.api.Assumptions.assumeTrue(ExtratorRar.disponivel(), "sem 7-Zip/bsdtar nesta máquina");
        byte[] r = rar(new String[] { "Saidas/Marco/n1.xml", "Saidas/n2.xml", "leia-me.txt" }, nfe(1, "100"),
                nfe(2, "100"), "nada".getBytes(StandardCharsets.US_ASCII));
        assertTrue(ExtratorRar.pareceRar(r));
        Importacao imp = servico.importar(List.of(arquivo("notas.rar", r)));
        assertEquals(2, imp.documentos.size(), imp.arquivos + " " + imp.avisos);
        assertEquals("RAR com 3 arquivo(s)", imp.arquivos.get("notas.rar"), imp.arquivos.toString());
        assertTrue(imp.arquivos.containsKey("notas.rar/Saidas/Marco/n1.xml"), imp.arquivos.toString());
        assertTrue(imp.avisos.isEmpty(), imp.avisos.toString());
        // RAR dentro de um ZIP
        Importacao noZip = servico.importar(List.of(arquivo("lote.zip", zip(new String[] { "pasta/notas.rar" }, r))));
        assertEquals(2, noZip.documentos.size(), noZip.arquivos + " " + noZip.avisos);
        // RAR danificado: avisa em vez de falhar o lote inteiro
        byte[] ruim = Arrays.copyOf(r, 40);
        Importacao danificado = servico.importar(List.of(arquivo("ruim.rar", ruim), arquivo("n3.xml", nfe(3, "100"))));
        assertEquals(1, danificado.documentos.size());
        assertTrue(danificado.avisos.stream().anyMatch(a -> a.startsWith("ruim.rar: ")), danificado.avisos.toString());
    }

    @Test
    void spedSemRegistro9999Avisa() {
        ResultadoSped s = SpedParser.ler(sped("100,50", false).getBytes(StandardCharsets.ISO_8859_1));
        assertEquals(1, s.movimentos().size());
        assertTrue(s.avisos().stream().anyMatch(a -> a.contains("9999")), s.avisos().toString());
        assertTrue(SpedParser.ler(sped("100,50", true).getBytes(StandardCharsets.ISO_8859_1)).avisos().isEmpty());
    }

    @Test
    void spedComPontoDecimalNaoViraValorCemVezesMaior() {
        ResultadoSped s = SpedParser.ler(sped("100.50", true).getBytes(StandardCharsets.ISO_8859_1));
        assertNull(s.movimentos().get(0).valor, "antes: 10050 (cem vezes maior), sem aviso");
        assertTrue(s.avisos().stream().anyMatch(a -> a.contains("ponto decimal")), s.avisos().toString());
        ResultadoSped ok = SpedParser.ler(sped("1.234,56", true).getBytes(StandardCharsets.ISO_8859_1));
        assertEquals(new BigDecimal("1234.56"), ok.movimentos().get(0).valor, "ponto de milhar com vírgula decimal continua aceito");
    }

    @Test
    void spedEnviadoDiretoELidoEmFluxoIgualAoDoZip() throws IOException {
        byte[] sped = LeitoresTest.recurso("sped-classificacao.txt");
        Importacao direto = servico.importar(List.of(arquivo("s.txt", sped)));
        Importacao noZip = servico.importar(List.of(arquivo("s.zip", zip(new String[] { "s.txt" }, sped))));
        assertEquals(noZip.speds.get(0).cadastro().size(), direto.speds.get(0).cadastro().size());
        assertEquals(noZip.speds.get(0).movimentos().size(), direto.speds.get(0).movimentos().size());
        assertEquals(noZip.speds.get(0).nome(), direto.speds.get(0).nome());
    }

    @Test
    void spedUtf8ComBomEIso88591ComAcento() {
        String texto = sped("100,50", true).replace("EMPRESA TESTE", "AÇÚCAR & CIA");
        byte[] utf8 = (new String(new char[] { '﻿' }) + texto).getBytes(StandardCharsets.UTF_8);
        assertEquals("AÇÚCAR & CIA", SpedParser.ler(utf8).nome());
        assertEquals("AÇÚCAR & CIA", SpedParser.ler(texto.getBytes(StandardCharsets.ISO_8859_1)).nome());
    }
}
