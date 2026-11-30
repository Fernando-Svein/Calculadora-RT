package br.com.escritorio.hubfiscal.infra;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

/** Proteções de memória: um lote grande por vez na fila e caches com limite. */
class MemoriaTest {

    private static final long MB = 1024 * 1024;

    @Test
    void segundoLoteGrandeEsperaOPrimeiroTerminar() throws Exception {
        FilaLotes fila = new FilaLotes(2, 16 * MB);
        CountDownLatch primeiroGrande = new CountDownLatch(1);
        CountDownLatch liberarPrimeiro = new CountDownLatch(1);
        AtomicBoolean segundoPassou = new AtomicBoolean();

        CompletableFuture<Void> a = CompletableFuture.runAsync(() -> fila.executar(1, null, and -> {
            and.consumir(20 * MB); // passa do limite: ocupa a vaga de lote grande
            primeiroGrande.countDown();
            await(liberarPrimeiro);
            return null;
        }));
        assertTrue(primeiroGrande.await(5, TimeUnit.SECONDS));
        CompletableFuture<Void> b = CompletableFuture.runAsync(() -> fila.executar(2, null, and -> {
            and.consumir(20 * MB); // grande também: espera
            segundoPassou.set(true);
            return null;
        }));
        Thread.sleep(300);
        assertFalse(segundoPassou.get(), "dois lotes grandes ao mesmo tempo derrubavam o hub (OutOfMemoryError)");

        // um lote pequeno não espera pelo grande
        assertNull(CompletableFuture.supplyAsync(() -> fila.executar(3, null, and -> {
            and.consumir(MB);
            return null;
        })).get(5, TimeUnit.SECONDS));

        liberarPrimeiro.countDown();
        a.get(5, TimeUnit.SECONDS);
        b.get(5, TimeUnit.SECONDS);
        assertTrue(segundoPassou.get(), "terminado o primeiro, o segundo lote grande roda");
    }

    @Test
    void vagaDeLoteGrandeELiberadaMesmoComErro() throws Exception {
        FilaLotes fila = new FilaLotes(1, 16 * MB);
        try {
            fila.executar(1, null, and -> {
                and.consumir(20 * MB);
                throw new IllegalStateException("falha no meio do lote");
            });
        } catch (IllegalStateException esperado) {
            // segue
        }
        assertEquals("ok", CompletableFuture.supplyAsync(() -> fila.executar(2, null, and -> {
            and.consumir(20 * MB);
            return "ok";
        })).get(5, TimeUnit.SECONDS));
    }

    @Test
    void cacheDescartaOMenosUsado() {
        CacheLimitado<String, Integer> c = new CacheLimitado<>(3);
        c.put("a", 1);
        c.put("b", 2);
        c.put("c", 3);
        c.get("a"); // usado agora: fica
        c.put("d", 4); // passa do limite: sai "b", o usado há mais tempo
        assertEquals(3, c.size());
        assertNull(c.get("b"));
        assertEquals(1, c.get("a"));
        assertEquals(5, c.computeIfAbsent("e", k -> 5));
        assertEquals(3, c.size());
        assertEquals(1, c.computeIfAbsent("a", k -> 99), "valor já guardado não é recalculado");
    }

    @Test
    void cacheComMuitasChavesNaoCresceSemLimite() {
        CacheLimitado<Integer, byte[]> c = new CacheLimitado<>(100);
        for (int i = 0; i < 100_000; i++) {
            c.computeIfAbsent(i, k -> new byte[16]);
        }
        assertEquals(100, c.size());
    }

    private static void await(CountDownLatch l) {
        try {
            l.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
