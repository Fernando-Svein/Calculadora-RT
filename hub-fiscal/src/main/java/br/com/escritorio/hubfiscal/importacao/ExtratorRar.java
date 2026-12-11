package br.com.escritorio.hubfiscal.importacao;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import br.com.escritorio.hubfiscal.config.ErroHandler.ErroNegocio;

/**
 * Lê arquivos RAR (RAR4 e RAR5) com um programa instalado no servidor, já que o Java não tem leitor de RAR: o 7-Zip
 * ({@code 7z}) ou, sem ele, o {@code bsdtar} (o {@code tar.exe} do Windows 10/11 e o pacote libarchive-tools no Linux).
 * O RAR é descompactado numa pasta temporária, apagada no fim, com os mesmos limites do ZIP (volume total, quantidade
 * de arquivos e tempo). Pastas e subpastas de dentro do RAR são percorridas; atalhos (links) são ignorados.
 */
public final class ExtratorRar {

    private static final Logger log = LoggerFactory.getLogger(ExtratorRar.class);
    private static final long TEMPO_MAXIMO_MS = TimeUnit.MINUTES.toMillis(10);

    /** Recebe cada arquivo de dentro do RAR: o caminho relativo (com as pastas, separadas por "/") e o arquivo em disco. */
    @FunctionalInterface
    public interface Destino {
        void arquivo(String nome, Path arquivo) throws IOException;
    }

    /** Quantos arquivos foram entregues e, se houve problema, o aviso para o usuário (null: tudo certo). */
    public record Resultado(int arquivos, String aviso) {
    }

    private record Ferramenta(Path exe, boolean seteZip) {
    }

    private static volatile Ferramenta ferramenta;
    private static volatile boolean procurada;

    private ExtratorRar() {
    }

    /** RAR4 ("Rar!\x1A\x07\x00") ou RAR5 ("Rar!\x1A\x07\x01\x00"). */
    public static boolean pareceRar(byte[] inicio) {
        return inicio != null && inicio.length >= 7 && inicio[0] == 'R' && inicio[1] == 'a' && inicio[2] == 'r'
                && inicio[3] == '!' && inicio[4] == 0x1A && inicio[5] == 0x07 && (inicio[6] == 0 || inicio[6] == 1);
    }

    /** Se há um programa para abrir RAR neste servidor. */
    public static boolean disponivel() {
        return localizar() != null;
    }

