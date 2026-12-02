package br.com.escritorio.hubfiscal.classificacao;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import br.com.escritorio.hubfiscal.catalogo.AnaliseNomenclatura;
import br.com.escritorio.hubfiscal.catalogo.BaseOficial.Tipo;
import br.com.escritorio.hubfiscal.catalogo.Candidata;
import br.com.escritorio.hubfiscal.catalogo.Candidata.Categoria;
import br.com.escritorio.hubfiscal.catalogo.CatalogoService;
import br.com.escritorio.hubfiscal.infra.J;

/**
 * Regras que decidem o status de cada item da classificação (Conferido, Divergente, Revisar, Sugerido) e as
 * observações e o "O que revisar" que o justificam. A conferência na calculadora oficial vem depois
 * ({@link ConferenciaClassificacao}) e pode tornar o item divergente ou levá-lo para revisão.
 */
@Component
class RegrasStatus {

    /** Tributação integral: sugestão quando o produto não tem benefício vinculado. */
    static final String INTEGRAL = "000001";

    private final CatalogoService catalogo;

    RegrasStatus(CatalogoService catalogo) {
        this.catalogo = catalogo;
    }

    /** Decide o status do item e acrescenta as observações que o justificam. */
    StatusClassificacao avaliar(LinhaClassificacao l, Agregado a, AnaliseNomenclatura an,
            List<Candidata> especificas, List<Candidata> principais, Candidata sugerida, Set<String> indicados,
            Map<String, Map<String, Object>> tabela) {
        return avaliar(l, a, an, especificas, principais, sugerida, indicados, tabela, List.of(), null);
    }

