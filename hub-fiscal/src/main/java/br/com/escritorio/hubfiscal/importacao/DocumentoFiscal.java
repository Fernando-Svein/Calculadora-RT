package br.com.escritorio.hubfiscal.importacao;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Documento fiscal eletrônico lido de XML (NF-e, NFC-e ou NFS-e). */
public class DocumentoFiscal {

    public String arquivo;
    public String origem;
    public Integer modelo;
    public String chave;
    public String numero;
    /** Data/hora de emissão no formato ISO com fuso (ex.: 2026-03-10T10:00:00-03:00). */
    public String dataHoraEmissao;
    /** Município do fato gerador (cMunFG na NF-e; cLocIncid na NFS-e). */
    public Integer municipioFatoGerador;
    public String emitenteCnpj;
    public String emitenteNome;
    public String emitenteUf;
    public String emitenteCrt;
    /** Nome fantasia do emitente (xFant), quando informado. */
    public String emitenteFantasia;
    /** Código IBGE do município do emitente (enderEmit/cMun na NF-e; enderNac/cMun na NFS-e). */
    public Integer emitenteMunicipio;
    /** Nome do município do emitente (enderEmit/xMun na NF-e), para exibir. */
    public String emitenteMunicipioNome;
    /** NFS-e: situação do prestador no Simples (opSimpNac: 1 não optante, 2 MEI, 3 ME/EPP). */
    public String emitenteOpSimpNac;
    public String destinatarioCnpj;
    public String destinatarioNome;
    /** NF-e/NFC-e: tipo da nota do ponto de vista do emitente (tpNF: 0 entrada, 1 saída); null na NFS-e. */
    public Integer tipoNota;
    /** Situação especial detectada (protocolo com cStat diferente de autorizado). */
    public String situacao;

    public List<ItemFiscal> itens = new ArrayList<>();

    /**
     * Reduz a memória da nota já lida, para guardar centenas de milhares delas (NFC-e de postos e lojas): textos que se
     * repetem de nota em nota (emitente, CFOP, NCM, unidade, descrição do produto...) passam a ser uma instância só,
     * guardada em {@code textos}, e os mapas de cada item viram mapas compactos e imutáveis. Medido: ~5 KB por NFC-e
     * antes. Depois de compactada, a nota não pode mais ter os mapas dos itens alterados.
     */
    public void compactar(Map<String, String> textos) {
        origem = unico(textos, origem);
        emitenteCnpj = unico(textos, emitenteCnpj);
        emitenteNome = unico(textos, emitenteNome);
        emitenteUf = unico(textos, emitenteUf);
        emitenteCrt = unico(textos, emitenteCrt);
        emitenteFantasia = unico(textos, emitenteFantasia);
        emitenteMunicipioNome = unico(textos, emitenteMunicipioNome);
        emitenteOpSimpNac = unico(textos, emitenteOpSimpNac);
        destinatarioCnpj = unico(textos, destinatarioCnpj);
        destinatarioNome = unico(textos, destinatarioNome);
        for (ItemFiscal it : itens) {
            it.origem = unico(textos, it.origem);
            it.registro = unico(textos, it.registro);
            it.donoCnpj = unico(textos, it.donoCnpj);
            it.donoNome = unico(textos, it.donoNome);
            it.codigo = unico(textos, it.codigo);
            it.descricao = unico(textos, it.descricao);
            it.ncm = unico(textos, it.ncm);
            it.nbs = unico(textos, it.nbs);
            it.cfop = unico(textos, it.cfop);
            it.unidade = unico(textos, it.unidade);
            if (it.chave != null && it.chave.equals(chave)) {
                it.chave = chave;
            }
            it.componentes = compacto(it.componentes);
            it.ibscbs = compactoTexto(it.ibscbs, textos);
        }
        if (itens instanceof ArrayList<ItemFiscal> a) {
            a.trimToSize();
        }
    }

    private static String unico(Map<String, String> textos, String s) {
        return s == null ? null : textos.computeIfAbsent(s, k -> k);
    }

    private static Map<String, java.math.BigDecimal> compacto(Map<String, java.math.BigDecimal> m) {
        if (m == null || m.isEmpty()) {
            return Map.of();
        }
        Map<String, java.math.BigDecimal> r = new HashMap<>();
        m.forEach((k, v) -> {
            if (k != null && v != null) {
                r.put(k, v);
            }
        });
        return Map.copyOf(r);
    }

    private static Map<String, String> compactoTexto(Map<String, String> m, Map<String, String> textos) {
        if (m == null || m.isEmpty()) {
            return Map.of();
        }
        Map<String, String> r = new HashMap<>();
        m.forEach((k, v) -> {
            if (k != null && v != null) {
                // CST, cClassTrib e alíquotas se repetem; valores (vBC, vCBS...) mudam a cada nota e não valem guardar
                r.put(unico(textos, k), v.length() <= 6 ? unico(textos, v) : v);
            }
        });
        return Map.copyOf(r);
    }
}
