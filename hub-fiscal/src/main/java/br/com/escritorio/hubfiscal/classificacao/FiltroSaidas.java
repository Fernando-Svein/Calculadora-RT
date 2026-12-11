package br.com.escritorio.hubfiscal.classificacao;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import br.com.escritorio.hubfiscal.config.ErroHandler.ErroNegocio;
import br.com.escritorio.hubfiscal.empresa.EmpresaService;
import br.com.escritorio.hubfiscal.importacao.DocumentoFiscal;
import br.com.escritorio.hubfiscal.importacao.ImportacaoService.Importacao;
import br.com.escritorio.hubfiscal.importacao.ItemFiscal;
import br.com.escritorio.hubfiscal.importacao.SpedParser;
import br.com.escritorio.hubfiscal.importacao.SpedParser.ResultadoSped;

/**
 * A classificação de cClassTrib olha só as saídas da empresa: o cadastro a classificar é o que ela vende ou presta.
 * <ul>
 * <li>NF-e/NFC-e com tpNF = 0 (entrada, mesmo emitida pela própria empresa) ficam de fora;</li>
 * <li>com a empresa escolhida na tela, ficam só os XMLs emitidos por ela (mesma raiz de CNPJ: matriz e filiais, cada
 * filial continua com o próprio cadastro) – nota de fornecedor é entrada para a empresa; NFS-e em que a empresa é a
 * tomadora também;</li>
 * <li>SPED: ficam os movimentos de saída (CFOP 5/6/7, ou IND_OPER = 1 sem CFOP) e o cadastro (0200) menos os itens que
 * só aparecem em entradas; com a empresa escolhida, SPED de outra raiz de CNPJ fica de fora.</li>
 * </ul>
 * O que fica de fora aparece na lista de arquivos e nos avisos.
 */
final class FiltroSaidas {

    private FiltroSaidas() {
    }

    /**
     * @param cnpjEmpresa CNPJ (ou CPF) da empresa escolhida na tela; null ou vazio para não filtrar por emitente
     * @return nova importação só com as saídas (a recebida não é alterada)
     */
    static Importacao aplicar(Importacao imp, String cnpjEmpresa) {
        String raiz = raiz(EmpresaService.normalizarCnpj(cnpjEmpresa));
        Importacao r = new Importacao();
        r.arquivos.putAll(imp.arquivos);
        r.avisos.addAll(imp.avisos);
        if (raiz == null && !imp.documentos.isEmpty()) {
            r.avisos.add("Nenhuma empresa escolhida: só as notas de entrada com tpNF = 0 foram separadas. Notas de "
                    + "fornecedores (que são saída para quem emitiu) só ficam de fora escolhendo a empresa na tela.");
        }

        int entradas = 0;
        int deTerceiros = 0;
        for (DocumentoFiscal d : imp.documentos) {
            if (raiz != null && !raiz.equals(raiz(d.emitenteCnpj))) {
                deTerceiros++;
                r.arquivos.put(d.arquivo, d.origem + " nº " + d.numero + " emitida por " + quem(d.emitenteNome,
                        d.emitenteCnpj) + " – nota de entrada para a empresa, fora da classificação");
            } else if (Integer.valueOf(0).equals(d.tipoNota)) {
                entradas++;
                r.arquivos.put(d.arquivo, d.origem + " nº " + d.numero + " de entrada (tpNF = 0) – fora da classificação");
            } else {
                r.documentos.add(d);
            }
        }
        if (deTerceiros > 0) {
            r.avisos.add(deTerceiros + " nota(s) emitida(s) por outras empresas (fornecedores/prestadores) são entradas "
                    + "para a empresa escolhida e ficaram fora da classificação.");
        }
        if (entradas > 0) {
            r.avisos.add(entradas + " nota(s) de entrada (tpNF = 0) ficaram fora da classificação: só as saídas são "
                    + "classificadas.");
        }

        // códigos vendidos nos XMLs que ficaram (por contribuinte): o 0200 desses itens continua mesmo sem saída no SPED
        Set<String> vendidosXml = new HashSet<>();
        r.documentos.forEach(d -> d.itens.forEach(it -> vendidosXml.add(chave(it))));
        Set<String> chavesXml = new HashSet<>();
        r.documentos.forEach(d -> { if (d.chave != null) chavesXml.add(d.chave); });
        int movimentosEntrada = 0;
        int cadastroSoEntrada = 0;
        for (ResultadoSped s : imp.speds) {
            if (raiz != null && !raiz.equals(raiz(s.cnpj()))) {
                r.avisos.add(s.tipo() + " de " + quem(s.nome(), s.cnpj())
                        + " é de outra empresa e ficou fora da classificação.");
                continue;
            }
            List<ItemFiscal> movimentos = new ArrayList<>();
            Set<String> comSaida = new HashSet<>(vendidosXml);
            Set<String> comEntrada = new HashSet<>();
            for (ItemFiscal it : s.movimentos()) {
                if (saida(it)) {
                    movimentos.add(it);
                    comSaida.add(chave(it));
                } else {
                    movimentosEntrada++;
                    comEntrada.add(chave(it));
                }
            }
            List<ItemFiscal> cadastro = new ArrayList<>();
            for (ItemFiscal it : s.cadastro()) {
                String k = chave(it);
                if (comEntrada.contains(k) && !comSaida.contains(k)) {
                    cadastroSoEntrada++;
                } else {
                    cadastro.add(it);
                }
            }
            r.speds.add(new ResultadoSped(s.tipo(), s.nome(), s.cnpj(), s.dataInicial(), s.dataFinal(), cadastro,
                    movimentos, s.uf(), s.municipio(), s.incidenciaPisCofins(), s.avisos(), s.saidasSemItens()));
            avisarSaidasSemItens(r, s, chavesXml);
        }
        if (raiz != null && r.documentos.isEmpty() && r.speds.isEmpty()) {
            throw new ErroNegocio("Nenhuma nota de saída da empresa escolhida (CNPJ "
                    + EmpresaService.formatarCnpj(EmpresaService.normalizarCnpj(cnpjEmpresa)) + ", matriz e filiais) nos "
                    + "arquivos enviados: " + deTerceiros + " nota(s) de outras empresas, " + entradas
                    + " de entrada (tpNF = 0) e " + (imp.speds.size()) + " SPED(s) de outras empresas. Confira se a "
                    + "empresa escolhida é a emitente das notas.");
        }
        if (movimentosEntrada > 0 || cadastroSoEntrada > 0) {
            r.avisos.add("SPED: " + movimentosEntrada + " movimento(s) de entrada e " + cadastroSoEntrada
                    + " item(ns) do cadastro (0200) que só aparecem em entradas ficaram fora da classificação.");
        }
        return r;
    }

