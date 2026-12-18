package br.com.escritorio.hubfiscal.seguranca;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import br.com.escritorio.hubfiscal.config.HubProperties;
import br.com.escritorio.hubfiscal.infra.AlertaService;
import br.com.escritorio.hubfiscal.seguranca.LimiteUsoFilter.Categoria;

/** Bloqueio de login por tentativas e limite de uso por usuário. */
class ProtecaoAcessoTest {

    static HubProperties props(Path pasta, HubProperties.Limites limites) {
        return new HubProperties("http://127.0.0.1:1/api", "http://127.0.0.1:1/api", null, 4, 60,
                pasta.resolve("usuarios.db").toString(), null, null, null, null, null, null, 2, 5, null, limites, 0);
    }

    private static UsuarioService servico(Path pasta) {
        HubProperties p = props(pasta, null);
        UsuarioService s = new UsuarioService(new UsuarioRepositorio(p), new BCryptPasswordEncoder(4), new AlertaService(p));
        s.criarPrimeiroAdmin("maria", "Maria", "Senha12345");
        return s;
    }

    @Test
    void cincoErrosBloqueiamOUsuarioSoNaqueleComputador() throws Exception {
        UsuarioService s = servico(Files.createTempDirectory("hub-login"));
        for (int i = 0; i < 5; i++) {
            s.autenticar("maria", "errada", "10.0.0.9");
        }
        UsuarioService.ResultadoLogin noAtacante = s.autenticar("maria", "Senha12345", "10.0.0.9");
        assertEquals(429, assertInstanceOf(UsuarioService.ResultadoLogin.Falha.class, noAtacante).status(),
                "o computador que errou fica bloqueado para esse usuário");
        assertInstanceOf(UsuarioService.ResultadoLogin.Sucesso.class, s.autenticar("maria", "Senha12345", "10.0.0.5"),
                "a dona da conta entra do computador dela: errar a senha de alguém não trava mais a conta da pessoa");
    }

    @Test
    void ataqueDeVariosComputadoresBloqueiaAConta() throws Exception {
        UsuarioService s = servico(Files.createTempDirectory("hub-login"));
        for (int i = 0; i < UsuarioService.MAX_FALHAS_CONTA; i++) {
            s.autenticar("maria", "errada", "10.0.1." + (i / 4)); // 4 erros por computador, abaixo do limite de cada um
        }
        assertEquals(429, assertInstanceOf(UsuarioService.ResultadoLogin.Falha.class,
                s.autenticar("maria", "Senha12345", "10.0.0.5")).status(), "conta bloqueada em todos os computadores");
    }

    @Test
    void mensagemIgualParaUsuarioInexistente() throws Exception {
        UsuarioService s = servico(Files.createTempDirectory("hub-login"));
        String inexistente = ((UsuarioService.ResultadoLogin.Falha) s.autenticar("joao", "x1234567", "10.0.0.7")).mensagem();
        String senhaErrada = ((UsuarioService.ResultadoLogin.Falha) s.autenticar("maria", "x1234567", "10.0.0.8")).mensagem();
        assertEquals(senhaErrada, inexistente, "a resposta não revela quais logins existem");
    }

    @Test
    void categoriasLimitadas() {
        assertEquals(Categoria.LOTES, LimiteUsoFilter.categoria("POST", "/hub/lote/classificacao"));
        assertEquals(Categoria.LOTES, LimiteUsoFilter.categoria("POST", "/hub/simulador/importar"));
        assertEquals(Categoria.ARQUIVOS, LimiteUsoFilter.categoria("GET", "/hub/lote/classificacao/abc/parametrizacao"));
        assertEquals(Categoria.ARQUIVOS, LimiteUsoFilter.categoria("POST", "/hub/relatorio/pdf"));
        assertEquals(Categoria.ARQUIVOS, LimiteUsoFilter.categoria("POST", "/hub/pgdas/extrato"));
        assertEquals(java.util.Optional.of(java.util.Set.of("precificacao")), Ferramentas.exigidas("POST", "/hub/pgdas/extrato"));
        assertEquals(Categoria.CALCULOS, LimiteUsoFilter.categoria("POST", "/proxy/rg/calculadora/regime-geral"));
        assertNull(LimiteUsoFilter.categoria("GET", "/hub/lote/classificacao/abc"), "reabrir o resultado não é limitado");
        assertNull(LimiteUsoFilter.categoria("GET", "/hub/empresas"));
        assertEquals(Categoria.CALCULOS, LimiteUsoFilter.categoria("POST", "/hub/xml/validar"));
        assertEquals(Categoria.CONSULTAS, LimiteUsoFilter.categoria("GET", "/hub/empresas/consulta-cnpj/11222333000181"),
                "consulta de CNPJ chama serviço externo");
        assertEquals(Categoria.CONSULTAS, LimiteUsoFilter.categoria("POST", "/hub/empresas/encontradas/abc"),
                "confirmar empresas encontradas consulta cada CNPJ");
        assertNull(LimiteUsoFilter.categoria("GET", "/hub/empresas/consulta-cnpj"), "só a disponibilidade do serviço");
    }

    @Test
    void limitePorUsuarioEJanela() throws Exception {
        HubProperties p = props(Files.createTempDirectory("hub-limite"), new HubProperties.Limites(3, 0, 0, 0));
        LimiteUsoFilter f = new LimiteUsoFilter(p, new AlertaService(p));
        Instant t = Instant.parse("2026-11-30T10:00:00Z");
        for (int i = 0; i < 3; i++) {
            assertNull(f.registrar("1", Categoria.LOTES, t.plusSeconds(i)));
        }
        LimiteUsoFilter.Recusa r = f.registrar("1", Categoria.LOTES, t.plusSeconds(5));
        assertNotNull(r, "o 4º lote em 10 minutos é recusado");
        org.junit.jupiter.api.Assertions.assertTrue(r.primeira(), "a primeira recusa da janela gera o alerta");
        org.junit.jupiter.api.Assertions.assertFalse(f.registrar("1", Categoria.LOTES, t.plusSeconds(6)).primeira(),
                "as recusas seguintes na mesma janela não repetem o alerta");
        assertNull(f.registrar("2", Categoria.LOTES, t.plusSeconds(5)), "o limite é por usuário");
        assertNull(f.registrar("1", Categoria.LOTES, t.plusSeconds(601)), "depois da janela de 10 minutos libera de novo");
    }
}
