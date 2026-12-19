package br.com.escritorio.hubfiscal.infra;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import br.com.escritorio.hubfiscal.config.HubProperties;
import tools.jackson.databind.ObjectMapper;

/**
 * Cliente HTTP das calculadoras oficiais (Regime Geral e Simples Nacional): o único ponto
 * do hub que fala com elas. As URLs base vêm de {@link HubProperties}; os caminhos usados
 * pelo servidor estão em {@link EndpointsReceita}. As calculadoras rodam localmente e não
 * exigem autenticação.
 * <p>
 * Não lança exceção em erros HTTP: devolve sempre {@link ApiResposta}, para que
 * o chamador decida (o hub mostra os erros da calculadora ao usuário). Quando a
 * calculadora está fora do ar, devolve status 0 com uma mensagem explicativa.
 */
@Component
public class ApiReceitaClient {

    private static final Duration TIMEOUT = Duration.ofSeconds(60);

    private final HubProperties props;
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    public ApiReceitaClient(HubProperties props, ObjectMapper mapper) {
        this.props = props;
        this.mapper = mapper;
    }

    /** URL base da calculadora, sem barra final. */
    public String baseUrl(Api api) {
        String base = api == Api.RG ? props.apiRegimeGeral() : props.apiSimplesNacional();
        return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }

    /** Executa uma chamada genérica (usada pelo proxy e pelos serviços). */
    public ApiResposta chamar(Api api, String metodo, String caminhoEQuery, byte[] corpo, String contentType) {
        String caminho = caminhoEQuery.startsWith("/") ? caminhoEQuery : "/" + caminhoEQuery;
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(baseUrl(api) + caminho)).timeout(TIMEOUT);
        boolean temCorpo = corpo != null && corpo.length > 0;
        if (temCorpo) {
            req.header("Content-Type", contentType == null ? "application/json" : contentType);
        }
        req.method(metodo.toUpperCase(),
                temCorpo ? HttpRequest.BodyPublishers.ofByteArray(corpo) : HttpRequest.BodyPublishers.noBody());
        Instant fora = foraDoAr.get(api);
        if (fora != null && Instant.now().isBefore(fora)) {
            // caiu há pouco: responde na hora, em vez de cada bloco de um estudo esperar a conexão falhar
            return indisponivel(api, new java.net.ConnectException("sem resposta nos últimos segundos"));
        }
        HttpRequest pedido = req.build();
        for (int tentativa = 0;; tentativa++) {
            try {
                HttpResponse<byte[]> resp = http.send(pedido, HttpResponse.BodyHandlers.ofByteArray());
                int st = resp.statusCode();
                if ((st == 502 || st == 503 || st == 504) && tentativa == 0) {
                    esperar(ESPERAS_MS[0]); // calculadora iniciando ou sobrecarregada: uma tentativa a mais
                    continue;
                }
                foraDoAr.remove(api);
                String ct = resp.headers().firstValue("Content-Type").orElse("application/json");
                String aviso = resp.headers().firstValue(EndpointsReceita.CABECALHO_DADOS_SIMULADOS).orElse(null);
                return new ApiResposta(st, resp.body(), ct, aviso);
            } catch (java.net.http.HttpTimeoutException e) {
                return indisponivel(api, e); // lenta, não fora do ar: repetir só triplicaria a espera
            } catch (IOException e) {
                // conexão recusada ou cortada (ex.: reinício da calculadora): tenta de novo com espera crescente
                if (tentativa < ESPERAS_MS.length) {
                    esperar(ESPERAS_MS[tentativa]);
                    continue;
                }
                foraDoAr.put(api, Instant.now().plus(FORA_DO_AR));
                log.warn("Calculadora {} sem resposta depois de {} tentativas: {}", api, tentativa + 1, e.toString());
                return indisponivel(api, e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return indisponivel(api, e);
            }
        }
    }

    /** Esperas antes de cada nova tentativa quando a conexão falha (ms). */
    static long[] ESPERAS_MS = { 1000, 2000 };
    /** Depois de falhar todas as tentativas, por quanto tempo as chamadas respondem "indisponível" sem tentar. */
    static final java.time.Duration FORA_DO_AR = java.time.Duration.ofSeconds(15);
    private final Map<Api, Instant> foraDoAr = new java.util.concurrent.ConcurrentHashMap<>();
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ApiReceitaClient.class);

    private static void esperar(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private ApiResposta indisponivel(Api api, Exception e) {
        String nome = api == Api.RG ? "Regime Geral" : "Simples Nacional";
        String msg = "{\"title\":\"Calculadora indisponível\",\"detail\":\"A calculadora oficial do " + nome
                + " não respondeu em " + baseUrl(api) + ". Verifique se ela está em execução. ("
                + e.getClass().getSimpleName() + ")\"}";
        return new ApiResposta(0, msg.getBytes(StandardCharsets.UTF_8), "application/json", null);
    }

    /** GET em {@code caminhoEQuery} (ex.: {@code EndpointsReceita.RG_NCM + "?ncm=..."}). */
    public ApiResposta get(Api api, String caminhoEQuery) {
        return chamar(api, "GET", caminhoEQuery, null, null);
    }

    /** POST com {@code corpo} serializado em JSON. */
    public ApiResposta postJson(Api api, String caminho, Object corpo) {
        return postJson(api, caminho, paraJson(corpo));
    }

    /** Corpo já serializado (ex.: o mesmo usado como chave de cache). */
    public ApiResposta postJson(Api api, String caminho, byte[] json) {
        return chamar(api, "POST", caminho, json, "application/json");
    }

    /** O objeto em JSON, como é enviado à calculadora. */
    public byte[] paraJson(Object corpo) {
        return mapper.writeValueAsBytes(corpo);
    }

    /** Texto do erro devolvido pela calculadora (ProblemDetail com listas {@code erros}/{@code errors}). */
    public String mensagemErro(ApiResposta r) {
        Object j = json(r);
        StringBuilder sb = new StringBuilder();
        String t = J.str(j, "title");
        String det = J.str(j, "detail");
        sb.append(t == null ? "HTTP " + r.status() : t);
        if (det != null) {
            sb.append(" – ").append(det);
        }
        for (Object e : J.list(j, "erros")) {
            sb.append(" | ").append(J.str(e, "code")).append(": ").append(J.str(e, "detail"));
        }
        for (Object e : J.list(j, "errors")) {
            sb.append(" | ").append(J.str(e, "detail"));
        }
        return sb.toString();
    }

    /** Converte o corpo JSON em Map/List/valores simples (null se vazio ou inválido). */
    public Object json(ApiResposta resposta) {
        if (resposta.corpo() == null || resposta.corpo().length == 0) {
            return null;
        }
        try {
            return mapper.readValue(resposta.corpo(), Object.class);
        } catch (RuntimeException e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    public List<Object> jsonLista(ApiResposta resposta) {
        Object o = json(resposta);
        return o instanceof List<?> l ? (List<Object>) l : List.of();
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> jsonObjeto(ApiResposta resposta) {
        Object o = json(resposta);
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    public ObjectMapper mapper() {
        return mapper;
    }
}
