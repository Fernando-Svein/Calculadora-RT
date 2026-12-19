package br.com.escritorio.hubfiscal.projecao;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import br.com.escritorio.hubfiscal.config.ErroHandler.ErroNegocio;
import br.com.escritorio.hubfiscal.empresa.EmpresaService;
import br.com.escritorio.hubfiscal.importacao.BalancetePdfParser;
import br.com.escritorio.hubfiscal.importacao.ContabilParser;
import br.com.escritorio.hubfiscal.importacao.DocumentoFiscal;
import br.com.escritorio.hubfiscal.importacao.ExtratorRar;
import br.com.escritorio.hubfiscal.importacao.ImportacaoService;
import br.com.escritorio.hubfiscal.importacao.ItemFiscal;
import br.com.escritorio.hubfiscal.importacao.LancamentoFiscal;
import br.com.escritorio.hubfiscal.importacao.SpedParser;
import br.com.escritorio.hubfiscal.importacao.SpedProjecaoParser;
import br.com.escritorio.hubfiscal.importacao.SpedProjecaoParser.Apuracao;
import br.com.escritorio.hubfiscal.importacao.XmlFiscalParser;
import br.com.escritorio.hubfiscal.infra.Andamento;
import br.com.escritorio.hubfiscal.infra.Valores;
import br.com.escritorio.hubfiscal.projecao.ClassificadorOperacao.Natureza;
import br.com.escritorio.hubfiscal.projecao.ClassificadorOperacao.Tipo;
import br.com.escritorio.hubfiscal.projecao.DadosProjecao.Grupo;

/**
 * Lê os arquivos da projeção (SPED fiscal, XMLs, ZIPs, ECD, ECF e PDFs contábeis) e agrega o movimento da empresa.
 * <p>
 * Ordem: primeiro os XMLs (cada nota pela chave), depois os SPEDs, em que as notas já lidas em XML são puladas (a mesma
 * nota conta uma vez; o XML tem NCM e classificação item a item). A empresa analisada é a do SPED (ou da ECD/ECF); sem
 * escrituração, a que mais aparece nos XMLs. Nos XMLs, a nota emitida pela empresa é venda (ou entrada própria, pelo
 * tpNF) e a nota recebida é compra; notas entre terceiros ficam de fora.
 */
@Service
public class ImportacaoProjecao {

    private static final Logger log = LoggerFactory.getLogger(ImportacaoProjecao.class);
    private static final long LIMITE_TOTAL = 15L * 1024 * 1024 * 1024; // 15 GB descompactados
    private static final long LIMITE_POR_ARQUIVO = 300L * 1024 * 1024;
    /**
     * Arquivos (notas) por envio. As notas lidas ficam na memória até o fim da leitura (~1,9 KB por NFC-e compactada,
     * medido): 1,25 milhão ocupa ~2,4 GB, o que pede o hub com 6 GB ou mais (MEMORIA_HUB). Postos e lojas com NFC-e
     * passam de 200 mil notas no ano.
     */
    private static final int LIMITE_ARQUIVOS = 1_250_000;
    private static final String CNPJ = SpedParser.CNPJ;
    /** Arquivo de dentro do ZIP/RAR até este tamanho é lido da memória, sem temporário em disco (ver Leitura). */
    static final int EM_MEMORIA = 1024 * 1024;
    /** Núcleos usados para interpretar os XMLs (nos testes, 1 compara com a leitura numa thread só). */
    static int threadsXml = Runtime.getRuntime().availableProcessors();

    /**
     * Arquivo a ler depois dos XMLs: SPED fiscal, escrituração contábil ou PDF. Nada dele fica na memória: o SPED é
     * lido em fluxo do arquivo recebido (ou do temporário em disco, quando veio num ZIP) e o PDF, do disco.
     */
    private record Pendente(String nome, String formato, SpedParser.Fonte fonte, Path arquivo) {
    }

    /**
     * Registro 0000 de SPED, ECD ou ECF: quem é (CNPJ completo), o período e se é retificadora. {@code escrituracao}
     * identifica a mesma escrituração enviada duas vezes (tipo, CNPJ e período).
     */
    record Cabecalho(String cnpj, String nome, String escrituracao, boolean retificadora) {
    }

    private static final class Leitura {
        final DadosProjecao dados = new DadosProjecao();
        final List<DocumentoFiscal> documentos = new ArrayList<>();
        final List<Pendente> pendentes = new ArrayList<>();
        final Set<String> canceladas = new HashSet<>();
        /** CNPJs escritos no cabeçalho de cada PDF contábil (vazio: sem CNPJ). */
        Map<Pendente, List<String>> cnpjsPdf = Map.of();
        /** Uma instância por texto repetido nas notas (ver {@link DocumentoFiscal#compactar}). */
        final Map<String, String> textos = new HashMap<>();
        /** Arquivos tirados dos ZIPs e PDFs gravados em disco: apagados no fim da leitura. */
        final List<Path> temporarios = new ArrayList<>();
        Andamento andamento;
        long bytes;
        int arquivos;

        void contar(long n) {
            bytes += n;
            arquivos++;
            if (bytes > LIMITE_TOTAL) {
                throw new ErroNegocio("Os arquivos passam de 15 GB descompactados (ZIP/RAR abertos). Divida o envio: "
                        + "por exemplo, uma empresa ou um período por vez.");
            }
            if (arquivos > LIMITE_ARQUIVOS) {
                throw new ErroNegocio("O envio passa de 1,25 milhão de arquivos (cada XML dentro dos ZIP/RAR conta um). Divida o envio: "
                        + "por exemplo, uma empresa ou um período por vez.");
            }
            if (andamento != null) {
                andamento.consumir(n);
            }
        }

        /**
         * Arquivo de dentro do ZIP/RAR: até {@link #EM_MEMORIA} (cada XML de nota) fica na memória e é lido dali; maior
         * (SPED, PDF) vai para um temporário em disco. Antes, todo arquivo virava um temporário: um envio com 220 mil
         * NFC-e gravava 220 mil arquivos no disco (no Windows, examinados um a um pelo antivírus) e levava mais de 10
         * minutos.
         *
         * @return os bytes (arquivo pequeno) ou null; no segundo caso, {@code grande[0]} recebe o temporário
         */
        byte[] pequenoOuTemporario(InputStream in, Path[] grande) throws IOException {
            byte[] inicio = in.readNBytes(EM_MEMORIA + 1);
            if (inicio.length <= EM_MEMORIA) {
                return inicio;
            }
            grande[0] = temporario(new java.io.SequenceInputStream(new java.io.ByteArrayInputStream(inicio), in));
            return null;
        }

