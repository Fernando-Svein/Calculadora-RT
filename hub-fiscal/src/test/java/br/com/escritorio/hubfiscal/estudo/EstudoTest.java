package br.com.escritorio.hubfiscal.estudo;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import br.com.escritorio.hubfiscal.config.ErroHandler.ErroNegocio;
import br.com.escritorio.hubfiscal.config.HubProperties;
import br.com.escritorio.hubfiscal.estudo.EstudoRepositorio.Estudo;
import br.com.escritorio.hubfiscal.estudo.EstudoRepositorio.Status;
import br.com.escritorio.hubfiscal.projecao.DadosProjecao;
import br.com.escritorio.hubfiscal.projecao.ResultadoProjecao;
import br.com.escritorio.hubfiscal.projecao.ResultadoProjecao.Cenario;
import br.com.escritorio.hubfiscal.projecao.ResultadoProjecao.Mes;

/** Conclusão do estudo e histórico por empresa (banco SQLite temporário). */
class EstudoTest {

    private static final String MATRIZ = "11222333000181";
    private static final String FILIAL = "11222333000262";
    private static final String OUTRA = "11444777000161";

    @TempDir
    Path pasta;
    private EstudoService servico;
    private EstudoRepositorio repo;

    @BeforeEach
    void preparar() {
        HubProperties props = new HubProperties("http://127.0.0.1:1/api", "http://127.0.0.1:1/api", null, 4, 60, null, null,
                null, null, pasta.resolve("empresas.db").toString(), null, null, 2, 5, null, null, 0);
        repo = new EstudoRepositorio(props);
        servico = new EstudoService(repo);
    }

    private static DadosProjecao dados(String id, String cnpj) {
        DadosProjecao d = new DadosProjecao();
        d.id = id;
        d.empresaCnpj = cnpj;
        d.empresaNome = "EMPRESA TESTE LTDA";
        d.arquivos.put("efd-jan.txt", "EFD ICMS/IPI");
        d.arquivos.put("notas.zip", "ZIP com 3 arquivo(s)");
        return d;
    }

    private static Mes mes(String m, int vendas) {
        Mes x = new Mes();
        x.mes = m;
        x.baseVendas = BigDecimal.valueOf(vendas);
        x.debitoCbs = BigDecimal.valueOf(vendas).multiply(new BigDecimal("0.104"));
        x.cbsRecolher = x.debitoCbs;
        x.cargaAtual = new BigDecimal("150.00");
        x.cargaCenario = x.debitoCbs;
        return x;
    }

    private static ResultadoProjecao resultado(String dadosId) {
        ResultadoProjecao r = new ResultadoProjecao();
        r.id = "res-" + dadosId;
        r.dadosId = dadosId;
        r.periodoOrigem = "2026-01 a 2026-10";
        r.empresa.put("cnpj", MATRIZ);
        r.empresa.put("nome", "EMPRESA TESTE LTDA");
        Cenario c = new Cenario();
        c.id = "TCU";
        c.rotulo = "Cenário CBS (2027: CBS 10,4% e IBS 0,1%)";
        c.ano = 2027;
        c.substituiPisCofins = true;
        c.meses.add(mes("2027-01", 1000));
        c.total = mes("Total", 1000);
        r.cenarios.add(c);
        return r;
    }

    @Test
    void concluirComCalculoGuardaOPdfEOsTotais() {
        Estudo e = servico.concluir(dados("imp-1", MATRIZ), resultado("imp-1"), "TCU", null, "Fulano");
        assertEquals(Status.CONCLUIDO, e.status());
        assertTrue(e.temPdf());
        assertEquals("2026-01 a 2026-10", e.periodo());
        assertTrue(e.cenario().startsWith("Cenário CBS"), e.cenario());
        assertEquals(0, new BigDecimal("150.00").compareTo(e.cargaAtual()));
        assertEquals(0, new BigDecimal("104.000").compareTo(e.cargaCenario()));
        assertEquals(2, e.arquivos());
        assertEquals("Fulano", e.usuario());
        byte[] pdf = servico.pdf(e.id());
        assertEquals("%PDF", new String(pdf, 0, 4, StandardCharsets.ISO_8859_1));
    }

    @Test
    void concluirSemCalculoFicaNoHistoricoSemPdf() {
        Estudo e = servico.concluir(dados("imp-2", MATRIZ), null, null, null, "Fulano");
        assertEquals(Status.SEM_CALCULO, e.status());
        assertFalse(e.temPdf());
        assertNull(e.cargaAtual());
        ErroNegocio x = assertThrows(ErroNegocio.class, () -> servico.pdf(e.id()));
        assertTrue(x.getMessage().contains("sem cálculo"), x.getMessage());
    }

