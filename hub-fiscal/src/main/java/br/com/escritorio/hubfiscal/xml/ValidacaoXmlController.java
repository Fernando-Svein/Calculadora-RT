package br.com.escritorio.hubfiscal.xml;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import br.com.escritorio.hubfiscal.config.ErroHandler.ErroNegocio;
import br.com.escritorio.hubfiscal.config.ErroHandler.ErroParametro;
import br.com.escritorio.hubfiscal.infra.Api;
import br.com.escritorio.hubfiscal.infra.ApiReceitaClient;
import br.com.escritorio.hubfiscal.infra.ApiResposta;
import br.com.escritorio.hubfiscal.infra.EndpointsReceita;

/**
 * Validação de XML no leiaute (ferramenta "xml-validar"): o hub prepara o envelope que o validador oficial exige
 * ({@link EnvelopeXml}) e repassa à calculadora do Regime Geral, que valida contra os XSD das notas técnicas.
 */
@RestController
public class ValidacaoXmlController {

    private static final Pattern TIPO = Pattern.compile("[a-z0-9-]{2,30}");

    private final ApiReceitaClient api;

    public ValidacaoXmlController(ApiReceitaClient api) {
        this.api = api;
    }

    @PostMapping("/hub/xml/validar")
    public Map<String, Object> validar(@RequestParam String tipo, @RequestParam String subtipo, @RequestBody byte[] xml) {
        if (!TIPO.matcher(tipo).matches() || !("grupo".equals(subtipo) || "nota".equals(subtipo))) {
            throw new ErroParametro("Tipo de documento ou subtipo inválido.");
        }
        if (xml == null || xml.length == 0) {
            throw new ErroParametro("Informe o XML.");
        }
        EnvelopeXml.Envelope env = EnvelopeXml.preparar(xml, tipo, subtipo);
        String q = "?tipo=" + URLEncoder.encode(tipo, StandardCharsets.UTF_8) + "&subtipo=" + subtipo;
        ApiResposta r = api.chamar(Api.RG, "POST", EndpointsReceita.RG_XML_VALIDAR + q, env.xml(), "application/xml");
        if (r.status() == 0 || r.status() >= 500) {
            throw new ErroNegocio("A calculadora oficial não respondeu à validação. Tente de novo em instantes.");
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("valido", r.ok() && "true".equals(r.texto().trim()));
        m.put("ajuste", env.ajuste());
        m.put("mensagem", r.ok() ? null : api.mensagemErro(r));
        return m;
    }
}