        /** Copia para um arquivo temporário, com o limite de 300 MB (proteção contra "zip bomb"). */
        Path temporario(InputStream in) throws IOException {
            Path p = Files.createTempFile("hub-projecao-", ".tmp");
            temporarios.add(p);
            try (OutputStream out = Files.newOutputStream(p)) {
                byte[] buf = new byte[64 * 1024];
                long total = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > LIMITE_POR_ARQUIVO) {
                        throw new ErroNegocio("Arquivo dentro do ZIP maior que 300 MB. Envie-o separado ou divida o ZIP.");
                    }
                    out.write(buf, 0, n);
                }
            }
            return p;
        }

        /**
         * XMLs lidos em paralelo (o DOM é o gargalo num envio com milhares de NFC-e): a leitura do ZIP segue numa thread
         * só, e cada XML é interpretado por um dos núcleos. Os resultados entram na ordem do envio em
         * {@link #concluirXmls()}, como antes (a primeira nota de cada chave vale; o desempate da empresa não muda).
         */
        private java.util.concurrent.ExecutorService leitores;
        private java.util.concurrent.Semaphore emAndamento;
        private final List<XmlPendente> xmls = new ArrayList<>();

        private record XmlPendente(String nome, java.util.concurrent.Future<XmlFiscalParser.Leitura> leitura) {
        }

        void lerXml(String nome, byte[] conteudo) {
            if (leitores == null) {
                int n = Math.max(1, threadsXml);
                leitores = java.util.concurrent.Executors.newFixedThreadPool(n, r -> {
                    Thread t = new Thread(r, "projecao-xml");
                    t.setDaemon(true);
                    return t;
                });
                // poucos XMLs na fila por núcleo: os bytes de cada um só ficam na memória até ser interpretado
                emAndamento = new java.util.concurrent.Semaphore(n * 16);
            }
            emAndamento.acquireUninterruptibly();
            try {
                xmls.add(new XmlPendente(nome, leitores.submit(() -> {
                    try {
                        return XmlFiscalParser.interpretar(nome, conteudo);
                    } finally {
                        emAndamento.release();
                    }
                })));
            } catch (RuntimeException e) {
                emAndamento.release();
                throw e;
            }
        }

        /** Junta os XMLs lidos em paralelo, na ordem do envio. */
        void concluirXmls() {
            for (XmlPendente x : xmls) {
                XmlFiscalParser.Leitura r;
                try {
                    r = x.leitura().get();
                } catch (java.util.concurrent.ExecutionException e) {
                    if (e.getCause() instanceof RuntimeException re) {
                        throw re;
                    }
                    throw new IllegalStateException(e.getCause());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new ErroNegocio("Leitura interrompida.");
                }
                if (!r.documentos().isEmpty()) {
                    r.documentos().forEach(doc -> doc.compactar(textos));
                    documentos.addAll(r.documentos());
                } else {
                    if (r.chaveCancelada() != null) {
                        canceladas.add(r.chaveCancelada());
                    }
                    dados.arquivos.put(x.nome(), r.motivo());
                }
            }
            xmls.clear();
        }

        void encerrarLeitores() {
            if (leitores != null) {
                leitores.shutdownNow();
                leitores = null;
            }
        }

        void apagarTemporarios() {
            for (Path p : temporarios) {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    log.warn("Temporário da projeção não apagado: {}", p);
                }
            }
            temporarios.clear();
        }
    }

    /** Uma empresa só (matriz e filiais): arquivos de mais de uma empresa são recusados. */
    public DadosProjecao importar(List<MultipartFile> arquivos, Andamento andamento) {
        List<DadosProjecao> empresas = importarEmpresas(arquivos, andamento);
        if (empresas.size() > 1) {
            throw new ErroNegocio("Os arquivos são de " + empresas.size() + " empresas diferentes, e a projeção é de uma "
                    + "empresa por vez (matriz e filiais juntas): " + String.join("; ", empresas.stream()
                            .map(d -> EmpresaService.formatarCnpj(d.empresaCnpj) + (d.empresaNome == null ? "" : " " + d.empresaNome))
                            .toList()) + ".");
        }
        return empresas.get(0);
    }

    /**
     * Lê os arquivos uma vez e devolve os dados de cada empresa do envio (raiz do CNPJ das escriturações: matriz e
     * filiais juntas). Com uma empresa só, a lista tem um item. Com várias, o escritório escolhe qual estudar sem
     * reenviar os arquivos: cada escrituração e cada nota vão para a empresa a que pertencem (a nota entre duas
     * empresas do envio entra nas duas: venda de uma, compra da outra).
     */
    public List<DadosProjecao> importarEmpresas(List<MultipartFile> arquivos, Andamento andamento) {
        if (arquivos == null || arquivos.isEmpty()) {
            throw new ErroNegocio("Nenhum arquivo enviado.");
        }
        Leitura l = new Leitura();
        l.andamento = andamento;
        long inicio = System.nanoTime();
        try {
            for (MultipartFile f : arquivos) {
                String nome = f.getOriginalFilename() == null ? "arquivo" : f.getOriginalFilename();
                if (f.isEmpty()) {
                    l.dados.arquivos.put(nome, "Arquivo vazio – ignorado");
                    continue;
                }
                try {
                    processar(l, nome, f::getInputStream, f.getSize(), null, 0);
                } catch (IOException e) {
                    l.dados.avisos.add(nome + ": não foi possível ler o arquivo (corrompido ou incompleto).");
                    log.warn("Projeção: {} ilegível: {}", nome, e.toString());
                }
            }
            long lidos = System.nanoTime();
            l.concluirXmls();
            long xmls = System.nanoTime();
            List<DadosProjecao> r = consolidarEmpresas(l);
            long fim = System.nanoTime();
            // tempo de cada etapa: mostra onde está a demora de um envio (antes o log não tinha nada da leitura)
            log.info("Projeção lida: {} arquivo(s), {} MB, {} nota(s), {} escrituração(ões)/PDF(s), {} empresa(s) – arquivos {} ms, "
                    + "XMLs {} ms, consolidação {} ms, total {} ms", l.arquivos, l.bytes / (1024 * 1024), l.documentos.size(),
                    l.pendentes.size(), r.size(), (lidos - inicio) / 1_000_000, (xmls - lidos) / 1_000_000, (fim - xmls) / 1_000_000,
                    (fim - inicio) / 1_000_000);
            return r;
        } finally {
            l.encerrarLeitores();
            l.apagarTemporarios();
        }
    }

    /** Arquivo de dentro de um ZIP/RAR: pequeno, lido da memória; grande, de um temporário em disco. */
    private void processarDeDentro(Leitura l, String nome, InputStream in, int profundidade) throws IOException {
        Path[] grande = new Path[1];
        byte[] pequeno = l.pequenoOuTemporario(in, grande);
        if (pequeno != null) {
            processar(l, nome, () -> new java.io.ByteArrayInputStream(pequeno), pequeno.length, null, profundidade);
        } else {
            Path tmp = grande[0];
            processar(l, nome, () -> Files.newInputStream(tmp), Files.size(tmp), tmp, profundidade);
        }
    }

    /**
     * Um arquivo enviado ou tirado de um ZIP. ZIPs são lidos em fluxo, e cada arquivo de dentro vai para um temporário
     * em disco: antes, os SPEDs e PDFs dos ZIPs ficavam inteiros na memória até o fim da leitura, e um ZIP de 4 MB
     * com SPEDs de 290 MB esgotava a memória do hub (auditoria de 30/11/2026).
     *
     * @param arquivo o arquivo em disco, quando já é um temporário (null: só a fonte)
     */
    private void processar(Leitura l, String nome, SpedParser.Fonte fonte, long tamanho, Path arquivo, int profundidade)
            throws IOException {
        l.contar(tamanho);
        byte[] inicio;
        try (InputStream in = fonte.abrir()) {
            inicio = in.readNBytes(16);
        }
        if (inicio.length > 4 && inicio[0] == 'P' && inicio[1] == 'K' && inicio[2] == 3 && inicio[3] == 4) {
            if (profundidade > 3) {
                l.dados.arquivos.put(nome, "ZIP aninhado demais – ignorado");
                return;
            }
            int n = 0;
            try (ZipInputStream zip = ImportacaoService.abrirZip(new BufferedInputStream(fonte.abrir(), 1 << 16))) {
                ZipEntry e;
                while ((e = zip.getNextEntry()) != null) {
                    if (!e.isDirectory()) {
                        processarDeDentro(l, nome + "/" + e.getName(), zip, profundidade + 1);
                        n++;
                    }
                }
            } catch (ZipException | java.io.EOFException ex) {
                l.dados.avisos.add(nome + ": ZIP incompleto ou corrompido. Foram lidos " + n + " arquivo(s) antes do erro.");
            }
            l.dados.arquivos.put(nome, "ZIP com " + n + " arquivo(s)");
            return;
        }
        if (ExtratorRar.pareceRar(inicio)) {
            if (profundidade > 3) {
                l.dados.arquivos.put(nome, "RAR aninhado demais – ignorado");
                return;
            }
            ExtratorRar.Resultado r = ExtratorRar.extrair(fonte, LIMITE_TOTAL - l.bytes, LIMITE_ARQUIVOS - l.arquivos,
                    (n, arq) -> {
                        // a pasta do RAR é apagada ao fim da extração: o arquivo fica na memória (pequeno) ou vai para
                        // um temporário da leitura
                        try (InputStream in = Files.newInputStream(arq)) {
                            processarDeDentro(l, nome + "/" + n, in, profundidade + 1);
                        }
                    });
            if (r.aviso() != null) {
                l.dados.avisos.add(nome + ": " + r.aviso());
            }
            l.dados.arquivos.put(nome, "RAR com " + r.arquivos() + " arquivo(s)");
            return;
        }
        String contabil = ContabilParser.formato(inicio);
        if (contabil != null || SpedParser.pareceSped(inicio)) {
            l.pendentes.add(new Pendente(nome, contabil == null ? "SPED" : contabil, fonte, arquivo));
            return;
        }
        if (BalancetePdfParser.parecePdf(inicio)) {
            Path pdf = arquivo;
            if (pdf == null) {
                try (InputStream in = fonte.abrir()) {
                    pdf = l.temporario(in);
                }
            }
            l.pendentes.add(new Pendente(nome, "PDF", null, pdf));
            return;
        }
        byte[] c;
        try (InputStream in = fonte.abrir()) {
            c = in.readAllBytes();
        }
        if (XmlFiscalParser.pareceXml(c)) {
            l.lerXml(nome, c);
            return;
        }
        l.dados.arquivos.put(nome, "Formato não reconhecido – ignorado (aceitos: SPED, ECD, ECF, XML, ZIP, RAR e PDF)");
    }

    // ------------------------------------------------------------------ consolidação

    /** Uma consolidação por empresa do envio (raiz do CNPJ das escriturações). */
    private List<DadosProjecao> consolidarEmpresas(Leitura l) {
        if (l.andamento != null) {
            l.andamento.etapa("Lendo os arquivos e agregando o movimento", 0);
        }
        Map<Pendente, Cabecalho> cabecalhos = new IdentityHashMap<>();
        for (Pendente p : l.pendentes) {
            Cabecalho c = cabecalho(p);
            if (c != null) {
                cabecalhos.put(p, c);
            }
        }
        separarDocumentosAuxiliares(l);
        // PDF contábil não tem registro 0000: a empresa dele é o CNPJ escrito no cabeçalho do relatório
        Map<Pendente, List<String>> cnpjsPdf = new IdentityHashMap<>();
        for (Pendente p : l.pendentes) {
            if ("PDF".equals(p.formato()) && p.arquivo() != null) {
                cnpjsPdf.put(p, BalancetePdfParser.cnpjs(p.arquivo()));
            }
        }
        l.cnpjsPdf = cnpjsPdf;
        Map<String, String> empresas = new LinkedHashMap<>(empresasDasEscrituracoes(l.pendentes, cabecalhos));
        if (empresas.isEmpty()) {
            String pelasNotas = empresaPelasNotas(l.documentos, new HashMap<>());
            if (pelasNotas != null) {
                empresas.put(raiz(pelasNotas), pelasNotas);
            }
        }
        // notas de outra empresa no mesmo envio (sem a escrituração dela): antes ficavam como "entre terceiros" e o
        // estudo seguia sem perguntar; agora ela entra na escolha da empresa, como na escrituração
        empresas.putAll(outrasEmpresasDasNotas(validas(l), empresas.keySet()));
        if (empresas.size() <= 1) {
            String empresa = empresas.isEmpty() ? null : empresas.values().iterator().next();
            return List.of(consolidar(l, l.dados, cabecalhos, empresa, Set.of()));
        }
        List<DadosProjecao> r = new ArrayList<>();
        ErroNegocio primeiro = null;
        for (String empresa : empresas.values()) {
            DadosProjecao d = new DadosProjecao();
            d.arquivos.putAll(l.dados.arquivos);
            d.avisos.addAll(l.dados.avisos);
            try {
                r.add(consolidar(l, d, cabecalhos, empresa, empresas.keySet()));
            } catch (ErroNegocio e) {
                // empresa sem movimento nenhum (só um PDF ou escrituração vazia): fica fora da escolha
                primeiro = primeiro == null ? e : primeiro;
            }
        }
        if (r.isEmpty()) {
            throw primeiro;
        }
        return r;
    }

    /**
     * Tira dos PDFs os DANFEs (e DACTE, DANFSe...) que os sistemas põem no ZIP junto com os XMLs: não são relatório
     * contábil e a nota entra pelo XML. Antes cada um virava o aviso "nenhuma conta com valor foi reconhecida".
     */
    private static void separarDocumentosAuxiliares(Leitura l) {
        Set<String> chavesXml = new HashSet<>();
        for (DocumentoFiscal doc : l.documentos) {
            if (doc.chave != null) {
                chavesXml.add(doc.chave);
            }
        }
        int total = 0;
        int semXml = 0;
        for (var it = l.pendentes.iterator(); it.hasNext();) {
            Pendente p = it.next();
            if (!"PDF".equals(p.formato()) || p.arquivo() == null) {
                continue;
            }
            BalancetePdfParser.Auxiliar a = BalancetePdfParser.documentoAuxiliar(p.arquivo(), p.nome());
            if (a == null) {
                continue;
            }
            it.remove();
            total++;
            boolean temXml = a.chave() != null && chavesXml.contains(a.chave());
            semXml += temXml ? 0 : 1;
            l.dados.arquivos.put(p.nome(), a.tipo() + " (PDF da nota) – ignorado"
                    + (temXml ? ": a nota entra pelo XML" : ": o XML desta nota não veio no envio"));
        }
        if (total > 0) {
            l.dados.avisos.add(total + " PDF(s) de nota (DANFE, DACTE...) foram ignorados: a projeção lê as notas pelo XML."
                    + (semXml > 0 ? " " + semXml + " deles sem o XML correspondente no envio: envie os XMLs dessas notas "
                            + "(veja a lista de arquivos)." : ""));
        }
    }

    /**
     * Empresas das escriturações (SPED, ECD, ECF), na ordem dos arquivos: raiz do CNPJ → CNPJ mostrado, de preferência o
     * da matriz (0001).
     */
    static Map<String, String> empresasDasEscrituracoes(List<Pendente> pendentes, Map<Pendente, Cabecalho> cabecalhos) {
        Map<String, String> r = new LinkedHashMap<>();
        for (Pendente p : pendentes) {
            Cabecalho cab = cabecalhos.get(p);
            if (cab != null) {
                String c = cab.cnpj();
                if (!r.containsKey(raiz(c)) || c.startsWith("0001", 8)) {
                    r.put(raiz(c), c);
                }
            }
        }
        return r;
    }

    /** Mínimo de notas para uma raiz de CNPJ fora das empresas já conhecidas virar outra empresa do envio. */
    static final int MINIMO_NOTAS_OUTRA_EMPRESA = 3;

    /** Notas que valem: sem situação (cancelada, denegada) e sem evento de cancelamento. */
    private static List<DocumentoFiscal> validas(Leitura l) {
        return l.documentos.stream().filter(d -> d.situacao == null && (d.chave == null || !l.canceladas.contains(d.chave)))
                .toList();
    }

    private static boolean envolve(DocumentoFiscal d, Set<String> raizes) {
        return d.emitenteCnpj != null && raizes.contains(raiz(d.emitenteCnpj))
                || d.destinatarioCnpj != null && raizes.contains(raiz(d.destinatarioCnpj));
    }

    /**
     * Empresas das notas que não envolvem nenhuma das já conhecidas: em cada rodada, quem está em mais dessas notas
     * (a empresa aparece em todas as dela: emitente nas vendas, destinatária nas compras). Com menos de
     * {@link #MINIMO_NOTAS_OUTRA_EMPRESA} notas, continuam "entre terceiros" (uma nota avulsa não vira empresa).
     */
    static Map<String, String> outrasEmpresasDasNotas(List<DocumentoFiscal> documentos, Set<String> conhecidas) {
        Map<String, String> r = new LinkedHashMap<>();
        Set<String> raizes = new HashSet<>(conhecidas);
        List<DocumentoFiscal> resto = documentos.stream().filter(d -> !envolve(d, raizes)).toList();
        while (resto.size() >= MINIMO_NOTAS_OUTRA_EMPRESA) {
            String e = empresaPelasNotas(resto, new HashMap<>());
            if (e == null || raizes.contains(raiz(e))) {
                break;
            }
            Set<String> dela = Set.of(raiz(e));
            if (resto.stream().filter(d -> envolve(d, dela)).count() < MINIMO_NOTAS_OUTRA_EMPRESA) {
                break;
            }
            r.put(raiz(e), e);
            raizes.add(raiz(e));
            resto = resto.stream().filter(d -> !envolve(d, raizes)).toList();
        }
        return r;
    }

    /**
     * @param raizesDoEnvio com mais de uma empresa no envio, as raízes de todas: as escriturações e os PDFs das outras
     *                      ficam fora, e as notas delas não contam como "entre terceiros"
     */
    private DadosProjecao consolidar(Leitura l, DadosProjecao d, Map<Pendente, Cabecalho> cabecalhos, String empresa,
            Set<String> raizesDoEnvio) {
        d.empresaCnpj = empresa;
        boolean variasEmpresas = raizesDoEnvio.size() > 1;
        List<Pendente> daEmpresa = new ArrayList<>();
        int pdfsSemEmpresa = 0;
        int pdfsDeOutra = 0;
        for (Pendente p : l.pendentes) {
            Cabecalho cab = cabecalhos.get(p);
            List<String> doPdf = cab == null ? l.cnpjsPdf.getOrDefault(p, List.of()) : List.of();
            boolean pdfDaEmpresa = empresa != null && doPdf.stream().anyMatch(c -> raiz(c).equals(raiz(empresa)));
            if (cab == null && !doPdf.isEmpty() && empresa != null && !pdfDaEmpresa) {
                // o cabeçalho do PDF é de outra empresa: nunca entra neste estudo
                String outra = doPdf.stream().filter(c -> raizesDoEnvio.contains(raiz(c))).findFirst().orElse(null);
                pdfsDeOutra++;
                d.arquivos.put(p.nome(), outra != null
                        ? "PDF de outra empresa do envio (" + EmpresaService.formatarCnpj(outra) + ") – entra no estudo dela"
                        : "PDF de outra empresa (" + EmpresaService.formatarCnpj(doPdf.get(0)) + "), não de "
                                + EmpresaService.formatarCnpj(empresa) + " – fora do estudo");
            } else if (!variasEmpresas || pdfDaEmpresa) {
                daEmpresa.add(p);
            } else if (cab == null) {
                pdfsSemEmpresa++;
                d.arquivos.put(p.nome(), "Sem CNPJ no arquivo: com várias empresas no envio, não dá para saber de qual é "
                        + "– envie-o junto só com os arquivos da empresa dele");
            } else if (raiz(cab.cnpj()).equals(raiz(empresa))) {
                daEmpresa.add(p);
            } else {
                d.arquivos.put(p.nome(), "Escrituração de outra empresa do envio (" + EmpresaService.formatarCnpj(cab.cnpj())
                        + (cab.nome() == null ? "" : " " + cab.nome()) + ") – entra no estudo dela");
            }
        }
        if (pdfsDeOutra > 0) {
            d.avisos.add(pdfsDeOutra + " PDF(s) contábil(eis) com o CNPJ de outra empresa no cabeçalho ficaram fora deste estudo "
                    + "(veja a lista de arquivos).");
        }
        if (pdfsSemEmpresa > 0) {
            d.avisos.add(pdfsSemEmpresa + " arquivo(s) sem CNPJ (PDF contábil) ficaram fora: com várias empresas no envio, "
                    + "não dá para saber de qual são. Envie-os junto só com os arquivos da empresa deles.");
        }
        List<Pendente> pendentes = semRepetidas(daEmpresa, cabecalhos, d);
        int deOutraEmpresa = 0;

        // 1) XMLs (uma vez por chave; canceladas por evento ficam fora)
        Set<String> chavesXml = new HashSet<>();
        boolean temNfse = false;
        int nfseCanceladas = 0;
        for (DocumentoFiscal doc : l.documentos) {
            if (doc.chave != null && !chavesXml.add(doc.chave)) {
                d.documentosDuplicados++;
                d.arquivos.put(doc.arquivo, "Nota repetida (mesma chave) – contada uma vez");
                continue;
            }
            if (doc.situacao != null || doc.chave != null && l.canceladas.contains(doc.chave)) {
                nfseCanceladas += doc.modelo != null && doc.modelo == 91 ? 1 : 0;
                d.arquivos.put(doc.arquivo, doc.origem + " nº " + doc.numero + " – "
                        + (doc.situacao != null ? doc.situacao : "cancelada por evento") + " – fora da projeção");
                continue;
            }
            Boolean propria = papel(doc, empresa);
            if (propria == null && variasEmpresas && (raizesDoEnvio.contains(raiz(doc.emitenteCnpj))
                    || raizesDoEnvio.contains(raiz(doc.destinatarioCnpj)))) {
                deOutraEmpresa++;
                d.arquivos.put(doc.arquivo, doc.origem + " nº " + doc.numero + " – de outra empresa do envio, entra no estudo dela");
                continue;
            }
            if (propria == null) {
                d.notasDeTerceiros++;
                d.arquivos.put(doc.arquivo, doc.origem + " nº " + doc.numero + " – entre terceiros (a empresa não é emitente nem destinatária)");
                continue;
            }
            temNfse |= doc.modelo != null && doc.modelo == 91;
            d.documentosXml++;
            d.arquivos.put(doc.arquivo, doc.origem + " nº " + doc.numero + " – " + (propria ? "emitida" : "recebida") + " pela empresa, "
                    + doc.itens.size() + " item(ns)");
            registrarNota(d, doc, propria);
            String estab = cnpjCompleto(propria ? doc.emitenteCnpj : doc.destinatarioCnpj);
            for (ItemFiscal it : doc.itens) {
                LancamentoFiscal lanc = lancamento(doc, it, propria);
                Natureza n = agregar(d, lanc, estab);
                if (n != null) {
                    somarPisCofinsNotas(d, lanc, n.tipo(), estab, it.aliquotaPis);
                }
            }
        }

        if (nfseCanceladas > 0) {
            d.avisos.add(nfseCanceladas + " NFS-e cancelada(s) ou substituída(s) ficaram fora da projeção (veja a lista de arquivos).");
        }
        if (deOutraEmpresa > 0) {
            d.avisos.add("O envio tem arquivos de " + raizesDoEnvio.size() + " empresas: este estudo usa só os desta. "
                    + deOutraEmpresa + " nota(s) das outras empresas ficaram de fora (cada empresa tem o próprio estudo).");
        } else if (variasEmpresas) {
            d.avisos.add("O envio tem arquivos de " + raizesDoEnvio.size() + " empresas: este estudo usa só os desta.");
        }

        // 2) SPEDs e escriturações contábeis
        Map<String, Integer> semXml = new HashMap<>();
        boolean nfse = temNfse;
        int[] servicosSped = { 0 };
        for (Pendente p : pendentes) {
            try {
                switch (p.formato()) {
                    case "SPED" -> {
                        // o registro 0000 diz de qual estabelecimento é a escrituração
                        Cabecalho cab = cabecalhos.get(p);
                        String estab = cab == null ? null : cnpjCompleto(cab.cnpj());
                        SpedProjecaoParser.Leitura s = SpedProjecaoParser.ler(p.fonte(), lanc -> {
                            if (lanc.chave() != null && chavesXml.contains(lanc.chave())) {
                                semXml.merge("dup", 1, Integer::sum);
                                return;
                            }
                            if (nfse && "A170".equals(lanc.registro())) {
                                servicosSped[0]++;
                                return; // serviços já vieram nos XMLs de NFS-e
                            }
                            if (agregar(d, lanc, estab) != null && estab != null) {
                                d.estabelecimentos.computeIfAbsent(estab, DadosProjecao.Estabelecimento::new).lancamentosSped++;
                            }
                        });
                        d.lancamentosSped += s.lancamentos();
                        registrarEscrituracao(d, s.tipo(), s.cnpj(), s.nome(), s.uf(), s.municipio());
                        if (d.empresaNome == null) {
                            d.empresaNome = s.nome();
                        }
                        if (d.uf == null) {
                            d.uf = s.uf();
                        }
                        if (d.municipio == null) {
                            d.municipio = s.municipio();
                        }
                        if (s.incidencia() != null) {
                            d.incidencia = s.incidencia();
                        }
                        s.apuracoes().forEach((mes, a) -> juntar(d.apuracoes.computeIfAbsent(mes, k -> new Apuracao()), a));
                        String estabAp = estab != null ? estab : cnpjCompleto(s.cnpj());
                        if (estabAp != null) {
                            Map<YearMonth, Apuracao> doEstab = d.apuracoesPorEstabelecimento.computeIfAbsent(estabAp, k -> new java.util.TreeMap<>());
                            s.apuracoes().forEach((mes, a) -> juntar(doEstab.computeIfAbsent(mes, k -> new Apuracao()), a));
                        }
                        d.inventarios.addAll(s.inventarios());
                        d.arquivos.put(p.nome(), s.tipo() + " de " + s.nome() + " (" + s.dataInicial() + " a " + s.dataFinal() + "): "
                                + s.lancamentos() + " lançamento(s)" + (s.documentosCancelados() > 0 ? ", " + s.documentosCancelados()
                                        + " documento(s) cancelado(s) fora" : ""));
                        s.avisos().forEach(a -> d.avisos.add(p.nome() + ": " + a));
                    }
                    case "ECD", "ECF" -> {
                        ContabilParser.Leitura c = ContabilParser.ler(p.fonte(), p.nome());
                        d.contas.addAll(c.contas());
                        registrarEscrituracao(d, c.tipo(), c.cnpj(), c.nome(), null, null);
                        if (d.empresaNome == null) {
                            d.empresaNome = c.nome();
                        }
                        d.arquivos.put(p.nome(), c.tipo() + " de " + c.nome() + " (" + c.dataInicial() + " a " + c.dataFinal() + "): "
                                + c.contas().size() + " conta(s) de resultado/estoque");
                        c.avisos().forEach(a -> d.avisos.add(p.nome() + ": " + a));
                    }
                    case "PDF" -> {
                        BalancetePdfParser.Leitura b = BalancetePdfParser.ler(p.arquivo(), p.nome());
                        d.contas.addAll(b.contas());
                        d.arquivos.put(p.nome(), "PDF contábil: " + b.contas().size() + " conta(s) reconhecida(s)"
                                + (b.periodoInicial() == null ? "" : " (" + b.periodoInicial() + " a " + b.periodoFinal() + ")"));
                        b.avisos().forEach(a -> d.avisos.add(p.nome() + ": " + a));
                    }
                    default -> {
                        // não há outro formato pendente
                    }
                }
            } catch (IOException e) {
                // a mensagem da exceção pode trazer caminhos do servidor: só no log
                d.avisos.add(p.nome() + ": não foi possível ler o arquivo (corrompido ou incompleto).");
                log.warn("Projeção: {} ilegível: {}", p.nome(), e.toString());
            } catch (IllegalArgumentException e) {
                // recusas dos leitores do hub (ex.: "escrituração contábil (ECD/ECF), não fiscal")
                d.avisos.add(p.nome() + ": não foi possível ler (" + e.getMessage() + ")");
            }
        }
        escolherPrincipal(d);
        if (semXml.containsKey("dup")) {
            d.avisos.add(semXml.get("dup") + " lançamento(s) do SPED de notas que também vieram em XML foram contados uma vez só (pelo XML).");
        }
        if (servicosSped[0] > 0) {
            d.avisos.add(servicosSped[0] + " serviço(s) da EFD Contribuições (A170) não foram somados porque há XMLs de NFS-e no envio.");
        }
        if (d.notasDeTerceiros > 0) {
            d.avisos.add(d.notasDeTerceiros + " XML(s) em que a empresa não é emitente nem destinatária ficaram de fora.");
        }
        if (d.grupos.isEmpty() && d.apuracoes.isEmpty() && d.contas.isEmpty()) {
            throw new ErroNegocio("Nenhum movimento, apuração ou conta contábil foi encontrado nos arquivos. "
                    + String.join(" | ", d.arquivos.entrySet().stream().limit(5).map(e -> e.getKey() + ": " + e.getValue()).toList()));
        }
        if (d.grupos.isEmpty()) {
            d.avisos.add("Nenhuma nota ou movimento de entrada e saída foi lido: envie a EFD ICMS/IPI ou os XMLs das notas para projetar débitos e créditos.");
        }
        if (d.municipio == null) {
            d.avisos.add("Município da empresa não identificado: escolha-o na tela antes de calcular.");
        }
        avisoPisCofinsNotas(d);
        int saidas = d.estabelecimentos.values().stream().mapToInt(e -> e.notasEmitidas).sum();
        int entradas = d.estabelecimentos.values().stream().mapToInt(e -> e.notasRecebidas).sum();
        if (d.documentosXml > 0 && saidas == 0) {
            d.avisos.add("Nenhum XML de saída da empresa: ela foi identificada pela destinatária das notas de entrada. Confira o CNPJ "
                    + "acima e envie os XMLs de saída (ou a EFD ICMS/IPI) para projetar as vendas.");
        } else if (d.documentosXml > 0 && entradas == 0 && d.grupos.keySet().stream().noneMatch(g -> g.tipo() == Tipo.COMPRA)) {
            d.avisos.add("Nenhum XML de entrada (notas de compra recebidas pela empresa): sem eles, o crédito das compras não é "
                    + "estimado. Envie as notas de entrada do mesmo período, soltas ou em ZIP/RAR, junto com as de saída.");
        }
        return d;
    }

    /** Meses sem a EFD Contribuições: diz se o PIS e a Cofins vieram das notas ou por que não vieram. */
    private static void avisoPisCofinsNotas(DadosProjecao d) {
        long semEfd = d.pisCofinsNotas.keySet().stream().filter(m -> d.apuracoes.get(m) == null || d.apuracoes.get(m).pis == null).count();
        if (semEfd == 0) {
            return;
        }
        if (d.pisCofinsDasNotas()) {
            d.avisos.add("PIS e Cofins de " + semEfd + " mês(es) sem a EFD Contribuições: preenchidos com o destacado nas notas emitidas "
                    + "(vendas − devoluções; nos serviços das NFS-e, que não destacam, 0,65% e 3% do valor). As notas indicam o regime "
                    + "cumulativo (PIS 0,65% e Cofins 3%), sem crédito nas compras. "
                    + "Receitas sem nota, retenções e ajustes não entram: confira com as guias (DARF).");
        } else if ("1".equals(d.incidencia != null ? d.incidencia : d.incidenciaPelasNotas())) {
            d.avisos.add("PIS e Cofins sem a EFD Contribuições: as notas indicam o regime não cumulativo (PIS 1,65% e Cofins 7,6%), em "
                    + "que o destacado nas vendas não desconta os créditos das compras. Envie a EFD Contribuições ou digite o valor das guias "
                    + "(o destacado aparece embaixo de cada mês só como referência).");
        }
    }

    /**
     * Sem escrituração, a empresa do estudo sai das notas de saída: é quem emitiu e aparece em mais notas (ela está em
     * todas: como emitente nas saídas e como destinatária nas entradas). Um fornecedor emite só as notas dele e não ganha
     * da empresa, mesmo enviando mais notas que ela. Só com notas de entrada (nenhuma saída), a destinatária delas.
     */
    static String empresaPelasNotas(List<DocumentoFiscal> documentos, Map<String, String> completo) {
        Map<String, Integer> presenca = new HashMap<>();
        Map<String, Integer> emitidas = new HashMap<>();
        for (DocumentoFiscal d : documentos) {
            java.util.Set<String> naNota = new HashSet<>();
            for (String c : new String[] { d.emitenteCnpj, d.destinatarioCnpj }) {
                if (c != null && c.length() == 14) {
                    naNota.add(raiz(c));
                    if (!completo.containsKey(raiz(c)) || c.equals(d.emitenteCnpj)) {
                        completo.put(raiz(c), c); // de preferência o CNPJ de quem emitiu (o estabelecimento da saída)
                    }
                }
            }
            naNota.forEach(r -> presenca.merge(r, 1, Integer::sum));
            if (d.emitenteCnpj != null && d.emitenteCnpj.length() == 14) {
                emitidas.merge(raiz(d.emitenteCnpj), 1, Integer::sum);
            }
        }
        // a empresa está em todas as notas; no empate (um fornecedor ou um cliente só), quem tem mais notas de saída
        return presenca.entrySet().stream()
                .max(Map.Entry.<String, Integer>comparingByValue().thenComparing(e -> emitidas.getOrDefault(e.getKey(), 0)))
                .map(e -> completo.get(e.getKey())).orElse(null);
    }

    /** Registro 0000 (primeira linha) de SPED, ECD ou ECF; null se não houver CNPJ. */
    static Cabecalho cabecalho(String formato, String linha) {
        String[] f = linha.split("\\|", -1);
        if (f.length < 8) {
            return null;
        }
        // ECD: |0000|LECD|DT_INI|DT_FIN|NOME|CNPJ|
        // ECF: |0000|LECF|COD_VER|CNPJ|NOME|IND_SIT_INI_PER|SIT_ESPECIAL|PAT_REMAN_CISAO|DT_SIT_ESP|DT_INI|DT_FIN|RETIFICADORA|
        // EFD ICMS/IPI: |0000|COD_VER|COD_FIN|DT_INI|DT_FIN|NOME|CNPJ|  (COD_FIN 1 = retificadora)
        // EFD Contribuições: |0000|COD_VER|TIPO_ESCRIT|IND_SIT_ESP|NUM_REC_ANT|DT_INI|DT_FIN|NOME|CNPJ|  (TIPO_ESCRIT 1 = retificadora)
        boolean icms = f[7].matches(CNPJ);
        String c;
        String nome;
        String periodo;
        boolean retificadora;
        String tipo;
        switch (formato) {
            case "ECD" -> {
                c = f[6];
                nome = f[5];
                periodo = f[3] + "-" + f[4];
                retificadora = false;
                tipo = "ECD";
            }
            case "ECF" -> {
                c = f[4];
                nome = f[5];
                periodo = f.length > 11 ? f[10] + "-" + f[11] : "";
                retificadora = f.length > 12 && "S".equals(f[12]);
                tipo = "ECF";
            }
            default -> {
                c = icms ? f[7] : f.length > 9 ? f[9] : null;
                nome = icms ? f[6] : f[8];
                periodo = icms ? f[4] + "-" + f[5] : f[6] + "-" + f[7];
                retificadora = "1".equals(f[3]);
                tipo = icms ? "EFD ICMS/IPI" : "EFD Contribuições";
            }
        }
        if (c == null || !c.matches(CNPJ)) {
            return null;
        }
        return new Cabecalho(c, nome == null || nome.isBlank() ? null : nome.trim(), tipo + "|" + c + "|" + periodo, retificadora);
    }

    private static Cabecalho cabecalho(Pendente p) {
        if (p.fonte() == null) {
            return null;
        }
        try (InputStream in = p.fonte().abrir()) {
            byte[] b = in.readNBytes(2048);
            return cabecalho(p.formato(), new String(b, StandardCharsets.ISO_8859_1).split("\\R", 2)[0]);
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * A mesma escrituração (tipo, CNPJ completo e período) enviada mais de uma vez conta uma vez só: a retificadora no
     * lugar da original, e o arquivo repetido (ex.: solto e dentro do ZIP) ignorado. Antes, as duas eram somadas e as
     * vendas dobravam sem aviso. PDFs iguais (mesmo conteúdo) também contam uma vez.
     */
    static List<Pendente> semRepetidas(List<Pendente> pendentes, Map<Pendente, Cabecalho> cabecalhos, DadosProjecao d) {
        Map<String, Pendente> escolhida = new LinkedHashMap<>();
        Map<String, String> pdfs = new HashMap<>();
        List<Pendente> r = new ArrayList<>();
        for (Pendente p : pendentes) {
            Cabecalho c = cabecalhos.get(p);
            if (c == null) {
                String hash = "PDF".equals(p.formato()) ? resumo(p.arquivo()) : null;
                String anterior = hash == null ? null : pdfs.putIfAbsent(hash, p.nome());
                if (anterior != null) {
                    d.arquivos.put(p.nome(), "Arquivo repetido (mesmo conteúdo de " + anterior + ") – contado uma vez");
                    d.avisos.add(p.nome() + ": mesmo conteúdo de " + anterior + ", contado uma vez só.");
                } else {
                    r.add(p);
                }
                continue;
            }
            Pendente anterior = escolhida.get(c.escrituracao());
            if (anterior == null) {
                escolhida.put(c.escrituracao(), p);
                r.add(p);
                continue;
            }
            boolean trocar = c.retificadora() && !cabecalhos.get(anterior).retificadora();
            Pendente fica = trocar ? p : anterior;
            Pendente sai = trocar ? anterior : p;
            if (trocar) {
                escolhida.put(c.escrituracao(), p);
                r.set(r.indexOf(anterior), p);
            }
            String motivo = c.retificadora() != cabecalhos.get(anterior).retificadora()
                    ? "substituído pela retificadora " + fica.nome()
                    : "mesma escrituração de " + fica.nome() + " (mesmo CNPJ e período)";
            d.arquivos.put(sai.nome(), "Ignorado: " + motivo);
            d.avisos.add(sai.nome() + ": " + motivo + " – contado uma vez só.");
        }
        return r;
    }

    /** SHA-256 do arquivo (comparação de PDFs repetidos); null se não der para ler. */
    private static String resumo(Path arquivo) {
        if (arquivo == null) {
            return null;
        }
        try (InputStream in = Files.newInputStream(arquivo)) {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
            return java.util.HexFormat.of().formatHex(md.digest());
        } catch (IOException | java.security.NoSuchAlgorithmException e) {
            return null;
        }
    }

    static String raiz(String cnpj) {
        return cnpj == null ? "" : cnpj.length() >= 8 ? cnpj.substring(0, 8) : cnpj;
    }

    /** true: a empresa emitiu; false: recebeu; null: nota entre terceiros. */
    private static Boolean papel(DocumentoFiscal d, String empresa) {
        if (empresa == null) {
            return Boolean.TRUE;
        }
        String r = raiz(empresa);
        if (d.emitenteCnpj != null && raiz(d.emitenteCnpj).equals(r)) {
            return Boolean.TRUE;
        }
        if (d.destinatarioCnpj != null && raiz(d.destinatarioCnpj).equals(r)) {
            return Boolean.FALSE;
        }
        return null;
    }

    /** Conta a nota no estabelecimento da empresa (o emitente, se ela emitiu; o destinatário, se recebeu). */
    private static void registrarNota(DadosProjecao d, DocumentoFiscal doc, boolean propria) {
        String cnpj = propria ? doc.emitenteCnpj : doc.destinatarioCnpj;
        if (cnpj == null || cnpj.length() != 14) {
            return;
        }
        DadosProjecao.Estabelecimento e = d.estabelecimentos.computeIfAbsent(cnpj, DadosProjecao.Estabelecimento::new);
        if (propria) {
            e.notasEmitidas++;
            // a nota emitida traz o endereço do próprio estabelecimento
            if (e.nome == null) {
                e.nome = doc.emitenteNome;
            }
            if (e.uf == null) {
                e.uf = doc.emitenteUf;
            }
            if (e.municipio == null) {
                e.municipio = doc.emitenteMunicipio;
            }
            if (e.nomeMunicipio == null && doc.emitenteMunicipioNome != null && doc.emitenteMunicipio != null
                    && doc.emitenteMunicipio.equals(e.municipio)) {
                e.nomeMunicipio = doc.emitenteMunicipioNome;
            }
        } else {
            e.notasRecebidas++;
            if (e.nome == null) {
                e.nome = doc.destinatarioNome;
            }
        }
    }

    /** SPED, ECD ou ECF: o registro 0000 é do estabelecimento (CNPJ completo). */
    private static void registrarEscrituracao(DadosProjecao d, String tipo, String cnpj, String nome, String uf, Integer municipio) {
        if (cnpj == null || cnpj.length() != 14) {
            return;
        }
        DadosProjecao.Estabelecimento e = d.estabelecimentos.computeIfAbsent(cnpj, DadosProjecao.Estabelecimento::new);
        e.escrituracoes++;
        e.tiposEscrituracao.merge(tipo == null ? "Escrituração" : tipo, 1, Integer::sum);
        // a escrituração é a fonte cadastral: prevalece sobre o que veio das notas
        if (nome != null) {
            e.nome = nome;
        }
        if (uf != null) {
            e.uf = uf;
        }
        if (municipio != null) {
            if (!municipio.equals(e.municipio)) {
                e.nomeMunicipio = null; // o nome que veio das notas era de outro código
            }
            e.municipio = municipio;
        }
    }

    /**
     * Empresa mostrada na tela e município usado no cálculo: o da matriz, se ela está nos arquivos; senão, o do
     * estabelecimento com mais notas. Antes vinha do primeiro arquivo lido, e com matriz e filial em UFs diferentes a
     * projeção mostrava a filial e calculava tudo com o município dela, conforme a ordem do envio (03/12/2026).
     */
    static void escolherPrincipal(DadosProjecao d) {
        DadosProjecao.Estabelecimento p = d.estabelecimentos.values().stream()
                .max(java.util.Comparator.comparing(DadosProjecao.Estabelecimento::matriz)
                        .thenComparingInt(DadosProjecao.Estabelecimento::notas)
                        .thenComparingInt(e -> e.escrituracoes)
                        .thenComparing(e -> e.cnpj, java.util.Comparator.reverseOrder()))
                .orElse(null);
        if (p == null) {
            return;
        }
        d.empresaCnpj = p.cnpj;
        if (p.nome != null) {
            d.empresaNome = p.nome;
        }
        if (p.municipio != null) {
            d.municipio = p.municipio;
            d.uf = p.uf;
        } else if (p.uf != null) {
            d.uf = p.uf;
        }
        if (d.estabelecimentos.size() > 1) {
            List<String> ufs = d.estabelecimentos.values().stream().map(e -> e.uf).filter(java.util.Objects::nonNull)
                    .distinct().toList();
            d.avisos.add(d.estabelecimentos.size() + " estabelecimentos (matriz e filiais) nos arquivos"
                    + (ufs.size() > 1 ? ", em UFs diferentes (" + String.join(", ", ufs) + ")" : "")
                    + ". O resultado sai por estabelecimento e consolidado: "
                    + (p.matriz() ? "a matriz" : "o estabelecimento com mais notas") + " usa o município escolhido na tela; "
                    + "os demais, o próprio município.");
            List<String> soCabecalho = d.estabelecimentos.values().stream().filter(DadosProjecao.Estabelecimento::semMovimento)
                    .map(e -> (e.matriz() ? "a matriz " : "a filial ") + EmpresaService.formatarCnpj(e.cnpj)).toList();
            if (!soCabecalho.isEmpty()) {
                d.avisos.add(String.join(", ", soCabecalho) + (soCabecalho.size() > 1 ? " aparecem" : " aparece")
                        + " só como quem transmite a escrituração (sem notas nem lançamentos próprios): não soma nada no estudo.");
            }
        }
    }

    /** Item de XML como lançamento do ponto de vista da empresa. */
    private static LancamentoFiscal lancamento(DocumentoFiscal doc, ItemFiscal it, boolean propria) {
        boolean nfse = doc.modelo != null && doc.modelo == 91;
        boolean entrada = nfse ? !propria : propria ? Integer.valueOf(0).equals(doc.tipoNota) : true;
        Map<String, BigDecimal> c = new LinkedHashMap<>(it.componentes);
        if (c.isEmpty()) {
            // NFS-e: valor do serviço, desconto incondicional e ISS (sai da base do IBS e da CBS até 2032)
            if (it.valor != null) {
                c.put("vProd", it.valor);
            }
            if (it.desconto != null && it.desconto.signum() != 0) {
                c.put("vDesc", it.desconto);
            }
            if (nfse && it.valorIss != null && it.valorIss.signum() > 0) {
                c.put("vISSQN", it.valorIss);
            }
        }
        boolean simples = !propria && ("1".equals(doc.emitenteCrt) || "2".equals(doc.emitenteCrt) || "4".equals(doc.emitenteCrt)
                || "2".equals(doc.emitenteOpSimpNac) || "3".equals(doc.emitenteOpSimpNac));
        return new LancamentoFiscal(doc.chave, mes(doc.dataHoraEmissao), entrada, nfse ? null : it.cfop, !propria && !nfse,
                doc.modelo, it.ncm, it.nbs, it.cstAtual(), it.cClassTribAtual(), c, "XML", simples, it.descricao);
    }

    private static String cnpjCompleto(String cnpj) {
        return cnpj != null && cnpj.length() == 14 ? cnpj : null;
    }

    /** Natureza do lançamento agregado; null se ficou de fora (sem mês ou sem valores). */
    private static Natureza agregar(DadosProjecao d, LancamentoFiscal l, String estabelecimento) {
        if (l.mes() == null || l.componentes().isEmpty()) {
            return null;
        }
        Natureza n = ClassificadorOperacao.classificar(l);
        if (n.tipo() == Tipo.FORA) {
            DadosProjecao.Soma s = new DadosProjecao.Soma();
            s.componentes.putAll(l.componentes());
            d.foraPorCfop.merge(l.cfop() == null ? "sem CFOP" : l.cfop(), s.valorOperacao(), BigDecimal::add);
            return n;
        }
        Grupo g = new Grupo(l.mes(), n.tipo(), n.categoria(), modeloCalculo(l.modelo()), l.ncm(), l.nbs(), l.cst(), l.cClassTrib(),
                n.tipo() == Tipo.COMPRA && l.fornecedorSimples(), estabelecimento);
        d.grupos.computeIfAbsent(g, k -> new DadosProjecao.Soma()).somar(l.componentes());
        return n;
    }

    /**
     * PIS e Cofins destacados nas vendas (somam) e nas devoluções de vendas (subtraem), do mês e do estabelecimento.
     * A alíquota das vendas indica o regime quando a EFD Contribuições não veio.
     */
    private static void somarPisCofinsNotas(DadosProjecao d, LancamentoFiscal l, Tipo tipo, String estab, BigDecimal aliquota) {
        int sinal = tipo == Tipo.VENDA ? 1 : tipo == Tipo.DEVOLUCAO_VENDA ? -1 : 0;
        if (sinal == 0) {
            return;
        }
        BigDecimal pis = BigDecimal.ZERO;
        BigDecimal cofins = BigDecimal.ZERO;
        BigDecimal baseDev = BigDecimal.ZERO;
        BigDecimal baseServ = BigDecimal.ZERO;
        if (sinal > 0 && l.modelo() != null && l.modelo() == 91) {
            // NFS-e não destaca PIS/Cofins: a receita do serviço entra no cumulativo pelas alíquotas (0,65% e 3%)
            DadosProjecao.Soma s = new DadosProjecao.Soma();
            s.componentes.putAll(l.componentes());
            baseServ = s.valorOperacao();
        } else if (sinal > 0) {
            pis = l.componentes().getOrDefault("vPIS", BigDecimal.ZERO);
            cofins = l.componentes().getOrDefault("vCOFINS", BigDecimal.ZERO);
            if (aliquota != null) {
                d.aliquotasPisNotas.merge(aliquota.stripTrailingZeros().toPlainString(), 1, Integer::sum);
            }
        } else {
            DadosProjecao.Soma s = new DadosProjecao.Soma();
            s.componentes.putAll(l.componentes());
            baseDev = s.valorOperacao().subtract(l.componentes().getOrDefault("vICMS", BigDecimal.ZERO));
        }
        if (pis.signum() == 0 && cofins.signum() == 0 && baseDev.signum() == 0 && baseServ.signum() == 0) {
            return;
        }
        List<DadosProjecao.PisCofinsNotas> destinos = new ArrayList<>();
        destinos.add(d.pisCofinsNotas.computeIfAbsent(l.mes(), k -> new DadosProjecao.PisCofinsNotas()));
        if (estab != null) {
            destinos.add(d.pisCofinsNotasPorEstabelecimento.computeIfAbsent(estab, k -> new java.util.TreeMap<>())
                    .computeIfAbsent(l.mes(), k -> new DadosProjecao.PisCofinsNotas()));
        }
        for (DadosProjecao.PisCofinsNotas x : destinos) {
            x.pis = x.pis.add(pis);
            x.cofins = x.cofins.add(cofins);
            x.baseDevolucoes = x.baseDevolucoes.add(baseDev);
            x.baseServicos = x.baseServicos.add(baseServ);
        }
    }

    /** Modelo usado na calculadora oficial: NF-e 55, NFC-e 65 (inclui cupom e SAT), CT-e 57, NFCom 62, NF3e 66, NFS-e 91. */
    static int modeloCalculo(Integer m) {
        if (m == null) {
            return 55;
        }
        return switch (m) {
            case 65, 59, 2 -> 65;
            case 57, 67, 8, 9, 10, 11, 26, 27 -> 57;
            case 6, 28, 29, 66 -> 66;
            case 21, 22, 62 -> 62;
            case 91 -> 91;
            default -> 55;
        };
    }

    /**
     * Junta a apuração de um arquivo à do mês. As escriturações repetidas já saíram ({@link #semRepetidas}), então
     * cada arquivo aqui é de um estabelecimento: a EFD ICMS/IPI é por estabelecimento, e o ICMS da matriz e das filiais
     * soma (antes, a última sobrescrevia as outras).
     */
    static void juntar(Apuracao destino, Apuracao a) {
        destino.pis = somar(destino.pis, a.pis);
        destino.cofins = somar(destino.cofins, a.cofins);
        destino.icms = somar(destino.icms, a.icms);
        destino.icmsProprio = somar(destino.icmsProprio, a.icmsProprio);
        destino.icmsSt = somar(destino.icmsSt, a.icmsSt);
        destino.icmsDifal = somar(destino.icmsDifal, a.icmsDifal);
        destino.icmsSaldoCredor = somar(destino.icmsSaldoCredor, a.icmsSaldoCredor);
        destino.icmsDebitos = somar(destino.icmsDebitos, a.icmsDebitos);
        destino.icmsCreditos = somar(destino.icmsCreditos, a.icmsCreditos);
        destino.icmsSaldoAnterior = somar(destino.icmsSaldoAnterior, a.icmsSaldoAnterior);
        destino.receitaBruta = somar(destino.receitaBruta, a.receitaBruta);
    }

    /** Soma que mantém null quando nenhum dos dois tem valor (null = arquivo do mês não enviado). */
    private static BigDecimal somar(BigDecimal a, BigDecimal b) {
        return a == null ? b : b == null ? a : a.add(b);
    }

    private static YearMonth mes(String iso) {
        try {
            return iso == null || iso.length() < 10 ? null : YearMonth.from(LocalDate.parse(iso.substring(0, 10)));
        } catch (RuntimeException e) {
            return null;
        }
    }
}
