package br.com.escritorio.hubfiscal.empresa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;

import br.com.escritorio.hubfiscal.config.HubProperties;
import br.com.escritorio.hubfiscal.empresa.EmpresaService.EmpresaEncontrada;

/** Pergunta "Adicionar empresas ao cadastro?" a partir de uma lista montada pela projeção. */
class EmpresasEncontradasTest {

    @TempDir
    Path pasta;
    private EmpresaService servico;
    private EmpresaRepositorio repo;

    @BeforeEach
    void preparar() {
        HubProperties props = new HubProperties("http://127.0.0.1:1/api", "http://127.0.0.1:1/api", null, 4, 60, null, null,
                null, null, pasta.resolve("empresas.db").toString(), null, null, 2, 5, null, null, 0);
        repo = new EmpresaRepositorio(props);
        servico = new EmpresaService(repo);
    }

    private static EmpresaEncontrada e(String cnpj, String nome, String uf, Integer mun) {
        return new EmpresaEncontrada(cnpj, nome, null, uf, mun, "NORMAL", "LUCRO_REAL", "SPED");
    }

    @Test
    void soEntramCnpjsValidosNovosEUmaVezCada() {
        repo.inserirSeNovo("11444777000161", "JA CADASTRADA", null, null, null, null, null, "MANUAL", null);
        String token = servico.guardarEncontradas(List.of(
                e("11.222.333/0001-81", "MATRIZ LTDA", "pa", 1501402),
                e("11222333000181", "MATRIZ REPETIDA", "PA", 1501402),
                e("11222333000262", "FILIAL LTDA", "XX", 123),
                e("11444777000161", "JA CADASTRADA", "SP", 3550308),
                e("11222333000199", "CNPJ INVALIDO", "SP", 3550308),
                e("12345678901", "CPF", "SP", 3550308),
                e("11222333000343", "  ", "SP", 3550308),
                e(null, "SEM CNPJ", "SP", 3550308)), 1).orElseThrow();
        List<EmpresaEncontrada> l = servico.encontradasGuardadas(token, 1);
        assertEquals(List.of("11222333000181", "11222333000262"), l.stream().map(EmpresaEncontrada::cnpj).toList());
        assertEquals("MATRIZ LTDA", l.get(0).razaoSocial());
        assertEquals("PA", l.get(0).uf(), "UF normalizada");
        assertEquals(1501402, l.get(0).municipio());
        assertNull(l.get(1).uf(), "UF inexistente fica vazia");
        assertNull(l.get(1).municipio(), "município fora do código IBGE fica vazio");
    }

    @Test
    void semEmpresaNovaNaoHaPergunta() {
        repo.inserirSeNovo("11222333000181", "MATRIZ", null, null, null, null, null, "MANUAL", null);
        assertTrue(servico.guardarEncontradas(List.of(e("11222333000181", "MATRIZ", "PA", 1501402)), 1).isEmpty());
        assertTrue(servico.guardarEncontradas(List.of(), 1).isEmpty());
        assertTrue(servico.guardarEncontradas((List<EmpresaEncontrada>) null, 1).isEmpty());
    }

    @Test
    void listaSoParaQuemImportou() {
        String token = servico.guardarEncontradas(List.of(e("11222333000181", "MATRIZ", "PA", 1501402)), 1).orElseThrow();
        assertThrows(ResponseStatusException.class, () -> servico.encontradasGuardadas(token, 2));
        assertThrows(ResponseStatusException.class, () -> servico.encontradasGuardadas("token-inexistente", 1));
    }

    @Test
    void nomeLongoECortado() {
        String token = servico.guardarEncontradas(List.of(e("11222333000181", "X".repeat(400), "PA", 1501402)), 1).orElseThrow();
        assertEquals(150, servico.encontradasGuardadas(token, 1).get(0).razaoSocial().length());
    }
}
