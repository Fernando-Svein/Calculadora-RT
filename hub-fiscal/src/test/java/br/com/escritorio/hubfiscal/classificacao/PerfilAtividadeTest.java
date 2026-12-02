package br.com.escritorio.hubfiscal.classificacao;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

import br.com.escritorio.hubfiscal.catalogo.Candidata;
import br.com.escritorio.hubfiscal.catalogo.Candidata.Categoria;

class PerfilAtividadeTest {

    private static Candidata doAnexo(String cClassTrib, String anexo) {
        BigDecimal r = new BigDecimal("60");
        return new Candidata(cClassTrib, "200", "x", "Redução", r, r, r, Categoria.BENEFICIO_PRODUTO, false, true,
                anexo, "1", "texto", "Art.", true);
    }

    @Test
    void perfilPeloCnaePrincipal() {
        assertEquals(PerfilAtividade.MATERIAL_CONSTRUCAO, PerfilAtividade.doCnae("4744099"));
        assertEquals(PerfilAtividade.MATERIAL_CONSTRUCAO, PerfilAtividade.doCnae("4744-0/99"));
        assertEquals(PerfilAtividade.FARMACIA, PerfilAtividade.doCnae("4771701"));
        assertEquals(PerfilAtividade.SAUDE, PerfilAtividade.doCnae("8610101"));
        // a consulta de CNPJ devolve número: 111301 = 0111-3/01 (cultivo de arroz)
        assertEquals(PerfilAtividade.AGRO, PerfilAtividade.doCnae("111301"));
        assertEquals("0111-3/01", PerfilAtividade.formatarCnae("111301"));
        assertEquals(PerfilAtividade.OUTRA, PerfilAtividade.doCnae("6201501"));
        assertEquals(PerfilAtividade.SEM_CNAE, PerfilAtividade.doCnae(null));
        assertEquals(PerfilAtividade.SEM_CNAE, PerfilAtividade.doCnae("0"));
        assertNull(PerfilAtividade.normalizarCnae("12345678"));
    }

    @Test
    void anexoDeDescricaoEspecificaSoComAtividadeQueCombina() {
        Candidata dispositivoMedico = doAnexo("200030", "IV");
        Candidata insumoAgro = doAnexo("200038", "IX");
        Candidata acessibilidade = doAnexo("200007", "XIII");
        // loja de construção: nenhum desses vira sugestão
        assertTrue(PerfilAtividade.MATERIAL_CONSTRUCAO.restringe(dispositivoMedico));
        assertTrue(PerfilAtividade.MATERIAL_CONSTRUCAO.restringe(insumoAgro));
        assertTrue(PerfilAtividade.MATERIAL_CONSTRUCAO.restringe(acessibilidade));
        assertTrue(PerfilAtividade.SEM_CNAE.restringe(dispositivoMedico), "sem CNAE: o padrão seguro");
        // atividade que combina
        assertFalse(PerfilAtividade.FARMACIA.restringe(dispositivoMedico));
        assertFalse(PerfilAtividade.SAUDE.restringe(acessibilidade));
        assertFalse(PerfilAtividade.AGRO.restringe(insumoAgro));
        assertTrue(PerfilAtividade.AGRO.restringe(dispositivoMedico));
        // anexos em que o NCM é o próprio produto (alimentos, higiene) nunca são restringidos
        assertFalse(PerfilAtividade.MATERIAL_CONSTRUCAO.restringe(doAnexo("200003", "I")));
        assertFalse(PerfilAtividade.SEM_CNAE.restringe(doAnexo("200035", "VIII")));
    }

    @Test
    void outrasPossibilidadesConformeAtividade() {
        assertFalse(PerfilAtividade.MATERIAL_CONSTRUCAO.mostraPossibilidade("200009"), "medicamentos");
        assertTrue(PerfilAtividade.FARMACIA.mostraPossibilidade("200009"));
        assertFalse(PerfilAtividade.FARMACIA.mostraPossibilidade("200047"), "bares e restaurantes");
        assertTrue(PerfilAtividade.RESTAURANTE.mostraPossibilidade("200047"));
        assertTrue(PerfilAtividade.MATERIAL_CONSTRUCAO.mostraPossibilidade("200022"), "ZFM vale para qualquer um");
    }
}
