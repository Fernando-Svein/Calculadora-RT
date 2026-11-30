package br.com.escritorio.hubfiscal.importacao;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Conta lida de um balancete, balanço ou DRE (ECD, ECF ou PDF do sistema contábil), usada na projeção para achar
 * despesas que geram crédito e não aparecem nas notas importadas (aluguel, energia, serviços...), a receita para a
 * conciliação e o estoque de abertura.
 */
public class ContaContabil {

    public enum Tipo {
        /** Conta de resultado com saldo devedor (custo ou despesa). */
        DESPESA,
        /** Conta de resultado com saldo credor (receita). */
        RECEITA,
        /** Conta patrimonial de estoque (saldo no fim do período). */
        ESTOQUE
    }

    public String codigo;
    public String descricao;
    public Tipo tipo;
    /** Valor do mês (despesa e receita: movimento do mês, positivo); estoque: saldo no fim do mês. */
    public final Map<YearMonth, BigDecimal> porMes = new LinkedHashMap<>();
    /** Arquivo de onde a conta veio e o formato (ECD, ECF, PDF). */
    public String origem;
    /** Conta sintética (agrupa outras do mesmo arquivo): somá-la com as filhas contaria duas vezes. */
    public boolean sintetica;
    /** Como o valor mensal foi obtido (ex.: "movimento mensal da ECD", "total do período ÷ 9 meses"). */
    public String criterio;

    public BigDecimal total() {
        return porMes.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Soma {@code valor} ao mês. */
    public void somar(YearMonth mes, BigDecimal valor) {
        if (mes != null && valor != null) {
            porMes.merge(mes, valor, BigDecimal::add);
        }
    }
}
