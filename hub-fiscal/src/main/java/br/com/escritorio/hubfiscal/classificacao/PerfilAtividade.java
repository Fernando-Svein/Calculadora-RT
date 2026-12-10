package br.com.escritorio.hubfiscal.classificacao;

import java.util.List;
import java.util.Map;
import java.util.Set;

import br.com.escritorio.hubfiscal.catalogo.Candidata;

/**
 * Perfil da empresa para a classificação, pelo CNAE principal do cadastro (consulta de CNPJ).
 * <p>
 * Nos anexos da LC 214/2025 que <b>descrevem um produto específico</b> (dispositivos médicos, acessibilidade, nutrição
 * enteral, insumos agropecuários, produções culturais), a lei dá o benefício ao produto "relacionado no Anexo, com a
 * especificação das respectivas classificações da NCM/SH": o NCM identifica o produto do anexo, mas não basta – um
 * sifão de PVC tem o NCM do "conector completo com tampa" (Anexo IV) e não é dispositivo médico. A calculadora oficial
 * só confere o NCM. Por isso, nesses anexos, o benefício só vira a sugestão quando a atividade da empresa combina com
 * ele (farmácia → dispositivos médicos, revenda agro → insumos agropecuários); nas demais, a sugestão é a tributação
 * integral e o benefício fica como alternativa a confirmar.
 * <p>
 * O perfil não decide o direito ao benefício (ele depende do produto, não de quem vende): só escolhe a sugestão
 * padrão. O item continua em "Revisar" com o texto do anexo para o contador confirmar.
 * Usa só o CNAE principal: um secundário (ex.: adubos numa loja de construção) não muda o perfil.
 */
public enum PerfilAtividade {

    FARMACIA("Farmácia / medicamentos", List.of("4771", "4644", "2121", "2123"), Set.of("IV", "VI", "XII")),
    SAUDE("Produtos para saúde / médico-hospitalares", List.of("4645", "4664", "4773", "3250", "86"),
            Set.of("IV", "V", "VI", "XII", "XIII")),
    AGRO("Agropecuária / insumos agropecuários", List.of("01", "02", "03", "2013", "2051", "4623", "4683", "4692"),
            Set.of("IX")),
    CULTURA("Produções artísticas e culturais", List.of("59", "90"), Set.of("X")),
    RESTAURANTE("Bares e restaurantes", List.of("5611", "5612", "5620"), Set.of()),
    MATERIAL_CONSTRUCAO("Material de construção / ferragens",
            List.of("4741", "4742", "4743", "4744", "4672", "4673", "4674", "4679", "41", "42", "43"), Set.of()),
    OUTRA("Outra atividade", List.of(), Set.of()),
    SEM_CNAE("Sem CNAE no cadastro", List.of(), Set.of());

    /**
     * Anexos em que o item descreve um produto mais específico que o NCM (ou exige requisito do produto): IV e XII
     * dispositivos médicos, V e XIII acessibilidade ("próprios para pessoas com deficiência"), VI nutrição enteral e
     * parenteral, IX insumos agropecuários ("em conformidade com a legislação específica"), X produções culturais.
     * Alimentos, higiene e hortícolas (I, VII, VIII, XV) não entram: ali o NCM já é o próprio produto.
     */
    static final Set<String> ANEXOS_DESCRICAO_ESPECIFICA = Set.of("IV", "V", "VI", "IX", "X", "XII", "XIII");

    /** "Outras possibilidades" que só fazem sentido para alguns perfis (as demais aparecem para todos). */
    private static final Map<String, Set<PerfilAtividade>> POSSIBILIDADES_POR_PERFIL = Map.of(
            "200009", Set.of(FARMACIA, SAUDE), "200010", Set.of(FARMACIA, SAUDE),
            "200032", Set.of(FARMACIA, SAUDE), "200053", Set.of(FARMACIA, SAUDE),
            "200047", Set.of(RESTAURANTE));

    private final String rotulo;
    private final List<String> prefixosCnae;
    private final Set<String> anexosLiberados;

    PerfilAtividade(String rotulo, List<String> prefixosCnae, Set<String> anexosLiberados) {
        this.rotulo = rotulo;
        this.prefixosCnae = prefixosCnae;
        this.anexosLiberados = anexosLiberados;
    }

    public String rotulo() {
        return rotulo;
    }

    /** Perfil pelo CNAE (com ou sem pontuação; "4744099" ou "4744-0/99"). Sem CNAE: {@link #SEM_CNAE}. */
    static PerfilAtividade doCnae(String cnae) {
        String c = normalizarCnae(cnae);
        if (c == null) {
            return SEM_CNAE;
        }
        for (PerfilAtividade p : values()) {
            if (p.prefixosCnae.stream().anyMatch(c::startsWith)) {
                return p;
            }
        }
        return OUTRA;
    }

    /** CNAE só com dígitos e 7 posições (a consulta de CNPJ devolve número: 111301 = 0111-3/01). */
    static String normalizarCnae(String cnae) {
        if (cnae == null) {
            return null;
        }
        String d = cnae.replaceAll("\\D", "");
        if (d.isEmpty() || d.length() > 7 || d.chars().allMatch(ch -> ch == '0')) {
            return null;
        }
        return "0".repeat(7 - d.length()) + d;
    }

    /** "4744-0/99" para exibir. */
    static String formatarCnae(String cnae) {
        String c = normalizarCnae(cnae);
        return c == null ? null : c.substring(0, 4) + "-" + c.charAt(4) + "/" + c.substring(5);
    }

    /** Perfil que não libera nenhum anexo de descrição específica (o benefício fica só como alternativa). */
    public boolean anexosLiberadosVazio() {
        return anexosLiberados.isEmpty();
    }

    /** O anexo descreve um produto específico e a atividade não combina com ele? */
    public boolean restringe(Candidata c) {
        return c.viaAnexo() && c.anexo() != null && ANEXOS_DESCRICAO_ESPECIFICA.contains(c.anexo())
                && !anexosLiberados.contains(c.anexo());
    }

    /** A classificação deve aparecer em "Outras possibilidades" para este perfil? */
    boolean mostraPossibilidade(String cClassTrib) {
        Set<PerfilAtividade> so = POSSIBILIDADES_POR_PERFIL.get(cClassTrib);
        return so == null || so.contains(this);
    }
}
