package br.com.escritorio.hubfiscal.infra;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

import br.com.escritorio.hubfiscal.config.HubProperties;
import tools.jackson.databind.json.JsonMapper;

/** Nova tentativa quando a calculadora falha de passagem, e resposta imediata quando ela está fora do ar. */
class ApiReceitaClientTest {

    private long[] antes;

    @BeforeEach
    void esperasCurtas() {
        antes = ApiReceitaClient.ESPERAS_MS;
        ApiReceitaClient.ESPERAS_MS = new long[] { 10, 20 };
    }

    @AfterEach
    void restaurar() {
        ApiReceitaClient.ESPERAS_MS = antes;
    }

    private static ApiReceitaClient cliente(String url) {
        HubProperties p = new HubProperties(url, url, null, 2, 60, null, null, null, null, null, null, null, 1, 5, null, null, 0);
        return new ApiReceitaClient(p, JsonMapper.builder().build());
    }

    @Test
    void respostaIndisponivelUmaVezETentaDeNovo() throws Exception {
        AtomicInteger pedidos = new AtomicInteger();
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.createContext("/api/x", t -> {
            int n = pedidos.incrementAndGet();
            byte[] corpo = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            t.sendResponseHeaders(n == 1 ? 503 : 200, corpo.length);
            t.getResponseBody().write(corpo);
            t.close();
        });
        s.start();
        try {
            ApiResposta r = cliente("http://127.0.0.1:" + s.getAddress().getPort() + "/api").get(Api.RG, "/x");
            assertEquals(200, r.status());
            assertEquals(2, pedidos.get(), "o 503 foi repetido uma vez");
        } finally {
            s.stop(0);
        }
    }

    @Test
    void foraDoArRespondeNaHoraNasChamadasSeguintes() {
        ApiReceitaClient c = cliente("http://127.0.0.1:1/api"); // porta fechada
        ApiResposta primeira = c.get(Api.RG, "/x");
        assertEquals(0, primeira.status());
        long ini = System.nanoTime();
        for (int i = 0; i < 50; i++) {
            assertEquals(0, c.get(Api.RG, "/x").status());
        }
        assertTrue((System.nanoTime() - ini) / 1_000_000 < 500, "as chamadas seguintes não esperam a conexão falhar");
        assertTrue(new String(c.get(Api.RG, "/x").corpo(), StandardCharsets.UTF_8).contains("Calculadora indisponível"));
    }
}
