package br.com.escritorio.hubfiscal.importacao;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Categoria de uma despesa do balancete pela descrição da conta, com o que a projeção sugere: se costuma gerar crédito
 * de IBS/CBS no regime regular (LC 214/2025, arts. 47 a 57: crédito amplo, exceto bens e serviços de uso ou consumo
 * pessoal e as vedações do art. 51) e o documento fiscal usado no cálculo pela calculadora oficial. É só a sugestão
 * inicial: o escritório confirma na tela conta a conta.
 */
public enum CategoriaDespesa {
    ENERGIA("Energia elétrica", 66, true, "energia|eletric", null),
    COMUNICACAO("Telefone, internet e comunicação", 62, true, "telefon|internet|telecom|comunica|celular", null),
    FRETE("Fretes e transporte de cargas", 57, true, "frete|transporte de carga|carreto|logistic", null),
    ALUGUEL("Aluguel e condomínio", 91, false, "aluguel|alugueis|locacao|locacoes|arrendamento|condominio",
            "gera crédito só se o locador for contribuinte do IBS/CBS (pessoa física em geral não é); "
                    + "locação de imóvel tem redução própria (regime específico de bens imóveis)"),
    SERVICOS("Serviços de terceiros (PJ)", 91, true,
            "servico|honorario|assessoria|consultoria|contabil|advocat|auditoria|manutenc|limpeza|vigilancia|seguranca patrimonial|"
                    + "software|sistema|licenc|informatica|processamento de dados|publicidade|propaganda|marketing|terceiriz",
            "confirme que o prestador é pessoa jurídica no regime regular (prestador do Simples dá crédito menor)"),
    MATERIAIS("Materiais de uso e consumo", 55, true,
            "material|materiais|suprimento|expediente|escritorio|embalag|limpeza e higiene|uso e consumo|ferrament", null),
    COMBUSTIVEL("Combustíveis", 55, false, "combustiv|gasolina|diesel|etanol|lubrificant",
            "tributação monofásica: informe a classificação 620xxx correspondente para gerar o crédito"),
    SEGUROS("Seguros", 91, false, "seguro", "seguros estão no regime específico de serviços financeiros (crédito limitado)"),
    FOLHA("Folha e encargos (sem crédito)", 91, false,
            "salari|ordenado|encargos sociais|encargos trabalhistas|\\binss\\b|\\bfgts\\b|pro.?labore|ferias|13o|13º|"
                    + "decimo terceiro|rescis|gratifica|beneficio|vale.?transporte|vale.?refeic|vale.?aliment|plano de saude|"
                    + "assistencia medica",
            "folha de pagamento e benefícios não geram crédito automaticamente"),
    TRIBUTOS("Tributos, taxas e contribuições (sem crédito)", 91, false,
            "\\bimpost|\\btaxas?\\b|\\btribut|\\bcontribuic|\\biptu\\b|\\bipva\\b|\\birpj\\b|\\bcsll\\b|\\bpis\\b|"
                    + "\\bcofins\\b|\\bicms\\b|\\biss\\b|\\bissqn\\b", null),
    FINANCEIRAS("Despesas financeiras (sem crédito)", 91, false, "juro|financeir|bancari|tarifa|iof|desconto concedido|variacao cambial",
            "operações financeiras estão em regime específico"),
    NAO_DEDUTIVEIS("Depreciação, multas e outras (sem crédito)", 91, false,
            "deprecia|amortiza|exaust|multa|doac|brinde|perda|provis|custo das mercadorias|cmv|cpv", null);

    private final String rotulo;
    private final int modelo;
    private final boolean geraCredito;
    private final Pattern palavras;
    private final String nota;

    CategoriaDespesa(String rotulo, int modelo, boolean geraCredito, String palavras, String nota) {
        this.rotulo = rotulo;
        this.modelo = modelo;
        this.geraCredito = geraCredito;
        this.palavras = Pattern.compile("(" + palavras + ")");
        this.nota = nota;
    }

    public String rotulo() {
        return rotulo;
    }

    /** Modelo do documento usado no cálculo da calculadora oficial (66 NF3e, 62 NFCom, 57 CT-e, 91 NFS-e, 55 NF-e). */
    public int modelo() {
        return modelo;
    }

    /** Sugestão inicial de "gera crédito". */
    public boolean geraCredito() {
        return geraCredito;
    }

    /** Observação para o analista, ou null. */
    public String nota() {
        return nota;
    }

    private static final Pattern APOIO_ADMINISTRATIVO = Pattern.compile("apoio\\s*(a\\s+|ao\\s+|-\\s*)?administrativ|apoio\\s+adm\\b");

    /**
     * Conta de "serviços de apoio administrativo". Em algumas empresas é folha de pagamento lançada como serviço; a
     * projeção pode tirá-la do crédito (opção da tela de revisão).
     */
    public static boolean apoioAdministrativo(String descricao) {
        return descricao != null && APOIO_ADMINISTRATIVO.matcher(normalizar(descricao)).find();
    }

    private static String normalizar(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
    }

    /**
     * Categoria pela descrição da conta, ou null. A ordem do enum é a prioridade: as categorias sem crédito (folha,
     * tributos, financeiras, depreciação) ganham das demais quando a descrição casa com mais de uma.
     */
    public static CategoriaDespesa sugerir(String descricao) {
        if (descricao == null) {
            return null;
        }
        String d = normalizar(descricao);
        for (CategoriaDespesa c : new CategoriaDespesa[] { FINANCEIRAS, FOLHA, TRIBUTOS, NAO_DEDUTIVEIS, SEGUROS }) {
            if (c.palavras.matcher(d).find()) {
                return c;
            }
        }
        for (CategoriaDespesa c : values()) {
            if (c.palavras.matcher(d).find()) {
                return c;
            }
        }
        return null;
    }
}
