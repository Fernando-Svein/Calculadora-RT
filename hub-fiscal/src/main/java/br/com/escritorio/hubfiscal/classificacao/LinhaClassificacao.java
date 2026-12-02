package br.com.escritorio.hubfiscal.classificacao;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import br.com.escritorio.hubfiscal.catalogo.Candidata;

/** Uma linha do resultado da classificação: um produto/serviço do cadastro. */
public class LinhaClassificacao {

    public StatusClassificacao status;
    public String statusRotulo;
    /** O que está divergente ou precisa de decisão no item (vazio quando sugerido/conferido). */
    public String revisar;

    public String donoCnpj;
    public String donoNome;
    /** Atividade da empresa usada na sugestão (perfil pelo CNAE principal do cadastro). */
    public String atividadeEmpresa;
    public String codigo;
    public String descricao;
    /** "NCM" ou "NBS". */
    public String tipoNomenclatura;
    public String nomenclatura;
    public String descricaoNomenclatura;
    public String tipoItemSped;
    public String origens;
    public Integer modeloAnalisado;
    public String cfopsSaida;
    public String cfopsEntrada;
    public int ocorrencias;
    public BigDecimal valorTotal = BigDecimal.ZERO;
    public boolean impostoSeletivo;

    public String cstAtual;
    public String cClassTribAtual;
    /** Outros pares "CST/cClassTrib" usados nas notas do item além do principal (conferidos também na calculadora). */
    public List<String> outrosParesNotas = new ArrayList<>();
    /** Resposta da calculadora oficial para o cClassTrib das notas ("Aceita", "Rejeitada: ..."); null se não houve. */
    public String oficialAtual;

    public String cstSugerido;
    public String cClassTribSugerido;
    public String descricaoSugerido;
    public String tratamentoSugerido;
    public String anexoSugerido;
    public String fundamentacaoSugerido;
    /** Resposta da calculadora oficial para o cClassTrib sugerido. */
    public String oficialSugerido;

    /** Classificações vinculadas ao produto/serviço (anexo), em ordem de prioridade. */
    public List<Candidata> alternativas = new ArrayList<>();
    /** Outras possibilidades que dependem da atividade/operação (resumo). */
    public List<String> outrasPossibilidades = new ArrayList<>();
    /** Sugestões derivadas dos CFOPs (exportação, bonificação, transferência...). */
    public List<String> sugestoesPorCfop = new ArrayList<>();
    public List<String> observacoes = new ArrayList<>();

    /** Uma saída do item nas notas: CFOP e par CST/cClassTrib (nulos se a nota não traz o grupo), itens e valor. */
    public record Operacao(String cfop, String cst, String cClassTrib, int itens, BigDecimal valor) {
    }

    /** Saídas do item agrupadas por CFOP e classificação (base da planilha de parametrização do ERP). */
    public List<Operacao> operacoes = new ArrayList<>();
    /** Resposta da calculadora oficial para cada par "CST/cClassTrib" usado nas notas. */
    public Map<String, String> oficialPorPar = new LinkedHashMap<>();

    /** Define o status e o rótulo exibido (sempre juntos). */
    LinhaClassificacao definirStatus(StatusClassificacao s) {
        status = s;
        statusRotulo = s.rotulo();
        return this;
    }
}
