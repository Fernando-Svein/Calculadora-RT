package br.com.escritorio.hubfiscal.importacao;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;

import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import br.com.escritorio.hubfiscal.config.ErroHandler.ErroNegocio;
import br.com.escritorio.hubfiscal.importacao.SpedParser.ResultadoSped;
import br.com.escritorio.hubfiscal.infra.Andamento;

/**
 * Recebe os arquivos enviados pelo usuário (SPED .txt, XML, ou ZIP com
 * qualquer combinação deles) e devolve tudo o que foi lido.
 */
@Service
public class ImportacaoService {

    private static final long LIMITE_DESCOMPACTADO = 15L * 1024 * 1024 * 1024; // 15 GB
    private static final int LIMITE_ARQUIVOS = 500_000;
    /** Maior arquivo dentro de um ZIP: o mesmo limite do envio direto (spring.servlet.multipart.max-file-size). */
    static final long LIMITE_POR_ARQUIVO = 300L * 1024 * 1024;

    /**
     * Codificação dos nomes dentro do ZIP que não marcam UTF-8. O "Enviar para → Pasta compactada" do Windows grava os
     * nomes de pastas e arquivos no código de página do DOS (CP850 no Brasil): com o padrão do Java (UTF-8), uma pasta
     * "NOTAS SAÍDAS" ou "Março" dentro do ZIP fazia a leitura parar no primeiro nome ("invalid LOC header") e nenhum
     * XML era lido. Nomes marcados como UTF-8 (7-Zip, WinRAR, Mac, Linux) continuam lidos em UTF-8.
     */
    public static final Charset NOMES_ZIP = Charset.isSupported("IBM850") ? Charset.forName("IBM850")
            : StandardCharsets.ISO_8859_1;

    /** Lê um ZIP aceitando nomes em UTF-8 e no padrão do Windows (pastas e subpastas com acento). */
    public static ZipInputStream abrirZip(InputStream in) {
        return new ZipInputStream(in, NOMES_ZIP);
    }

    /** Tudo o que foi lido de um lote de arquivos. */
    public static class Importacao {
        public final List<ResultadoSped> speds = new ArrayList<>();
        public final List<DocumentoFiscal> documentos = new ArrayList<>();
        /** Resumo por arquivo: nome → o que foi encontrado. */
        public final Map<String, String> arquivos = new LinkedHashMap<>();
        public final List<String> avisos = new ArrayList<>();
        long bytesLidos;
        int quantidadeArquivos;
        /** Notas canceladas por evento homologado: chave → arquivo do evento. */
        final Map<String, String> cancelamentos = new HashMap<>();
        /** Lote em processamento (controla a memória junto com a fila); null fora da fila. */
        Andamento andamento;

        void consumir(long bytes) {
            if (andamento != null) {
                andamento.consumir(bytes);
            }
        }

        public List<ItemFiscal> cadastroSped() {
            List<ItemFiscal> r = new ArrayList<>();
            speds.forEach(s -> r.addAll(s.cadastro()));
            return r;
        }

        public List<ItemFiscal> movimentosSped() {
            List<ItemFiscal> r = new ArrayList<>();
            speds.forEach(s -> r.addAll(s.movimentos()));
            return r;
        }

        public List<ItemFiscal> itensXml() {
            List<ItemFiscal> r = new ArrayList<>();
            documentos.forEach(d -> r.addAll(d.itens));
            return r;
        }
    }

    public Importacao importar(List<MultipartFile> arquivos) {
        return importar(arquivos, null);
    }

