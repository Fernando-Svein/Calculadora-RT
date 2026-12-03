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
    private static final long LIMITE_TOTAL = 2L * 1024 * 1024 * 1024;
    private static final long LIMITE_POR_ARQUIVO = 300L * 1024 * 1024;
    private static final int LIMITE_ARQUIVOS = 200_000;
    private static final String CNPJ = SpedParser.CNPJ;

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
        /** Arquivos tirados dos ZIPs e PDFs gravados em disco: apagados no fim da leitura. */
        final List<Path> temporarios = new ArrayList<>();
        Andamento andamento;
        long bytes;
        int arquivos;

        void contar(long n) {
            bytes += n;
            arquivos++;
            if (bytes > LIMITE_TOTAL || arquivos > LIMITE_ARQUIVOS) {
                throw new ErroNegocio("Volume de arquivos acima do limite (2 GB ou 200 mil arquivos). Divida o envio.");
            }
            if (andamento != null) {
                andamento.consumir(n);
            }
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

    public DadosProjecao importar(List<MultipartFile> arquivos, Andamento andamento) {
        if (arquivos == null || arquivos.isEmpty()) {
            throw new ErroNegocio("Nenhum arquivo enviado.");
        }
        Leitura l = new Leitura();
        l.andamento = andamento;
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
            return consolidar(l);
        } finally {
            l.apagarTemporarios();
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
                        Path tmp = l.temporario(zip);
                        processar(l, nome + "/" + e.getName(), () -> Files.newInputStream(tmp), Files.size(tmp), tmp,
                                profundidade + 1);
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
                        // a pasta do RAR é apagada ao fim da extração: cada arquivo vai para um temporário da leitura
                        Path tmp;
                        try (InputStream in = Files.newInputStream(arq)) {
                            tmp = l.temporario(in);
                        }
                        processar(l, nome + "/" + n, () -> Files.newInputStream(tmp), Files.size(tmp), tmp,
                                profundidade + 1);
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
            XmlFiscalParser.Leitura x = XmlFiscalParser.interpretar(nome, c);
            if (x.documento() != null) {
                l.documentos.add(x.documento());
            } else {
                if (x.chaveCancelada() != null) {
                    l.canceladas.add(x.chaveCancelada());
                }
                l.dados.arquivos.put(nome, x.motivo());
            }
            return;
        }
        l.dados.arquivos.put(nome, "Formato não reconhecido – ignorado (aceitos: SPED, ECD, ECF, XML, ZIP, RAR e PDF)");
    }

    // ------------------------------------------------------------------ consolidação

    private DadosProjecao consolidar(Leitura l) {
        DadosProjecao d = l.dados;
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
        String empresa = empresa(l, cabecalhos);
        d.empresaCnpj = empresa;
        List<Pendente> pendentes = semRepetidas(l.pendentes, cabecalhos, d);

        // 1) XMLs (uma vez por chave; canceladas por evento ficam fora)
        Set<String> chavesXml = new HashSet<>();
        boolean temNfse = false;
        for (DocumentoFiscal doc : l.documentos) {
            if (doc.chave != null && !chavesXml.add(doc.chave)) {
                d.documentosDuplicados++;
                d.arquivos.put(doc.arquivo, "Nota repetida (mesma chave) – contada uma vez");
                continue;
            }
            if (doc.situacao != null || doc.chave != null && l.canceladas.contains(doc.chave)) {
                d.arquivos.put(doc.arquivo, "Nota cancelada ou não autorizada – fora da projeção");
                continue;
            }
            Boolean propria = papel(doc, empresa);
            if (propria == null) {
                d.notasDeTerceiros++;
                d.arquivos.put(doc.arquivo, doc.origem + " nº " + doc.numero + " – entre terceiros (a empresa não é emitente nem destinatária)");
                continue;
            }
            temNfse |= doc.modelo != null && doc.modelo == 91;
            d.documentosXml++;
            d.arquivos.put(doc.arquivo, doc.origem + " nº " + doc.numero + " – " + (propria ? "emitida" : "recebida") + " pela empresa, "
                    + doc.itens.size() + " item(ns)");
            preencherEmpresa(d, doc, propria);
            for (ItemFiscal it : doc.itens) {
                agregar(d, lancamento(doc, it, propria));
            }
        }

        // 2) SPEDs e escriturações contábeis
        Map<String, Integer> semXml = new HashMap<>();
        boolean nfse = temNfse;
        int[] servicosSped = { 0 };
        for (Pendente p : pendentes) {
            try {
                switch (p.formato()) {
                    case "SPED" -> {
                        SpedProjecaoParser.Leitura s = SpedProjecaoParser.ler(p.fonte(), lanc -> {
                            if (lanc.chave() != null && chavesXml.contains(lanc.chave())) {
                                semXml.merge("dup", 1, Integer::sum);
                                return;
                            }
                            if (nfse && "A170".equals(lanc.registro())) {
                                servicosSped[0]++;
                                return; // serviços já vieram nos XMLs de NFS-e
                            }
                            agregar(d, lanc);
                        });
                        d.lancamentosSped += s.lancamentos();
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
                        d.inventarios.addAll(s.inventarios());
                        d.arquivos.put(p.nome(), s.tipo() + " de " + s.nome() + " (" + s.dataInicial() + " a " + s.dataFinal() + "): "
                                + s.lancamentos() + " lançamento(s)" + (s.documentosCancelados() > 0 ? ", " + s.documentosCancelados()
                                        + " documento(s) cancelado(s) fora" : ""));
                        s.avisos().forEach(a -> d.avisos.add(p.nome() + ": " + a));
                    }
                    case "ECD", "ECF" -> {
                        ContabilParser.Leitura c = ContabilParser.ler(p.fonte(), p.nome());
                        d.contas.addAll(c.contas());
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
        return d;
    }

    /** Empresa analisada: CNPJ do SPED (ou da ECD/ECF); sem escrituração, o que mais aparece como emitente/destinatário. */
    private static String empresa(Leitura l, Map<Pendente, Cabecalho> cabecalhos) {
        Map<String, Integer> raizes = new LinkedHashMap<>();
        Map<String, String> completo = new HashMap<>();
        Map<String, String> nomes = new HashMap<>();
        for (Pendente p : l.pendentes) {
            Cabecalho cab = cabecalhos.get(p);
            if (cab != null) {
                String cnpj = cab.cnpj();
                raizes.merge(raiz(cnpj), 1000, Integer::sum);
                completo.putIfAbsent(raiz(cnpj), cnpj);
                if (cab.nome() != null) {
                    nomes.putIfAbsent(raiz(cnpj), cab.nome());
                }
            }
        }
        if (raizes.size() > 1) {
            // escriturações de empresas diferentes (raiz do CNPJ): somar misturaria o movimento delas na mesma projeção
            StringBuilder sb = new StringBuilder("Os arquivos são de " + raizes.size()
                    + " empresas diferentes, e a projeção é de uma empresa por vez (matriz e filiais juntas). Envie só os arquivos de uma delas: ");
            raizes.forEach((r, n) -> sb.append(EmpresaService.formatarCnpj(completo.get(r)))
                    .append(nomes.containsKey(r) ? " " + nomes.get(r) : "").append(" (").append(n / 1000).append(" arquivo(s)); "));
            throw new ErroNegocio(sb.substring(0, sb.length() - 2) + ".");
        }
        if (raizes.isEmpty()) {
            for (DocumentoFiscal d : l.documentos) {
                for (String c : new String[] { d.emitenteCnpj, d.destinatarioCnpj }) {
                    if (c != null && c.length() == 14) {
                        raizes.merge(raiz(c), 1, Integer::sum);
                        completo.putIfAbsent(raiz(c), c);
                    }
                }
            }
        }
        return raizes.entrySet().stream().max(Map.Entry.comparingByValue()).map(e -> completo.get(e.getKey())).orElse(null);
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

    private static void preencherEmpresa(DadosProjecao d, DocumentoFiscal doc, boolean propria) {
        if (propria) {
            if (d.empresaNome == null) {
                d.empresaNome = doc.emitenteNome;
            }
            if (d.uf == null) {
                d.uf = doc.emitenteUf;
            }
            if (d.municipio == null) {
                d.municipio = doc.emitenteMunicipio;
            }
        } else if (d.empresaNome == null) {
            d.empresaNome = doc.destinatarioNome;
        }
    }

    /** Item de XML como lançamento do ponto de vista da empresa. */
    private static LancamentoFiscal lancamento(DocumentoFiscal doc, ItemFiscal it, boolean propria) {
        boolean nfse = doc.modelo != null && doc.modelo == 91;
        boolean entrada = nfse ? !propria : propria ? Integer.valueOf(0).equals(doc.tipoNota) : true;
        Map<String, BigDecimal> c = new LinkedHashMap<>(it.componentes);
        if (c.isEmpty()) {
            // NFS-e: valor do serviço e desconto incondicional
            if (it.valor != null) {
                c.put("vProd", it.valor);
            }
            if (it.desconto != null && it.desconto.signum() != 0) {
                c.put("vDesc", it.desconto);
            }
        }
        boolean simples = !propria && ("1".equals(doc.emitenteCrt) || "2".equals(doc.emitenteCrt) || "4".equals(doc.emitenteCrt)
                || "2".equals(doc.emitenteOpSimpNac) || "3".equals(doc.emitenteOpSimpNac));
        return new LancamentoFiscal(doc.chave, mes(doc.dataHoraEmissao), entrada, nfse ? null : it.cfop, !propria && !nfse,
                doc.modelo, it.ncm, it.nbs, it.cstAtual(), it.cClassTribAtual(), c, "XML", simples, it.descricao);
    }

    private static void agregar(DadosProjecao d, LancamentoFiscal l) {
        if (l.mes() == null || l.componentes().isEmpty()) {
            return;
        }
        Natureza n = ClassificadorOperacao.classificar(l);
        if (n.tipo() == Tipo.FORA) {
            DadosProjecao.Soma s = new DadosProjecao.Soma();
            s.componentes.putAll(l.componentes());
            d.foraPorCfop.merge(l.cfop() == null ? "sem CFOP" : l.cfop(), s.valorOperacao(), BigDecimal::add);
            return;
        }
        Grupo g = new Grupo(l.mes(), n.tipo(), n.categoria(), modeloCalculo(l.modelo()), l.ncm(), l.nbs(), l.cst(), l.cClassTrib(),
                n.tipo() == Tipo.COMPRA && l.fornecedorSimples());
        d.grupos.computeIfAbsent(g, k -> new DadosProjecao.Soma()).somar(l.componentes());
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
