package br.com.escritorio.hubfiscal.empresa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import br.com.escritorio.hubfiscal.config.ErroHandler.ErroNegocio;
import br.com.escritorio.hubfiscal.empresa.EmpresaService.DadosEmpresa;

class EmpresaValidacaoTest {

    /** A validação não usa o banco. */
    private final EmpresaService servico = new EmpresaService(null);

    private static DadosEmpresa dados(String uf, Integer municipio) {
        return new DadosEmpresa("11.444.777/0001-61", "EMPRESA TESTE LTDA", null, uf, municipio, "NORMAL", "LUCRO_REAL",
                null, null, null, null, null, null, null, null, null);
    }

    @Test
    void municipioDaMesmaUfEAceito() {
        Empresa e = servico.validar(dados("PA", 1501402), null);
        assertEquals("PA", e.uf());
        assertEquals(1501402, e.municipio());
    }

    @Test
    void municipioDeOutraUfERecusado() {
        ErroNegocio x = assertThrows(ErroNegocio.class, () -> servico.validar(dados("RJ", 3550308), null));
        assertTrue(x.getMessage().contains("é de SP"), x.getMessage());
    }

    @Test
    void municipioSemCodigoDeUfERecusado() {
        assertThrows(ErroNegocio.class, () -> servico.validar(dados(null, 9912345), null));
    }

    @Test
    void semUfOuSemMunicipioContinuaAceito() {
        assertEquals(3550308, servico.validar(dados(null, 3550308), null).municipio());
        assertEquals("SP", servico.validar(dados("SP", null), null).uf());
    }
}