    /**
     * @param restritas benefícios de anexos que descrevem um produto específico e que a atividade da empresa não
     *                  sustenta ({@link PerfilAtividade}): ficam fora da sugestão e o item vai para revisão
     * @param atividade texto da atividade da empresa (para a explicação)
     */
    StatusClassificacao avaliar(LinhaClassificacao l, Agregado a, AnaliseNomenclatura an,
            List<Candidata> especificas, List<Candidata> principais, Candidata sugerida, Set<String> indicados,
            Map<String, Map<String, Object>> tabela, List<Candidata> restritas, String atividade) {
        String atual = l.cClassTribAtual;
        Candidata restritaAtual = atual == null ? null
                : restritas.stream().filter(c -> c.cClassTrib().equals(atual)).findFirst().orElse(null);
        boolean beneficioSugerido = sugerida != null && !INTEGRAL.equals(sugerida.cClassTrib());
        List<Candidata> condicionaisAnexo = especificas.stream().filter(Candidata::condicional).toList();

        if (atual != null) {
            Map<String, Object> regAtual = tabela.get(atual);
            if (regAtual == null) {
                l.revisar = "cClassTrib " + atual + " usado nas notas não existe ou não está vigente em " + an.data()
                        + "." + sugestao(sugerida);
                return StatusClassificacao.DIVERGENTE;
            }
            String nomenclaturaAtual = String.valueOf(J.str(regAtual, "nomenclatura"));
            boolean atualViaAnexo = an.especificas().stream().anyMatch(c -> c.cClassTrib().equals(atual));
            if (classificacaoExigeAnexo(atual, an) && !atualViaAnexo) {
                l.revisar = an.tipo() + " " + an.codigo() + " não consta do anexo do cClassTrib " + atual
                        + " (a calculadora oficial rejeita: erro REG-011)." + sugestao(sugerida);
                return StatusClassificacao.DIVERGENTE;
            }
            if (!nomenclaturaAtual.contains(an.tipo()) && !nomenclaturaAtual.equals("Não possui")) {
                l.observacoes.add("cClassTrib " + atual + " é de nomenclatura \"" + nomenclaturaAtual + "\".");
            }
            if (!CatalogoService.admiteDocumento(regAtual, an.tipoDfe())) {
                l.revisar = "cClassTrib " + atual + " não é admitido no documento modelo " + an.tipoDfe() + "."
                        + sugestao(sugerida);
                return StatusClassificacao.DIVERGENTE;
            }
            String cstEsperado = atual.substring(0, 3);
            if (l.cstAtual != null && !l.cstAtual.equals(cstEsperado)) {
                l.revisar = "CST " + l.cstAtual + " incompatível com o cClassTrib " + atual + ": corrija o CST para "
                        + cstEsperado + " ou o cClassTrib.";
                return StatusClassificacao.DIVERGENTE;
            }
            if (restritaAtual != null) {
                l.revisar = "As notas usam " + itemAnexo(restritaAtual, atual) + ". " + exigencia(restritaAtual)
                        + " Atividade da empresa: " + atividade + "; para ela a sugestão é " + codigo(sugerida)
                        + ". Mantenha o " + atual + " só se o produto for o descrito no anexo.";
                return StatusClassificacao.REVISAR;
            }
            if (sugerida != null && atual.equals(sugerida.cClassTrib()) || indicados.contains(atual)) {
                if (beneficioSugerido) {
                    l.observacoes.add("Benefício aplicado – confira se os requisitos legais do anexo são atendidos.");
                }
                if (!restritas.isEmpty()) {
                    l.observacoes.add(possivelBeneficioRestrito(restritas));
                }
                return StatusClassificacao.CONFERIDO;
            }
            if (INTEGRAL.equals(atual) && beneficioSugerido) {
                l.revisar = "Possível benefício não aplicado: " + sugerida.cClassTrib() + " ("
                        + sugerida.reducaoResumo() + "). Confira se o produto atende aos requisitos.";
            } else if (atualViaAnexo) {
                Candidata doAtual = an.especificas().stream().filter(c -> c.cClassTrib().equals(atual)).findFirst()
                        .orElse(null);
                l.revisar = "O " + an.tipo() + " " + an.codigo() + " consta em mais de um anexo, e as duas "
                        + "classificações são aceitas pela Receita. Nas notas: " + itemAnexo(doAtual, atual)
                        + ". Sugestão principal: " + itemAnexo(sugerida, "-")
                        + ". Confira em qual item do anexo o produto se enquadra.";
            } else {
                l.revisar = "cClassTrib atual (" + atual + ") é válido, mas depende da operação/adquirente. "
                        + "Sugestão para venda normal: " + (sugerida == null ? "-" : sugerida.cClassTrib()) + ".";
            }
            return StatusClassificacao.REVISAR;
        }

        // sem classificação informada: sugestão
        StatusClassificacao status;
        boolean combustivel = an.observacoes().stream().anyMatch(o -> o.contains("Combustível possivelmente"));
        if (combustivel || sugerida != null && sugerida.categoria() == Categoria.MONOFASICO) {
            status = StatusClassificacao.REVISAR;
            l.revisar = "Combustível em regime monofásico: defina o cClassTrib pela posição na cadeia "
                    + "(620001 produtor/importador, 620006 tributação já cobrada etc.).";
        } else if (beneficioSugerido) {
            status = StatusClassificacao.REVISAR;
            l.revisar = principais.size() > 1
                    ? "Mais de um benefício possível para o produto: " + principais.stream().map(Candidata::cClassTrib)
                            .collect(Collectors.joining(", ")) + ". Escolha conforme os requisitos."
                    : "Benefício vinculado ao produto (" + sugerida.cClassTrib() + ", " + sugerida.reducaoResumo()
                            + "): confira os requisitos legais antes de aplicar.";
        } else if (!restritas.isEmpty()) {
            status = StatusClassificacao.REVISAR;
            l.revisar = "Sugestão: " + codigo(sugerida) + ". " + possivelBeneficioRestrito(restritas)
                    + " Atividade da empresa: " + atividade + ".";
        } else {
            status = StatusClassificacao.SUGERIDO;
        }
        if (!condicionaisAnexo.isEmpty()) {
            l.observacoes.add("Há tratamentos condicionais para este " + an.tipo() + " (dependem do adquirente, "
                    + "região ou regime): " + condicionaisAnexo.stream().map(Candidata::cClassTrib)
                            .collect(Collectors.joining(", ")) + ".");
        }
        if (!indicados.isEmpty()) {
            l.observacoes.add(CatalogoService.ORIENTACAO_HUB + "Há saídas com CFOP de operação especial: " + String.join("; ", l.sugestoesPorCfop)
                    + ".");
        }
        if ("07".equals(a.tipoItem) || "08".equals(a.tipoItem)) {
            l.observacoes.add("Item de uso e consumo/ativo: a classificação só é relevante se houver saída.");
        }
        return status;
    }

