package br.com.escritorio.hubfiscal.projecao;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;

import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import br.com.escritorio.hubfiscal.config.ErroHandler.ErroNegocio;
import br.com.escritorio.hubfiscal.empresa.EmpresaService;
import br.com.escritorio.hubfiscal.importacao.BalancetePdfParser;
import br.com.escritorio.hubfiscal.importacao.ContabilParser;
import br.com.escritorio.hubfiscal.importacao.DocumentoFiscal;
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

    private static final long LIMITE_TOTAL = 2L * 1024 * 1024 * 1024;
    private static final long LIMITE_POR_ARQUIVO = 300L * 1024 * 1024;
    private static final int LIMITE_ARQUIVOS = 200_000;

    /** Arquivo a ler depois dos XMLs: SPED fiscal, escrituração contábil ou PDF. */
    private record Pendente(String nome, String formato, SpedParser.Fonte fonte, byte[] bytes) {
    }

    private static final class Leitura {
        final DadosProjecao dados = new DadosProjecao();
        final List<DocumentoFiscal> documentos = new ArrayList<>();
        final List<Pendente> pendentes = new ArrayList<>();
        final Set<String> canceladas = new HashSet<>();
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
    }

    public DadosProjecao importar(List<MultipartFile> arquivos, Andamento andamento) {
        if (arquivos == null || arquivos.isEmpty()) {
            throw new ErroNegocio("Nenhum arquivo enviado.");
        }
        Leitura l = new Leitura();
        l.andamento = andamento;
        for (MultipartFile f : arquivos) {
            String nome = f.getOriginalFilename() == null ? "arquivo" : f.getOriginalFilename();
            if (f.isEmpty()) {
                l.dados.arquivos.put(nome, "Arquivo vazio – ignorado");
                continue;
            }
            try {
                byte[] inicio;
                try (InputStream in = f.getInputStream()) {
                    inicio = in.readNBytes(16);
                }
                String contabil = ContabilParser.formato(inicio);
                if (contabil != null || SpedParser.pareceSped(inicio)) {
                    // SPED enviado direto: lido em fluxo do arquivo recebido, sem carregá-lo inteiro na memória
                    l.contar(f.getSize());
                    l.pendentes.add(new Pendente(nome, contabil == null ? "SPED" : contabil, f::getInputStream, null));
                } else {
                    try (InputStream in = f.getInputStream()) {
                        processar(l, nome, in.readAllBytes(), 0);
                    }
                }
            } catch (IOException e) {
                l.dados.avisos.add(nome + ": não foi possível ler (" + e.getMessage() + ")");
            }
        }
        return consolidar(l);
    }

    private void processar(Leitura l, String nome, byte[] c, int profundidade) throws IOException {
        l.contar(c.length);
        if (c.length > 4 && c[0] == 'P' && c[1] == 'K' && c[2] == 3 && c[3] == 4) {
            if (profundidade > 3) {
                l.dados.arquivos.put(nome, "ZIP aninhado demais – ignorado");
                return;
            }
            int n = 0;
            try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(c))) {
                ZipEntry e;
                while ((e = zip.getNextEntry()) != null) {
                    if (!e.isDirectory()) {
                        processar(l, nome + "/" + e.getName(), lerLimitado(zip), profundidade + 1);
                        n++;
                    }
                }
            } catch (ZipException | java.io.EOFException ex) {
                l.dados.avisos.add(nome + ": ZIP incompleto ou corrompido. Foram lidos " + n + " arquivo(s) antes do erro.");
            }
            l.dados.arquivos.put(nome, "ZIP com " + n + " arquivo(s)");
            return;
        }
        String contabil = ContabilParser.formato(c.length > 16 ? java.util.Arrays.copyOf(c, 16) : c);
        if (contabil != null || SpedParser.pareceSped(c)) {
            l.pendentes.add(new Pendente(nome, contabil == null ? "SPED" : contabil, () -> new ByteArrayInputStream(c), null));
            return;
        }
        if (BalancetePdfParser.parecePdf(c)) {
            l.pendentes.add(new Pendente(nome, "PDF", null, c));
            return;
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
        l.dados.arquivos.put(nome, "Formato não reconhecido – ignorado (aceitos: SPED, ECD, ECF, XML, ZIP e PDF)");
    }

    private static byte[] lerLimitado(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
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
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ consolidação

    private DadosProjecao consolidar(Leitura l) {
        DadosProjecao d = l.dados;
        if (l.andamento != null) {
            l.andamento.etapa("Lendo os arquivos e agregando o movimento", 0);
        }
        String empresa = empresa(l);
        d.empresaCnpj = empresa;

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
        for (Pendente p : l.pendentes) {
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
                        if (s.cnpj() != null && empresa != null && !raiz(s.cnpj()).equals(raiz(empresa))) {
                            d.avisos.add(p.nome() + ": SPED de outra empresa (" + s.cnpj() + ") – o movimento foi somado; confira os arquivos.");
                        }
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
                        BalancetePdfParser.Leitura b = BalancetePdfParser.ler(p.bytes(), p.nome());
                        d.contas.addAll(b.contas());
                        d.arquivos.put(p.nome(), "PDF contábil: " + b.contas().size() + " conta(s) reconhecida(s)"
                                + (b.periodoInicial() == null ? "" : " (" + b.periodoInicial() + " a " + b.periodoFinal() + ")"));
                        b.avisos().forEach(a -> d.avisos.add(p.nome() + ": " + a));
                    }
                    default -> {
                        // não há outro formato pendente
                    }
                }
            } catch (IOException | IllegalArgumentException e) {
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
    private static String empresa(Leitura l) {
        Map<String, Integer> raizes = new LinkedHashMap<>();
        Map<String, String> completo = new HashMap<>();
        Map<String, String> nomes = new HashMap<>();
        for (Pendente p : l.pendentes) {
            String[] cab = cabecalho(p);
            if (cab != null) {
                String cnpj = cab[0];
                raizes.merge(raiz(cnpj), 1000, Integer::sum);
                completo.putIfAbsent(raiz(cnpj), cnpj);
                if (cab[1] != null) {
                    nomes.putIfAbsent(raiz(cnpj), cab[1]);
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

    /** CNPJ e nome do registro 0000 (primeira linha) de SPED, ECD ou ECF; null se não houver CNPJ. */
    private static String[] cabecalho(Pendente p) {
        if (p.fonte() == null) {
            return null;
        }
        try (InputStream in = p.fonte().abrir()) {
            byte[] b = in.readNBytes(2048);
            String linha = new String(b, StandardCharsets.ISO_8859_1).split("\\R", 2)[0];
            String[] f = linha.split("\\|", -1);
            if (f.length < 8) {
                return null;
            }
            // ECD: |0000|LECD|DT_INI|DT_FIN|NOME|CNPJ|  ECF: |0000|LECF|COD_VER|CNPJ|NOME|
            // EFD ICMS/IPI: |0000|VER|FIN|DT_INI|DT_FIN|NOME|CNPJ|  EFD Contribuições: |...|DT_INI|DT_FIN|NOME|CNPJ| (8 e 9)
            boolean icms = f[7].matches("\\d{14}");
            String c = switch (p.formato()) {
                case "ECD" -> f[6];
                case "ECF" -> f[4];
                default -> icms ? f[7] : f.length > 9 ? f[9] : null;
            };
            String nome = switch (p.formato()) {
                case "ECD" -> f[5];
                case "ECF" -> f[5];
                default -> icms ? f[6] : f[8];
            };
            return c != null && c.matches("[0-9A-Z]{14}") ? new String[] { c, nome == null || nome.isBlank() ? null : nome.trim() } : null;
        } catch (IOException e) {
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

    private static void juntar(Apuracao destino, Apuracao a) {
        if (a.pis != null) {
            destino.pis = a.pis;
        }
        if (a.cofins != null) {
            destino.cofins = a.cofins;
        }
        if (a.icms != null) {
            destino.icms = a.icms;
            destino.icmsProprio = a.icmsProprio;
            destino.icmsSt = a.icmsSt;
            destino.icmsDifal = a.icmsDifal;
            destino.icmsSaldoCredor = a.icmsSaldoCredor;
            destino.icmsDebitos = a.icmsDebitos;
            destino.icmsCreditos = a.icmsCreditos;
            destino.icmsSaldoAnterior = a.icmsSaldoAnterior;
        }
        if (a.receitaBruta != null) {
            destino.receitaBruta = Valores.zeroSeNulo(destino.receitaBruta).add(a.receitaBruta);
        }
    }

    private static YearMonth mes(String iso) {
        try {
            return iso == null || iso.length() < 10 ? null : YearMonth.from(LocalDate.parse(iso.substring(0, 10)));
        } catch (RuntimeException e) {
            return null;
        }
    }
}
