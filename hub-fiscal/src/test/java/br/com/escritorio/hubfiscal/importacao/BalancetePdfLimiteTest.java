package br.com.escritorio.hubfiscal.importacao;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.DeflaterOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * PDF com uma página de texto enorme (auditoria de 30/11/2026: 4 MB que descompactavam em 1,5 GB prendiam uma vaga
 * da fila por 2 minutos): a leitura para no limite de caracteres da página e avisa.
 */
class BalancetePdfLimiteTest {

    /** PDF de uma página cujo conteúdo (compactado) mostra {@code repeticoes} vezes o texto "1.234,56". */
    private static byte[] pdf(int repeticoes) throws IOException {
        ByteArrayOutputStream comp = new ByteArrayOutputStream();
        try (DeflaterOutputStream d = new DeflaterOutputStream(comp)) {
            byte[] op = "BT /F1 12 Tf 10 10 Td (1.234,56) Tj ET\n".getBytes(StandardCharsets.US_ASCII);
            for (int i = 0; i < repeticoes; i++) {
                d.write(op);
            }
        }
        byte[] s = comp.toByteArray();
        ByteArrayOutputStream p = new ByteArrayOutputStream();
        List<Integer> off = new ArrayList<>();
        p.writeBytes("%PDF-1.4\n".getBytes(StandardCharsets.US_ASCII));
        String[] objs = { "1 0 obj<</Type/Catalog/Pages 2 0 R>>endobj\n", "2 0 obj<</Type/Pages/Kids[3 0 R]/Count 1>>endobj\n",
                "3 0 obj<</Type/Page/Parent 2 0 R/MediaBox[0 0 612 792]/Contents 4 0 R/Resources<</Font<</F1<</Type/Font/Subtype/Type1/BaseFont/Helvetica>>>>>>>>endobj\n" };
        for (String o : objs) {
            off.add(p.size());
            p.writeBytes(o.getBytes(StandardCharsets.US_ASCII));
        }
        off.add(p.size());
        p.writeBytes(("4 0 obj<</Length " + s.length + "/Filter/FlateDecode>>stream\n").getBytes(StandardCharsets.US_ASCII));
        p.writeBytes(s);
        p.writeBytes("\nendstream endobj\n".getBytes(StandardCharsets.US_ASCII));
        int xref = p.size();
        StringBuilder sb = new StringBuilder("xref\n0 5\n0000000000 65535 f \n");
        off.forEach(o -> sb.append(String.format("%010d 00000 n \n", o)));
        sb.append("trailer<</Size 5/Root 1 0 R>>\nstartxref\n").append(xref).append("\n%%EOF\n");
        p.writeBytes(sb.toString().getBytes(StandardCharsets.US_ASCII));
        return p.toByteArray();
    }

    @Test
    void paginaComTextoDemaisParaNoLimite(@TempDir Path dir) throws IOException {
        Path arq = dir.resolve("bomba.pdf");
        // 20 mil × 8 caracteres = 160 mil, acima do limite de 100 mil por página
        Files.write(arq, pdf(20_000));
        long t0 = System.nanoTime();
        BalancetePdfParser.Leitura l = BalancetePdfParser.ler(arq, "bomba.pdf");
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertTrue(l.contas().isEmpty());
        assertTrue(l.avisos().stream().anyMatch(a -> a.contains("grande demais")), l.avisos().toString());
        assertTrue(ms < 20_000, "leitura interrompida cedo (" + ms + " ms)");
    }

    @Test
    void paginaNormalContinuaSendoLida(@TempDir Path dir) throws IOException {
        Path arq = dir.resolve("normal.pdf");
        Files.write(arq, pdf(50));
        BalancetePdfParser.Leitura l = BalancetePdfParser.ler(arq, "normal.pdf");
        assertTrue(l.avisos().stream().noneMatch(a -> a.contains("grande demais")), l.avisos().toString());
    }
}