    /**
     * @param andamento lote da fila ({@link br.com.escritorio.hubfiscal.infra.FilaLotes}): a leitura avisa quanto vai
     *                  carregar, e um lote grande espera outro lote grande terminar
     */
    public Importacao importar(List<MultipartFile> arquivos, Andamento andamento) {
        if (arquivos == null || arquivos.isEmpty()) {
            throw new ErroNegocio("Nenhum arquivo enviado.");
        }
        Importacao imp = new Importacao();
        imp.andamento = andamento;
        for (MultipartFile f : arquivos) {
            if (f.isEmpty()) {
                imp.arquivos.put(nome(f), "Arquivo vazio – ignorado");
                continue;
            }
            imp.consumir(f.getSize());
            try {
                byte[] inicio;
                try (InputStream in = f.getInputStream()) {
                    inicio = in.readNBytes(16);
                }
                if (SpedParser.pareceSped(inicio)) {
                    // SPED enviado direto: lido em fluxo do arquivo recebido, sem carregá-lo inteiro na memória
                    contar(imp, f.getSize());
                    registrarSped(imp, nome(f), SpedParser.ler(f::getInputStream));
                } else {
                    try (InputStream in = f.getInputStream()) {
                        processar(imp, nome(f), in.readAllBytes(), 0);
                    }
                }
            } catch (IOException e) {
                // a mensagem da exceção pode trazer caminhos do servidor: só no log
                imp.avisos.add(nome(f) + ": não foi possível ler o arquivo (corrompido ou incompleto).");
                org.slf4j.LoggerFactory.getLogger(ImportacaoService.class).warn("Lote: {} ilegível: {}", nome(f), e.toString());
            }
        }
        consolidar(imp);
        if (imp.speds.isEmpty() && imp.documentos.isEmpty()) {
            // os avisos (ZIP/RAR que não abriu) explicam a causa: vêm antes da lista de arquivos
            List<String> detalhes = new ArrayList<>(imp.avisos.stream().limit(3).toList());
            imp.arquivos.entrySet().stream().limit(5 - Math.min(detalhes.size(), 3))
                    .forEach(e -> detalhes.add(e.getKey() + ": " + e.getValue()));
            throw new ErroNegocio("Nenhum SPED ou XML fiscal válido foi encontrado nos arquivos enviados. "
                    + String.join(" | ", detalhes));
        }
        return imp;
    }

    private static String nome(MultipartFile f) {
        return f.getOriginalFilename() == null ? "arquivo" : f.getOriginalFilename();
    }

    private static void contar(Importacao imp, long bytes) {
        imp.bytesLidos += bytes;
        imp.quantidadeArquivos++;
        if (imp.bytesLidos > LIMITE_DESCOMPACTADO || imp.quantidadeArquivos > LIMITE_ARQUIVOS) {
            throw new ErroNegocio("Volume de arquivos acima do limite (15 GB descompactados ou 500 mil arquivos). Divida o envio.");
        }
    }

    private static void registrarSped(Importacao imp, String nome, ResultadoSped s) {
        imp.speds.add(s);
        imp.arquivos.put(nome, s.tipo() + " de " + s.nome() + " (" + s.dataInicial() + " a " + s.dataFinal()
                + "): " + s.cadastro().size() + " itens no 0200, " + s.movimentos().size() + " movimentos");
        s.avisos().forEach(a -> imp.avisos.add(nome + ": " + a));
    }

    private void processar(Importacao imp, String nome, byte[] conteudo, int profundidade) throws IOException {
        contar(imp, conteudo.length);
        if (ehZip(conteudo)) {
            if (profundidade > 3) {
                imp.arquivos.put(nome, "ZIP aninhado demais – ignorado");
                return;
            }
            int n = 0;
            try (ZipInputStream zip = abrirZip(new ByteArrayInputStream(conteudo))) {
                ZipEntry e;
                while ((e = zip.getNextEntry()) != null) {
                    if (e.isDirectory()) {
                        continue;
                    }
                    byte[] dados = lerLimitado(zip, imp);
                    processar(imp, nome + "/" + e.getName(), dados, profundidade + 1);
                    n++;
                }
            } catch (ZipException | java.io.EOFException ex) {
                // ZIP cortado ou danificado: o que foi lido até o erro vale, e o usuário fica sabendo
                imp.avisos.add(nome + ": ZIP incompleto ou corrompido (" + ex.getMessage() + "). Foram lidos " + n
                        + " arquivo(s) antes do erro; gere o ZIP de novo para conferir os demais.");
            }
            imp.arquivos.put(nome, "ZIP com " + n + " arquivo(s)");
            return;
        }
        if (ExtratorRar.pareceRar(conteudo)) {
            if (profundidade > 3) {
                imp.arquivos.put(nome, "RAR aninhado demais – ignorado");
                return;
            }
            ExtratorRar.Resultado r = ExtratorRar.extrair(() -> new ByteArrayInputStream(conteudo),
                    LIMITE_DESCOMPACTADO - imp.bytesLidos, LIMITE_ARQUIVOS - imp.quantidadeArquivos, (n, arq) -> {
                        if (Files.size(arq) > LIMITE_POR_ARQUIVO) {
                            throw new ErroNegocio("Arquivo dentro do RAR maior que 300 MB. Envie-o separado ou divida o RAR.");
                        }
                        byte[] dados = Files.readAllBytes(arq);
                        imp.consumir(dados.length);
                        processar(imp, nome + "/" + n, dados, profundidade + 1);
                    });
            if (r.aviso() != null) {
                imp.avisos.add(nome + ": " + r.aviso());
            }
            imp.arquivos.put(nome, "RAR com " + r.arquivos() + " arquivo(s)");
            return;
        }
        if (SpedParser.pareceSped(conteudo)) {
            registrarSped(imp, nome, SpedParser.ler(conteudo));
            return;
        }
        if (XmlFiscalParser.pareceXml(conteudo)) {
            XmlFiscalParser.Leitura l = XmlFiscalParser.interpretar(nome, conteudo);
            if (!l.documentos().isEmpty()) {
                imp.documentos.addAll(l.documentos());
                DocumentoFiscal d = l.documento();
                imp.arquivos.put(nome, l.documentos().size() > 1 ? l.documentos().size() + " " + d.origem + " no arquivo"
                        : d.origem + " nº " + d.numero + " – " + d.itens.size() + " item(ns)"
                                + (d.situacao != null ? " – " + d.situacao : ""));
            } else {
                if (l.chaveCancelada() != null) {
                    imp.cancelamentos.put(l.chaveCancelada(), nome);
                }
                imp.arquivos.put(nome, l.motivo());
            }
            return;
        }
        imp.arquivos.put(nome, "Formato não reconhecido – ignorado");
    }

