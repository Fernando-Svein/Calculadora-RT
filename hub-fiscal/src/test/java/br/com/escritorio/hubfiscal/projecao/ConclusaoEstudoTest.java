package br.com.escritorio.hubfiscal.projecao;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;

import br.com.escritorio.hubfiscal.config.ErroHandler.ErroNegocio;
import br.com.escritorio.hubfiscal.config.HubProperties;
import br.com.escritorio.hubfiscal.empresa.EmpresaService.EmpresaEncontrada;
import br.com.escritorio.hubfiscal.infra.ResultadoStore;
import br.com.escritorio.hubfiscal.seguranca.Ferramentas;

/** Estabelecimentos da projeção que vão para a pergunta de cadastro, descarte da memória e permissão do histórico. */
class ConclusaoEstudoTest {

    private static DadosProjecao.Estabelecimento estab(DadosProjecao d, String cnpj, String nome, int escrituracoes) {
        DadosProjecao.Estabelecimento e = new DadosProjecao.Estabelecimento(cnpj);
        e.nome = nome;
        e.uf = "PA";
        e.municipio = 1501402;
        e.escrituracoes = escrituracoes;
        d.estabelecimentos.put(cnpj, e);
        return e;
    }

    @Test
    void estabelecimentosComORegimeDaEfdContribuicoes() {
        DadosProjecao d = new DadosProjecao();
        d.empresaCnpj = "11222333000181";
        d.empresaNome = "MATRIZ LTDA";
        d.incidencia = "2";
        estab(d, "11222333000181", null, 3);
        estab(d, "11222333000262", "FILIAL LTDA", 0);
        List<EmpresaEncontrada> l = ProjecaoController.encontradas(d);
        assertEquals(2, l.size());
        assertEquals("MATRIZ LTDA", l.get(0).razaoSocial(), "sem nome no estabelecimento, o da empresa");
        assertEquals("NORMAL", l.get(0).regime());
        assertEquals("LUCRO_PRESUMIDO", l.get(0).regimeApuracao());
        assertEquals("SPED", l.get(0).origem());
        assertEquals("XML", l.get(1).origem());
        d.incidencia = "1";
        assertEquals("LUCRO_REAL", ProjecaoController.encontradas(d).get(0).regimeApuracao());
        d.incidencia = null;
        assertNull(ProjecaoController.encontradas(d).get(0).regime(), "sem EFD Contribuições o regime fica a definir");
    }

    @Test
    void descartarSoOResultadoDoDono() {
        HubProperties props = new HubProperties("http://127.0.0.1:1/api", "http://127.0.0.1:1/api", null, 4, 60, null, null,
                null, null, null, null, null, 2, 5, null, null, 0);
        ResultadoStore store = new ResultadoStore(props);
        String id = store.guardar("estudo", 1);
        store.descartar(id, 2); // outro usuário: nada acontece
        assertEquals("estudo", store.obter(id, String.class, 1));
        store.descartar(id, 1);
        assertThrows(ErroNegocio.class, () -> store.obter(id, String.class, 1));
        store.descartar(null, 1); // sem erro
    }

    @Test
    void historicoExigeOSimuladorOuEmpresas() {
        assertEquals(Optional.of(Set.of("calc-rg", "empresas")), Ferramentas.exigidas("GET", "/hub/estudos"));
        assertEquals(Optional.of(Set.of("calc-rg", "empresas")), Ferramentas.exigidas("GET", "/hub/estudos/12/pdf"));
        assertEquals(Optional.of(Set.of("calc-rg")), Ferramentas.exigidas("POST", "/hub/projecao/abc/concluir"));
    }
}
