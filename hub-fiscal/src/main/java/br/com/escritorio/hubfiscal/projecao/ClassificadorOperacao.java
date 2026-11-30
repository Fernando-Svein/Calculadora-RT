package br.com.escritorio.hubfiscal.projecao;

import br.com.escritorio.hubfiscal.importacao.LancamentoFiscal;

/**
 * Natureza de um lançamento na projeção, pelo CFOP: venda (débito), devolução de venda (reduz o débito), compra
 * (crédito, por categoria) ou devolução de compra (estorna o crédito). Remessas, transferências, retornos e demais
 * operações sem receita ficam fora.
 * <p>
 * No SPED o CFOP é o da própria empresa (1/2/3 entradas, 5/6/7 saídas). Num XML de terceiro em que a empresa é a
 * destinatária, o CFOP é o do emitente: a venda do fornecedor (5102) é compra da empresa, e a devolução emitida pelo
 * cliente (5202) é devolução de venda.
 */
public final class ClassificadorOperacao {

    public enum Tipo {
        VENDA("Vendas e prestações"),
        DEVOLUCAO_VENDA("Devoluções de vendas"),
        COMPRA("Compras e aquisições"),
        DEVOLUCAO_COMPRA("Devoluções de compras"),
        FORA("Fora da projeção");

        private final String rotulo;

        Tipo(String rotulo) {
            this.rotulo = rotulo;
        }

        public String rotulo() {
            return rotulo;
        }
    }

    public enum Categoria {
        MERCADORIA("Mercadorias e insumos"),
        ATIVO("Ativo imobilizado"),
        USO_CONSUMO("Uso e consumo"),
        SERVICO("Serviços"),
        ENERGIA("Energia elétrica"),
        COMUNICACAO("Comunicação"),
        TRANSPORTE("Fretes e transporte"),
        COMBUSTIVEL("Combustíveis"),
        IMPORTACAO("Importação"),
        DESPESA_CONTABIL("Despesas do balancete");

        private final String rotulo;

        Categoria(String rotulo) {
            this.rotulo = rotulo;
        }

        public String rotulo() {
            return rotulo;
        }
    }

    /** Resultado: natureza e categoria (null fora de compras/vendas). */
    public record Natureza(Tipo tipo, Categoria categoria) {
    }

    private static final Natureza FORA = new Natureza(Tipo.FORA, null);

    private ClassificadorOperacao() {
    }

    public static Natureza classificar(LancamentoFiscal l) {
        String cfop = l.cfop();
        if (cfop == null || !cfop.matches("\\d{4}")) {
            // serviço do SPED (A170) e NFS-e: o sentido vem do documento
            if (cfop != null) {
                return FORA;
            }
            return l.entrada() ? new Natureza(Tipo.COMPRA, Categoria.SERVICO) : new Natureza(Tipo.VENDA, Categoria.SERVICO);
        }
        int grupo = cfop.charAt(0) - '0';
        int fim = Integer.parseInt(cfop.substring(1));
        if (l.cfopDoEmitente()) {
            // XML de terceiro: o emitente vende para a empresa (compra) ou devolve uma venda dela
            if (grupo < 5) {
                return FORA;
            }
            if (devolucao(fim, true)) {
                return new Natureza(Tipo.DEVOLUCAO_VENDA, null);
            }
            return vendaDoEmitente(fim) ? new Natureza(Tipo.COMPRA, categoria(fim, false)) : FORA;
        }
        if (grupo >= 5) {
            if (devolucao(fim, true)) {
                return new Natureza(Tipo.DEVOLUCAO_COMPRA, null);
            }
            if (fim == 551) {
                return new Natureza(Tipo.VENDA, Categoria.ATIVO); // venda de bem do ativo também tem IBS/CBS
            }
            return vendaDoEmitente(fim) ? new Natureza(Tipo.VENDA, categoria(fim, false)) : FORA;
        }
        if (devolucao(fim, false)) {
            return new Natureza(Tipo.DEVOLUCAO_VENDA, null);
        }
        return compra(fim) ? new Natureza(Tipo.COMPRA, categoria(fim, grupo == 3)) : FORA;
    }

    /**
     * Devoluções: x.201–x.210, x.410–x.413, x.503 (exportação), x.553 (ativo) e x.660–x.662 (combustíveis). Na saída
     * (5/6), o x.556 também é devolução (de compra de uso e consumo); na entrada, o 1.556 é a própria compra.
     */
    private static boolean devolucao(int fim, boolean saida) {
        return fim >= 201 && fim <= 210 || fim >= 410 && fim <= 413 || fim == 503 || fim == 553
                || saida && fim == 556 || fim >= 660 && fim <= 662;
    }

    /** CFOP de venda ou prestação (5/6/7): mercadorias, ST, energia, comunicação, transporte, combustíveis, serviços. */
    private static boolean vendaDoEmitente(int fim) {
        return fim >= 101 && fim <= 125 || fim >= 251 && fim <= 258 || fim >= 301 && fim <= 307 || fim >= 351 && fim <= 360
                || fim >= 401 && fim <= 405 || fim == 551 || fim >= 651 && fim <= 656 || fim == 667 || fim == 932 || fim == 933;
    }

    /** CFOP de aquisição (1/2/3) que gera crédito: compras, energia, comunicação, transporte, ativo, uso e consumo, serviços. */
    private static boolean compra(int fim) {
        return fim >= 101 && fim <= 128 || fim >= 251 && fim <= 257 || fim >= 301 && fim <= 306 || fim >= 351 && fim <= 360
                || fim >= 401 && fim <= 407 || fim == 551 || fim == 556 || fim >= 651 && fim <= 653 || fim == 932 || fim == 933;
    }

    private static Categoria categoria(int fim, boolean importacao) {
        if (importacao) {
            return Categoria.IMPORTACAO;
        }
        if (fim >= 251 && fim <= 258) {
            return Categoria.ENERGIA;
        }
        if (fim >= 301 && fim <= 307) {
            return Categoria.COMUNICACAO;
        }
        if (fim >= 351 && fim <= 360) {
            return Categoria.TRANSPORTE;
        }
        if (fim == 551 || fim == 406) {
            return Categoria.ATIVO;
        }
        if (fim == 556 || fim == 407) {
            return Categoria.USO_CONSUMO;
        }
        if (fim >= 651 && fim <= 667) {
            return Categoria.COMBUSTIVEL;
        }
        if (fim == 932 || fim == 933) {
            return Categoria.SERVICO;
        }
        return Categoria.MERCADORIA;
    }
}
