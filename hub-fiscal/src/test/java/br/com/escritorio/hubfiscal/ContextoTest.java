package br.com.escritorio.hubfiscal;

import static org.junit.jupiter.api.Assertions.assertNotNull;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import br.com.escritorio.hubfiscal.infra.FilaLotes;
import br.com.escritorio.hubfiscal.xml.ValidacaoXmlController;

/**
 * O hub inteiro sobe (todos os componentes do Spring são criados), com bancos temporários e sem as calculadoras no
 * ar. Pega erros que os testes de unidade não veem: um componente com dois construtores, por exemplo, compilava e
 * passava nos testes, mas impedia o hub de iniciar.
 */
@SpringBootTest(properties = {
        "hub.banco-usuarios=${java.io.tmpdir}/hub-contexto-teste/usuarios.db",
        "hub.banco-empresas=${java.io.tmpdir}/hub-contexto-teste/empresas.db",
        "hub.banco-oficial=${java.io.tmpdir}/hub-contexto-teste/nao-existe.db",
        "hub.arquivo-ultima-atualizacao=${java.io.tmpdir}/hub-contexto-teste/ultima.json",
        "hub.api-regime-geral=http://127.0.0.1:1/api", "hub.api-simples-nacional=http://127.0.0.1:1/api",
        "hub.consulta-cnpj-url=desativada", "spring.config.import=" })
class ContextoTest {

    @Autowired
    private ApplicationContext contexto;

    @Test
    void hubSobeComTodosOsComponentes() {
        assertNotNull(contexto.getBean(FilaLotes.class));
        assertNotNull(contexto.getBean(ValidacaoXmlController.class));
    }
}
