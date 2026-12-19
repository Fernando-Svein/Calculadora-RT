package br.com.escritorio.hubfiscal.infra;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Apaga, ao iniciar o hub, os temporários de leituras que não terminaram (o hub caiu ou foi reiniciado no meio de um
 * envio): cada leitura apaga os seus no fim, mas uma queda deixava no disco até 15 GB de arquivos tirados de ZIP/RAR.
 * Só os do hub (prefixos abaixo) e com mais de {@link #IDADE_MINIMA}: outro hub na mesma máquina (ex.: o de testes)
 * pode estar lendo os dele.
 */
@Component
public class LimpezaTemporarios {

    private static final Logger log = LoggerFactory.getLogger(LimpezaTemporarios.class);
    static final String[] PREFIXOS = { "hub-projecao-", "hub-rar-" };
    static final Duration IDADE_MINIMA = Duration.ofHours(6);

    @EventListener(ApplicationReadyEvent.class)
    public void aoIniciar() {
        limpar(Path.of(System.getProperty("java.io.tmpdir")), Instant.now().minus(IDADE_MINIMA));
    }

    /** @return quantos arquivos/pastas foram apagados */
    static int limpar(Path pasta, Instant antesDe) {
        int apagados = 0;
        long bytes = 0;
        try (Stream<Path> itens = Files.list(pasta)) {
            for (Path p : (Iterable<Path>) itens::iterator) {
                String nome = p.getFileName().toString();
                boolean doHub = false;
                for (String prefixo : PREFIXOS) {
                    doHub |= nome.startsWith(prefixo);
                }
                if (!doHub) {
                    continue;
                }
                try {
                    FileTime t = Files.getLastModifiedTime(p);
                    if (t.toInstant().isAfter(antesDe)) {
                        continue;
                    }
                    bytes += tamanho(p);
                    apagar(p);
                    apagados++;
                } catch (IOException e) {
                    log.debug("Temporário não apagado: {} ({})", p, e.toString());
                }
            }
        } catch (IOException e) {
            log.warn("Pasta de temporários não lida: {}", e.toString());
            return apagados;
        }
        if (apagados > 0) {
            log.info("Temporários de leituras interrompidas apagados: {} ({} MB)", apagados, bytes / (1024 * 1024));
        }
        return apagados;
    }

    private static long tamanho(Path p) throws IOException {
        if (!Files.isDirectory(p)) {
            return Files.size(p);
        }
        try (Stream<Path> s = Files.walk(p)) {
            return s.filter(Files::isRegularFile).mapToLong(x -> x.toFile().length()).sum();
        }
    }

    private static void apagar(Path p) throws IOException {
        if (!Files.isDirectory(p)) {
            Files.deleteIfExists(p);
            return;
        }
        try (Stream<Path> s = Files.walk(p)) {
            for (Path x : (Iterable<Path>) s.sorted(Comparator.reverseOrder())::iterator) {
                Files.deleteIfExists(x);
            }
        }
    }
}
