package br.com.escritorio.hubfiscal.estudo;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import br.com.escritorio.hubfiscal.estudo.EstudoRepositorio.Estudo;

/**
 * Histórico de estudos de uma empresa (cadastro da empresa → Estudos) e o download do PDF guardado. Exige a ferramenta
 * Empresas ou o Simulador Regime Regular (ver Ferramentas): os PDFs trazem dados fiscais do cliente.
 */
@RestController
@RequestMapping("/hub/estudos")
public class EstudoController {

    private final EstudoService estudos;

    public EstudoController(EstudoService estudos) {
        this.estudos = estudos;
    }

    @GetMapping
    public List<Estudo> daEmpresa(@RequestParam String cnpj) {
        return estudos.daEmpresa(cnpj);
    }

    @GetMapping("/{id}/pdf")
    public ResponseEntity<byte[]> pdf(@PathVariable long id) {
        Estudo e = estudos.obter(id);
        byte[] pdf = estudos.pdf(id);
        String data = e.concluidoEm() == null ? "" : "-" + e.concluidoEm().substring(0, 10).replace("-", "");
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_PDF);
        h.setContentDisposition(ContentDisposition.attachment()
                .filename("estudo-reforma-tributaria-" + e.cnpj() + data + ".pdf", StandardCharsets.UTF_8).build());
        return ResponseEntity.ok().headers(h).body(pdf);
    }
}