    @Test
    void concluirDuasVezesAMesmaLeituraNaoDuplica() {
        Estudo a = servico.concluir(dados("imp-3", MATRIZ), resultado("imp-3"), "TCU", null, "Fulano");
        Estudo b = servico.concluir(dados("imp-3", MATRIZ), resultado("imp-3"), "TCU", null, "Fulano");
        assertEquals(a.id(), b.id());
        assertEquals(1, servico.daEmpresa(MATRIZ).size());
    }

    /** Bug: concluir de novo a mesma leitura (já fora da memória) respondia "resultado expirado". */
    @Test
    void leituraJaConcluidaEReconhecida() {
        assertTrue(servico.jaConcluido("imp-12").isEmpty());
        assertTrue(servico.jaConcluido(null).isEmpty());
        Estudo e = servico.concluir(dados("imp-12", MATRIZ), null, null, null, "Fulano");
        assertEquals(e.id(), servico.jaConcluido("imp-12").orElseThrow().id());
    }

    @Test
    void estudosEmSequenciaDaMesmaEmpresaFicamTodosDoMaisRecenteAoMaisAntigo() {
        Estudo a = servico.concluir(dados("imp-4", MATRIZ), null, null, null, "Fulano");
        Estudo b = servico.concluir(dados("imp-5", MATRIZ), resultado("imp-5"), "TCU", null, "Fulano");
        Estudo c = servico.concluir(dados("imp-6", FILIAL), null, null, null, "Beltrano");
        List<Long> ids = servico.daEmpresa(MATRIZ).stream().map(Estudo::id).toList();
        assertEquals(List.of(c.id(), b.id(), a.id()), ids);
        // a filial (mesma raiz) vê o mesmo histórico; outra empresa não vê nada
        assertEquals(ids, servico.daEmpresa(FILIAL).stream().map(Estudo::id).toList());
        assertTrue(servico.daEmpresa(OUTRA).isEmpty());
    }

    @Test
    void cnpjMascaradoEAceitoEInvalidoERecusado() {
        servico.concluir(dados("imp-7", MATRIZ), null, null, null, "Fulano");
        assertEquals(1, servico.daEmpresa("11.222.333/0001-81").size());
        for (String c : new String[] { null, "", "123", "11222333", "112223330001811" }) {
            assertThrows(ErroNegocio.class, () -> servico.daEmpresa(c), String.valueOf(c));
        }
    }

    @Test
    void calculoDeOutraLeituraERecusado() {
        ErroNegocio x = assertThrows(ErroNegocio.class,
                () -> servico.concluir(dados("imp-8", MATRIZ), resultado("imp-outra"), "TCU", null, "Fulano"));
        assertTrue(x.getMessage().contains("não é desta leitura"), x.getMessage());
        assertTrue(servico.daEmpresa(MATRIZ).isEmpty(), "nada gravado");
    }

    @Test
    void leituraSemCnpjNaoVaiParaOHistorico() {
        for (String c : new String[] { null, "", "123" }) {
            assertThrows(ErroNegocio.class, () -> servico.concluir(dados("imp-9", c), null, null, null, "Fulano"));
        }
    }

    @Test
    void estudoInexistenteDaErroClaro() {
        ErroNegocio x = assertThrows(ErroNegocio.class, () -> servico.pdf(999));
        assertTrue(x.getMessage().contains("não encontrado"), x.getMessage());
        assertThrows(ErroNegocio.class, () -> servico.obter(999));
    }

    @Test
    void cenarioPedidoInexistenteUsaOPrincipal() {
        Estudo e = servico.concluir(dados("imp-10", MATRIZ), resultado("imp-10"), "NAO-EXISTE", null, "Fulano");
        assertTrue(e.temPdf());
        assertTrue(e.cenario().startsWith("Cenário CBS"), e.cenario());
    }

    @Test
    void historicoSobreviveAoReinicio() {
        Estudo e = servico.concluir(dados("imp-11", MATRIZ), resultado("imp-11"), "TCU", null, "Fulano");
        byte[] antes = servico.pdf(e.id());
        HubProperties props = new HubProperties("http://127.0.0.1:1/api", "http://127.0.0.1:1/api", null, 4, 60, null, null,
                null, null, pasta.resolve("empresas.db").toString(), null, null, 2, 5, null, null, 0);
        EstudoService depois = new EstudoService(new EstudoRepositorio(props));
        assertEquals(1, depois.daEmpresa(MATRIZ).size());
        assertArrayEquals(antes, depois.pdf(e.id()));
    }
}