    /** A classificação exige anexo (tem lista fechada de NCM/NBS) para o tipo analisado? */
    private boolean classificacaoExigeAnexo(String cClassTrib, AnaliseNomenclatura an) {
        // se aparece nas específicas, tem anexo; se aparece nas situacionais, não tem; senão consulta a base
        if (an.especificas().stream().anyMatch(c -> c.cClassTrib().equals(cClassTrib))) {
            return true;
        }
        if (an.situacionais().stream().anyMatch(c -> c.cClassTrib().equals(cClassTrib))) {
            return false;
        }
        return catalogo.temAnexo(Tipo.valueOf(an.tipo()), cClassTrib, LocalDate.parse(an.data()));
    }

    /** "200030 (Redução 60%; Anexo IV, item 1: \"texto...\")" para comparar duas opções de anexo. */
    private static String itemAnexo(Candidata c, String semCandidata) {
        if (c == null) {
            return semCandidata;
        }
        StringBuilder sb = new StringBuilder(c.cClassTrib()).append(" (").append(c.reducaoResumo());
        if (c.anexo() != null) {
            sb.append("; Anexo ").append(c.anexo());
            if (c.itemAnexo() != null) {
                sb.append(", item ").append(c.itemAnexo());
            }
            if (c.textoAnexo() != null && !c.textoAnexo().isBlank()) {
                sb.append(": \"").append(ClassificacaoService.abreviar(c.textoAnexo(), 140)).append('"');
            }
        }
        return sb.append(')').toString();
    }

    /**
     * "O NCM também consta do Anexo IV, item 7 ("Conector completo com tampa"): 200030 (Redução 60%) vale só para esse
     * produto – a calculadora oficial aceita qualquer produto com o NCM. Use-o só se o produto for o descrito."
     */
    private static String possivelBeneficioRestrito(List<Candidata> restritas) {
        String lista = restritas.stream().map(c -> itemAnexo(c, c.cClassTrib())).collect(Collectors.joining("; "));
        return "O NCM também consta de anexo que descreve um produto específico: " + lista + ". "
                + exigencia(restritas.get(0)) + " Use o benefício só se o produto for o descrito no anexo.";
    }

    /** Por que o NCM não basta, conforme o anexo (texto da LC 214/2025). */
    private static String exigencia(Candidata c) {
        String requisito = switch (c.anexo() == null ? "" : c.anexo()) {
            case "IV", "XII" -> "a lei dá o benefício ao dispositivo médico relacionado no anexo";
            case "V", "XIII" -> "a lei exige dispositivo de acessibilidade próprio para pessoas com deficiência";
            case "VI" -> "a lei dá o benefício às composições para nutrição enteral e parenteral do anexo";
            case "IX" -> "a lei exige insumo agropecuário conforme a legislação específica (registro, destino agropecuário)";
            case "X" -> "a lei dá o benefício aos bens de produções artísticas e culturais do anexo";
            default -> "a lei dá o benefício ao produto descrito no anexo";
        };
        return "No Anexo " + c.anexo() + ", " + requisito + "; o NCM só identifica o produto, e a calculadora oficial "
                + "aceita qualquer produto com esse NCM.";
    }

    private static String codigo(Candidata c) {
        return c == null ? "-" : c.cClassTrib() + " (" + c.reducaoResumo() + ")";
    }

    /** Complemento de uma divergência: para qual classificação corrigir. */
    private static String sugestao(Candidata sugerida) {
        return sugerida == null ? "" : " Sugestão: " + sugerida.cClassTrib() + " (" + sugerida.reducaoResumo() + ").";
    }
}