    /**
     * Depois de ler tudo: (1) a mesma nota enviada mais de uma vez (mesma chave, ex.: solta e dentro de um ZIP) conta
     * uma vez só; (2) notas com evento de cancelamento homologado no lote ficam marcadas como canceladas (fora das
     * vendas e não auditadas). Os XMLs de NF-e baixados da SEFAZ continuam com cStat 100: o cancelamento vem num
     * arquivo de evento separado, que antes era ignorado.
     */
    static void consolidar(Importacao imp) {
        Map<String, DocumentoFiscal> porChave = new HashMap<>();
        List<DocumentoFiscal> unicos = new ArrayList<>();
        int repetidas = 0;
        for (DocumentoFiscal d : imp.documentos) {
            DocumentoFiscal anterior = d.chave == null ? null : porChave.putIfAbsent(d.chave, d);
            if (anterior != null) {
                repetidas++;
                imp.arquivos.put(d.arquivo, "Nota repetida (mesma chave de " + anterior.arquivo + ") – contada uma vez só");
            } else {
                unicos.add(d);
            }
        }
        if (repetidas > 0) {
            imp.documentos.clear();
            imp.documentos.addAll(unicos);
            imp.avisos.add(repetidas + " nota(s) enviada(s) mais de uma vez (mesma chave) foram contadas uma vez só.");
        }
        int canceladas = 0;
        for (Map.Entry<String, String> c : imp.cancelamentos.entrySet()) {
            DocumentoFiscal d = porChave.get(c.getKey());
            if (d != null && d.situacao == null) {
                d.situacao = "Nota cancelada (evento de cancelamento em " + c.getValue() + ")";
                canceladas++;
            }
        }
        if (canceladas > 0) {
            imp.avisos.add(canceladas + " nota(s) com evento de cancelamento no lote: ficam fora das vendas e não são "
                    + "auditadas.");
        }
        int semNota = imp.cancelamentos.size() - canceladas;
        if (semNota > 0) {
            imp.avisos.add(semNota + " evento(s) de cancelamento de notas que não estão entre os arquivos enviados.");
        }
    }

    private static boolean ehZip(byte[] c) {
        return c.length > 4 && c[0] == 'P' && c[1] == 'K' && c[2] == 3 && c[3] == 4;
    }

    /**
     * Lê um arquivo de dentro do ZIP com limite de tamanho (proteção contra "zip bomb": poucos KB que descompactam em
     * GB). Cada bloco é informado à fila antes de ser guardado, para um lote grande esperar outro terminar.
     */
    private static byte[] lerLimitado(InputStream in, Importacao imp) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[64 * 1024];
        long total = 0;
        int n;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > LIMITE_POR_ARQUIVO) {
                throw new ErroNegocio("Arquivo dentro do ZIP maior que 300 MB. Envie-o separado ou divida o ZIP.");
            }
            imp.consumir(n);
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }
}