    /**
     * Descompacta o RAR e entrega cada arquivo ao destino, em ordem de nome. O destino deve ler ou copiar o arquivo na
     * hora: a pasta temporária é apagada quando este método termina.
     *
     * @param limiteBytes   volume descompactado máximo (o que resta do limite do lote)
     * @param limiteArquivos quantidade máxima de arquivos (o que resta do limite do lote)
     */
    public static Resultado extrair(SpedParser.Fonte fonte, long limiteBytes, int limiteArquivos, Destino destino)
            throws IOException {
        Ferramenta f = localizar();
        if (f == null) {
            return new Resultado(0, "não foi possível abrir o RAR: falta o 7-Zip no servidor. Envie em ZIP ou peça ao "
                    + "administrador para instalar o 7-Zip (no Linux, sudo bash hub.sh atualizar-hub instala).");
        }
        Path rar = Files.createTempFile("hub-rar-", ".rar");
        Path pasta = Files.createTempDirectory("hub-rar-");
        Path saida = Files.createTempFile("hub-rar-", ".log");
        try {
            try (InputStream in = fonte.abrir()) {
                Files.copy(in, rar, StandardCopyOption.REPLACE_EXISTING);
            }
            List<String> cmd = f.seteZip()
                    // x: com as pastas; -y: sem perguntas; -p-: senha fixa (RAR protegido falha em vez de pedir senha)
                    ? List.of(f.exe().toString(), "x", "-y", "-p-", "-bd", "-o" + pasta, "--", rar.toString())
                    : List.of(f.exe().toString(), "-x", "-f", rar.toString(), "-C", pasta.toString());
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(saida.toFile()).start();
            p.getOutputStream().close(); // nada a responder: se o programa pedir algo, falha
            long inicio = System.currentTimeMillis();
            String interrompido = null;
            while (!p.waitFor(300, TimeUnit.MILLISECONDS)) {
                long[] uso = uso(pasta);
                if (uso[0] > limiteBytes || uso[1] > limiteArquivos) {
                    p.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
                    throw new ErroNegocio("Volume de arquivos acima do limite (tamanho descompactado ou quantidade de arquivos). Divida o envio: por exemplo, uma empresa ou um período por vez.");
                }
                if (System.currentTimeMillis() - inicio > TEMPO_MAXIMO_MS) {
                    p.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
                    interrompido = "o RAR levou mais de 10 minutos para abrir e a leitura foi interrompida";
                    break;
                }
            }
            long[] uso = uso(pasta);
            if (uso[0] > limiteBytes || uso[1] > limiteArquivos) {
                throw new ErroNegocio("Volume de arquivos acima do limite (tamanho descompactado ou quantidade de arquivos). Divida o envio: por exemplo, uma empresa ou um período por vez.");
            }
            int codigo = interrompido != null ? -1 : p.exitValue();
            // 7-Zip: 1 = aviso (ex.: um arquivo não pôde ser gravado); 2 ou mais = erro
            boolean falhou = interrompido != null || (f.seteZip() ? codigo >= 2 : codigo != 0);
            String mensagem = falhou ? resumo(saida) : "";
            if (falhou) {
                log.warn("RAR com erro ({}): código {}: {}", f.exe(), codigo, mensagem);
            }
            List<Path> arquivos = new ArrayList<>();
            int[] vazios = new int[1];
            Files.walkFileTree(pasta, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path a, BasicFileAttributes at) {
                    if (at.isRegularFile()) { // não segue atalhos: um link no RAR não aponta para fora da pasta
                        // com erro, o programa deixa vazios os arquivos que não conseguiu descompactar
                        if (falhou && at.size() == 0) {
                            vazios[0]++;
                        } else {
                            arquivos.add(a);
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
            arquivos.sort(Comparator.comparing(Path::toString));
            for (Path a : arquivos) {
                if (!a.toRealPath(LinkOption.NOFOLLOW_LINKS).startsWith(pasta.toRealPath())) {
                    continue;
                }
                destino.arquivo(pasta.relativize(a).toString().replace(File.separatorChar, '/'), a);
            }
            String aviso = null;
            if (interrompido != null) {
                aviso = interrompido + "; foram lidos " + arquivos.size() + " arquivo(s).";
            } else if (falhou && mensagem.toLowerCase(java.util.Locale.ROOT).contains("unsupported")) {
                aviso = "o leitor de RAR deste servidor (" + f.exe().getFileName() + ") não descompacta este formato"
                        + (vazios[0] > 0 ? " (" + vazios[0] + " arquivo(s) não lido(s))" : "") + ". Peça ao "
                        + "administrador para rodar o atualizar-hub, que instala o 7-Zip oficial, ou envie em ZIP.";
            } else if (falhou) {
                aviso = arquivos.isEmpty()
                        ? "não foi possível abrir o RAR (protegido por senha, danificado ou incompleto)."
                        : "RAR incompleto ou danificado. Foram lidos " + arquivos.size()
                                + " arquivo(s); gere o RAR de novo para conferir os demais.";
            }
            return new Resultado(arquivos.size(), aviso);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("leitura do RAR interrompida", e);
        } finally {
            apagar(pasta);
            Files.deleteIfExists(rar);
            Files.deleteIfExists(saida);
        }
    }

    /** {bytes, arquivos} já gravados na pasta. */
    private static long[] uso(Path pasta) throws IOException {
        long[] r = new long[2];
        Files.walkFileTree(pasta, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path a, BasicFileAttributes at) {
                r[0] += at.size();
                r[1]++;
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path a, IOException e) {
                return FileVisitResult.CONTINUE; // arquivo sendo gravado neste instante
            }
        });
        return r;
    }

    private static String resumo(Path saida) {
        try {
            String s = Files.readString(saida, StandardCharsets.ISO_8859_1).strip();
            return s.length() > 500 ? s.substring(s.length() - 500) : s;
        } catch (IOException e) {
            return "";
        }
    }

    private static void apagar(Path pasta) {
        try (Stream<Path> s = Files.walk(pasta)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    log.warn("Temporário do RAR não apagado: {}", p);
                }
            });
        } catch (IOException e) {
            log.warn("Pasta temporária do RAR não apagada: {}", pasta);
        }
    }

    /** 7-Zip primeiro (lê RAR5 em qualquer versão recente); bsdtar como alternativa. */
    private static Ferramenta localizar() {
        if (procurada) {
            return ferramenta;
        }
        synchronized (ExtratorRar.class) {
            if (!procurada) {
                ferramenta = procurar();
                procurada = true;
                log.info("Leitura de RAR: {}", ferramenta == null ? "indisponível (instale o 7-Zip)" : ferramenta.exe());
            }
            return ferramenta;
        }
    }

    private static Ferramenta procurar() {
        boolean windows = File.separatorChar == '\\';
        List<Path> seteZip = new ArrayList<>();
        if (windows) {
            for (String pf : new String[] { System.getenv("ProgramFiles"), System.getenv("ProgramFiles(x86)") }) {
                if (pf != null) {
                    seteZip.add(Path.of(pf, "7-Zip", "7z.exe"));
                }
            }
        }
        if (!windows) {
            seteZip.add(Path.of("/usr/local/bin/7zz")); // 7-Zip oficial, instalado pelo hub.sh (já com RAR)
        }
        // 7zz (oficial) antes de 7z: o "7z" dos pacotes Debian/Ubuntu vem sem o módulo de RAR
        seteZip.addAll(noPath(windows ? "7zz.exe" : "7zz"));
        seteZip.addAll(noPath(windows ? "7z.exe" : "7z"));
        for (Path p : seteZip) {
            if (Files.isExecutable(p)) {
                return new Ferramenta(p, true);
            }
        }
        List<Path> bsdtar = new ArrayList<>(noPath(windows ? "bsdtar.exe" : "bsdtar"));
        if (windows && System.getenv("SystemRoot") != null) {
            bsdtar.add(Path.of(System.getenv("SystemRoot"), "System32", "tar.exe")); // o tar do Windows é o bsdtar
        }
        for (Path p : bsdtar) {
            if (Files.isExecutable(p)) {
                return new Ferramenta(p, false);
            }
        }
        return null;
    }

    private static List<Path> noPath(String nome) {
        List<Path> r = new ArrayList<>();
        String path = System.getenv("PATH");
        if (path != null) {
            for (String d : path.split(File.pathSeparator)) {
                if (!d.isBlank()) {
                    try {
                        r.add(Path.of(d.strip(), nome));
                    } catch (RuntimeException e) {
                        // pasta inválida no PATH: ignorada
                    }
                }
            }
        }
        return r;
    }
}
