package br.com.escritorio.hubfiscal.config;

import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Resposta dos erros que não passam pelos controladores (ex.: arquivo estático inexistente, erro antes do Spring MVC),
 * no mesmo formato (RFC 7807) e com o mesmo cuidado do {@link ErroHandler}: nenhum detalhe interno. Substitui o
 * tratador padrão do Spring Boot, que, chamado direto em /error, respondia HTTP 500 com {@code "status": 999}.
 */
@RestController
public class ErroPaginaController implements ErrorController {

    @RequestMapping("/error")
    public ResponseEntity<ProblemDetail> erro(HttpServletRequest req) {
        // sem o atributo do contêiner, não houve erro: alguém abriu /error diretamente
        HttpStatus status = req.getAttribute(RequestDispatcher.ERROR_STATUS_CODE) instanceof Integer s
                && HttpStatus.resolve(s) != null ? HttpStatus.resolve(s) : HttpStatus.NOT_FOUND;
        ProblemDetail p = ProblemDetail.forStatusAndDetail(status, switch (status) {
            case NOT_FOUND -> "Recurso não encontrado.";
            case BAD_REQUEST -> "Requisição inválida.";
            case UNAUTHORIZED -> "Faça login para continuar.";
            case FORBIDDEN -> "Acesso negado.";
            case CONTENT_TOO_LARGE -> "Os arquivos enviados excedem o tamanho máximo permitido.";
            default -> status.is5xxServerError() ? "Ocorreu um erro inesperado. Se persistir, informe ao administrador."
                    : "Não foi possível atender a requisição.";
        });
        p.setTitle(status.getReasonPhrase());
        return ResponseEntity.status(status).body(p);
    }
}