    /**
     * Notas de saída do SPED sem itens (C170) e sem o XML no envio: o SPED não diz o produto vendido, então elas não
     * entram na classificação. Sem este aviso, um SPED só com essas saídas dava "0 itens" sem explicação.
     */
    private static void avisarSaidasSemItens(Importacao r, ResultadoSped s, Set<String> chavesXml) {
        List<SpedParser.SaidaSemItens> faltam = s.saidasSemItens().stream()
                .filter(x -> x.chave() == null || !chavesXml.contains(x.chave())).toList();
        if (faltam.isEmpty()) {
            return;
        }
        BigDecimal total = faltam.stream().map(x -> x.valor() == null ? BigDecimal.ZERO : x.valor())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        String numeros = faltam.stream().limit(10).map(x -> x.numero() == null ? "s/n" : x.numero())
                .collect(java.util.stream.Collectors.joining(", ")) + (faltam.size() > 10 ? "..." : "");
        r.avisos.add(s.tipo() + ": " + faltam.size() + " nota(s) de saída sem os itens (C170), somando "
                + NumberFormat.getCurrencyInstance(Locale.forLanguageTag("pt-BR")).format(total) + " (nº " + numeros
                + "). O SPED não informa os produtos vendidos nessas notas, por isso eles não entram na classificação. "
                + "Envie os XMLs dessas notas junto com o SPED.");
    }

    /** Mesma regra do agregado: com CFOP, decide o CFOP; sem CFOP, o indicador de saída do registro. */
    static boolean saida(ItemFiscal it) {
        return it.cfop != null ? Cfops.saida(it.cfop) : Boolean.TRUE.equals(it.saida);
    }

    /** Raiz do CNPJ (8 primeiras posições), que junta matriz e filiais; CPF e outros tamanhos valem inteiros. */
    static String raiz(String documento) {
        String d = EmpresaService.normalizarCnpj(documento);
        if (d == null || d.isEmpty()) {
            return null;
        }
        return d.length() == 14 ? d.substring(0, 8) : d;
    }

    private static String chave(ItemFiscal it) {
        return (it.donoCnpj == null ? "" : it.donoCnpj) + "|" + it.codigo;
    }

    private static String quem(String nome, String cnpj) {
        String c = EmpresaService.formatarCnpj(cnpj);
        return nome == null ? "CNPJ " + c : nome + " (CNPJ " + c + ")";
    }
}
