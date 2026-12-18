package br.com.escritorio.hubfiscal.pgdas;

import java.io.IOException;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import br.com.escritorio.hubfiscal.config.ErroHandler.ErroNegocio;

/**
 * Leitura do extrato do PGDAS-D para a Precificação (ferramenta "precificacao", ver Ferramentas). O arquivo é lido
 * na memória e descartado: nada é gravado.
 */
@RestController
public class PgdasController {

    /** O extrato tem dezenas de KB; 5 MB cobre qualquer extrato com muitos estabelecimentos. */
    static final long TAMANHO_MAXIMO = 5L * 1024 * 1024;

    @PostMapping("/hub/pgdas/extrato")
    public ExtratoPgdas.Extrato ler(@RequestParam("arquivo") MultipartFile arquivo,
            @RequestParam(required = false) String cnpj) throws IOException {
        if (arquivo == null || arquivo.isEmpty()) {
            throw new ErroNegocio("Selecione o extrato do PGDAS-D em PDF.");
        }
        if (arquivo.getSize() > TAMANHO_MAXIMO) {
            throw new ErroNegocio("O arquivo tem mais de 5 MB: não parece um extrato do PGDAS-D.");
        }
        byte[] bytes = arquivo.getBytes();
        if (bytes.length < 5 || !new String(bytes, 0, 5, java.nio.charset.StandardCharsets.US_ASCII).equals("%PDF-")) {
            throw new ErroNegocio("O arquivo não é um PDF. Envie o \"Extrato do Simples Nacional\" gerado pelo PGDAS-D.");
        }
        return ExtratoPgdas.ler(bytes, cnpj);
    }
}
