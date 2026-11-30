package br.com.escritorio.hubfiscal.importacao;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.Map;

/**
 * Um lançamento de entrada ou saída lido do SPED ou de um XML, do ponto de vista da empresa analisada, pronto para a
 * projeção: mês, CFOP (da empresa, ou do fornecedor quando {@code cfopDoEmitente}), modelo do documento, nomenclatura,
 * classificação (quando o documento traz) e os componentes da base de cálculo, que a calculadora oficial usa para
 * montar a base conforme a vigência de cada tributo.
 *
 * @param chave             chave do documento (NF-e, CT-e) ou null: o mesmo documento no SPED e no XML conta uma vez
 * @param mes               mês do fato (emissão na saída; entrada/aquisição na entrada, quando o SPED informa)
 * @param entrada           true quando é uma aquisição ou devolução recebida pela empresa
 * @param cfop              CFOP do lançamento
 * @param cfopDoEmitente    true quando o CFOP é o do emitente (XML de fornecedor ou cliente): 5/6/7 do ponto de vista dele
 * @param modelo            modelo do documento (55, 65, 57, 62, 66, 91...)
 * @param ncm               NCM (8 dígitos) ou null
 * @param nbs               NBS (9 dígitos) ou null
 * @param cst               CST do IBS/CBS informado no documento, ou null
 * @param cClassTrib        classificação informada no documento, ou null (a projeção sugere pela nomenclatura)
 * @param componentes       componentes da base (vProd, vDesc, vICMS, vPIS...) com os nomes do grupo gComponentesBC
 * @param registro          origem: C170, C190, D190, C590, D590, C490, C850, A170, XML
 * @param fornecedorSimples true quando o emitente de uma entrada é optante do Simples ou MEI (crédito depende do DAS dele)
 * @param descricao         descrição do item (para relatórios), ou null
 */
public record LancamentoFiscal(String chave, YearMonth mes, boolean entrada, String cfop, boolean cfopDoEmitente,
        Integer modelo, String ncm, String nbs, String cst, String cClassTrib, Map<String, BigDecimal> componentes,
        String registro, boolean fornecedorSimples, String descricao) {
}
