package br.com.escritorio.hubfiscal.infra;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import br.com.escritorio.hubfiscal.config.HubProperties;
import tools.jackson.databind.json.JsonMapper;

/**
 * Avisos de segurança e de falha (IP ou conta bloqueados por tentativas de login, limite de uso atingido, erro interno).
 * <p>
 * Todo aviso vai para o log com o marcador {@code [ALERTA]} (fácil de filtrar e de vigiar com o fail2ban). Com
 * {@code hub.alertas-url} configurada, também é enviado para lá: ntfy (texto), Discord ou Slack (JSON pelo endereço)
 * ou qualquer endereço que aceite POST de texto. O mesmo assunto é enviado no máximo uma vez a cada 10 minutos, para
 * um ataque não virar uma enxurrada de mensagens; o envio roda em segundo plano e uma falha não afeta o hub.
 */
@Service
public class AlertaService {

    private static final Logger log = LoggerFactory.getLogger(AlertaService.class);
    private static final Duration INTERVALO = Duration.ofMinutes(10);

    private final String url;
    private final Map<String, Instant> ultimoEnvio = new ConcurrentHashMap<>();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final JsonMapper json = JsonMapper.builder().build();

    public AlertaService(HubProperties props) {
        String u = props.alertasUrl();
        this.url = u == null || u.isBlank() || "desativada".equalsIgnoreCase(u.trim()) ? null : u.trim();
    }

    public boolean envioConfigurado() {
        return url != null;
    }

    /** Registra o aviso e, se houver destino configurado e o assunto não foi avisado há pouco, envia. */
    public void avisar(String assunto, String mensagem) {
        log.warn("[ALERTA] {}: {}", assunto, mensagem);
        if (url == null) {
            return;
        }
        Instant agora = Instant.now();
        Instant anterior = ultimoEnvio.get(assunto);
        if (anterior != null && agora.isBefore(anterior.plus(INTERVALO))) {
            return;
        }
        ultimoEnvio.put(assunto, agora);
        String texto = "Hub Fiscal – " + assunto + ": " + mensagem;
        Thread.ofVirtual().start(() -> enviar(texto));
    }

    void enviar(String texto) {
        try {
            HttpRequest.Builder rq = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10));
            if (url.contains("discord.com/api/webhooks")) {
                rq.header("Content-Type", "application/json").POST(corpoJson(Map.of("content", texto)));
            } else if (url.contains("hooks.slack.com")) {
                rq.header("Content-Type", "application/json").POST(corpoJson(Map.of("text", texto)));
            } else {
                rq.header("Content-Type", "text/plain; charset=utf-8")
                        .POST(HttpRequest.BodyPublishers.ofString(texto, StandardCharsets.UTF_8));
            }
            HttpResponse<Void> r = http.send(rq.build(), HttpResponse.BodyHandlers.discarding());
            if (r.statusCode() >= 300) {
                log.warn("Aviso não aceito pelo destino (HTTP {})", r.statusCode());
            }
        } catch (Exception e) {
            log.warn("Aviso não enviado: {}", e.getMessage());
        }
    }

    private HttpRequest.BodyPublisher corpoJson(Map<String, String> corpo) {
        return HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(corpo));
    }

    @Scheduled(fixedDelay = 30 * 60 * 1000)
    public void limpar() {
        Instant limite = Instant.now().minus(INTERVALO);
        ultimoEnvio.entrySet().removeIf(e -> e.getValue().isBefore(limite));
    }
}
