package br.com.escritorio.hubfiscal.proxy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriUtils;

import br.com.escritorio.hubfiscal.infra.Api;
import br.com.escritorio.hubfiscal.infra.ApiReceitaClient;
import br.com.escritorio.hubfiscal.infra.ApiResposta;
import br.com.escritorio.hubfiscal.infra.EndpointsReceita;
import br.com.escritorio.hubfiscal.seguranca.Ferramentas;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Repassa chamadas das telas do hub para as calculadoras oficiais, sem alterar
 * método, caminho, query, corpo nem Content-Type.
 * <p>
 * {@code /proxy/rg/...} → Regime Geral; {@code /proxy/sn/...} → Simples Nacional.
 * Assim os computadores do escritório só precisam acessar o hub (porta 8090),
 * e as calculadoras ficam acessíveis apenas na máquina servidora.
 */
@RestController
public class ProxyController {

    private final ApiReceitaClient client;

    public ProxyController(ApiReceitaClient client) {
        this.client = client;
    }

    @RequestMapping("/proxy/{api}/**")
    public ResponseEntity<byte[]> repassar(@PathVariable String api, HttpServletRequest request) throws IOException {
        Api alvo;
        try {
            alvo = Api.of(api);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        }
        // repassa exatamente o caminho que passou pela checagem de permissão (ver Ferramentas.caminhoCanonico),
        // recodificado para a URL: variações como /proxy/RG/..., /proxy/regime-geral/... ou %2D não escapam da regra
        String canonico = Ferramentas.caminhoCanonico(request);
        String prefixo = "/proxy/" + (alvo == Api.RG ? "rg" : "sn");
        if (!canonico.startsWith(prefixo)) {
            return ResponseEntity.notFound().build();
        }
        String caminho = UriUtils.encodePath(canonico.substring(prefixo.length()), StandardCharsets.UTF_8);
        if (request.getQueryString() != null) {
            caminho += "?" + request.getQueryString();
        }
        byte[] corpo = request.getInputStream().readAllBytes();
        ApiResposta resp = client.chamar(alvo, request.getMethod(), caminho, corpo, request.getContentType());

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(resp.contentType()));
        if (resp.aviso() != null) {
            headers.add(EndpointsReceita.CABECALHO_DADOS_SIMULADOS, resp.aviso());
        }
        int status = resp.status() == 0 ? HttpStatus.BAD_GATEWAY.value() : resp.status();
        return ResponseEntity.status(status).headers(headers).body(status >= 400 ? semDetalhesInternos(resp.corpo()) : resp.corpo());
    }

    /** Nome de classe Java na mensagem (ex.: {@code `java.math.BigDecimal`}): detalhe interno da calculadora. */
    private static final java.util.regex.Pattern CLASSE_JAVA = java.util.regex.Pattern.compile("`?\\b(java|javax|jakarta|tools|com|org|br)\\.[\\w$.]+`?");

    /**
     * Erro da calculadora sem os campos que só revelam a estrutura interna ({@code instance}: caminho no servidor da
     * calculadora; {@code type}: endereço http://127.0.0.1/errors/...) e sem nomes de classes Java na mensagem
     * (erros de leitura do JSON). Título, mensagem e a lista de erros oficiais (códigos REG-xxx) continuam como a
     * calculadora devolveu.
     */
    byte[] semDetalhesInternos(byte[] corpo) {
        try {
            Object j = client.mapper().readValue(corpo, Object.class);
            if (j instanceof java.util.Map<?, ?> m) {
                java.util.Map<Object, Object> copia = new java.util.LinkedHashMap<>(m);
                boolean mudou = copia.remove("instance") != null | copia.remove("type") != null;
                if (copia.get("detail") instanceof String d && (CLASSE_JAVA.matcher(d).find() || d.startsWith("JSON parse error: "))) {
                    copia.put("detail", CLASSE_JAVA.matcher(d).find()
                            ? "Os dados enviados estão em formato inválido: algum campo recebeu um valor do tipo errado "
                                    + "(ex.: texto onde se espera número)."
                            : "Os dados enviados estão em formato inválido: " + d.substring("JSON parse error: ".length()));
                    mudou = true;
                }
                if (mudou) {
                    return client.mapper().writeValueAsBytes(copia);
                }
            }
        } catch (RuntimeException e) {
            // não é JSON: devolve como veio
        }
        return corpo;
    }
}
