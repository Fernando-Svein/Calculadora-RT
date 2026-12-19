package br.com.escritorio.hubfiscal.infra;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LimpezaTemporariosTest {

    @Test
    void apagaSoOsTemporariosAntigosDoHub(@TempDir Path pasta) throws Exception {
        FileTime velho = FileTime.from(Instant.now().minus(Duration.ofDays(1)));
        Path antigo = Files.writeString(pasta.resolve("hub-projecao-1.tmp"), "x");
        Files.setLastModifiedTime(antigo, velho);
        Path rar = Files.createDirectory(pasta.resolve("hub-rar-123"));
        Files.writeString(rar.resolve("nota.xml"), "<x/>");
        Files.setLastModifiedTime(rar, velho);
        Path recente = Files.writeString(pasta.resolve("hub-projecao-2.tmp"), "x"); // leitura em andamento
        Path outro = Files.writeString(pasta.resolve("outro-programa.tmp"), "x");
        Files.setLastModifiedTime(outro, velho);

        assertEquals(2, LimpezaTemporarios.limpar(pasta, Instant.now().minus(LimpezaTemporarios.IDADE_MINIMA)));
        assertFalse(Files.exists(antigo));
        assertFalse(Files.exists(rar));
        assertTrue(Files.exists(recente));
        assertTrue(Files.exists(outro));
    }
}
