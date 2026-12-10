package br.com.escritorio.hubfiscal.classificacao;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import br.com.escritorio.hubfiscal.catalogo.AnaliseNomenclatura;
import br.com.escritorio.hubfiscal.catalogo.Candidata;
import br.com.escritorio.hubfiscal.catalogo.Candidata.Categoria;
import br.com.escritorio.hubfiscal.catalogo.CatalogoService;
import br.com.escritorio.hubfiscal.config.HubProperties;
import br.com.escritorio.hubfiscal.empresa.Empresa;
import br.com.escritorio.hubfiscal.empresa.EmpresaRepositorio;
import br.com.escritorio.hubfiscal.empresa.EmpresaService;
import br.com.escritorio.hubfiscal.importacao.ImportacaoService.Importacao;
import br.com.escritorio.hubfiscal.importacao.VendasPorNcm;
import br.com.escritorio.hubfiscal.classificacao.Agregado.ChaveAnalise;
import br.com.escritorio.hubfiscal.infra.Andamento;
import br.com.escritorio.hubfiscal.infra.J;
import br.com.escritorio.hubfiscal.infra.Paralelo;
import br.com.escritorio.hubfiscal.infra.Valores;

/**
 * Classificação tributária em lote (cClassTrib/CST) a partir de SPED e XML.
 * <p>
 * Para cada produto/serviço do cadastro: valida o NCM/NBS, lista as
 * classificações vinculadas por anexo, sugere a mais provável, confere a
 * classificação já usada nas notas e aponta o que precisa de revisão humana.
 */
@Service
public class ClassificacaoService {

    private static final Map<String, String> TIPOS_ITEM_SPED = Map.ofEntries(
            Map.entry("00", "00 – Mercadoria para revenda"), Map.entry("01", "01 – Matéria-prima"),
            Map.entry("02", "02 – Embalagem"), Map.entry("03", "03 – Produto em processo"),
            Map.entry("04", "04 – Produto acabado"), Map.entry("05", "05 – Subproduto"),
            Map.entry("06", "06 – Produto intermediário"), Map.entry("07", "07 – Material de uso e consumo"),
            Map.entry("08", "08 – Ativo imobilizado"), Map.entry("09", "09 – Serviços"),
            Map.entry("10", "10 – Outros insumos"), Map.entry("99", "99 – Outras"));

    private final CatalogoService catalogo;
    private final HubProperties props;
    private final RegrasStatus regras;
    private final ConferenciaClassificacao conferenciaLinhas;
    private final EmpresaRepositorio empresas;

    public ClassificacaoService(CatalogoService catalogo, HubProperties props, RegrasStatus regras,
            ConferenciaClassificacao conferenciaLinhas, EmpresaRepositorio empresas) {
        this.catalogo = catalogo;
        this.props = props;
        this.regras = regras;
        this.conferenciaLinhas = conferenciaLinhas;
        this.empresas = empresas;
    }

    /** Perfil de atividade de uma empresa do lote e o CNAE de onde veio. */
    public record PerfilEmpresa(PerfilAtividade perfil, String cnae, String descricaoCnae) {

        /** "Material de construção / ferragens (CNAE 4744-0/99 – Comércio varejista de ...)". */
        public String texto() {
            String c = PerfilAtividade.formatarCnae(cnae);
            return perfil.rotulo() + (c == null ? "" : " (CNAE " + c
                    + (descricaoCnae == null || descricaoCnae.isBlank() ? "" : " – " + descricaoCnae) + ")");
        }
    }

    /**
     * Perfil pelo CNAE principal do cadastro de empresas (o próprio CNPJ ou, para filial não cadastrada, outra
     * empresa da mesma raiz). Empresa fora do cadastro ou sem a consulta de CNPJ: {@link PerfilAtividade#SEM_CNAE}.
     */
    public PerfilEmpresa perfil(String cnpj) {
        String c = EmpresaService.normalizarCnpj(cnpj);
        if (c == null || c.isEmpty()) {
            return new PerfilEmpresa(PerfilAtividade.SEM_CNAE, null, null);
        }
        Optional<Empresa> e = empresas.porCnpj(c);
        if (e.isEmpty() && c.length() == 14) {
            String raiz = c.substring(0, 8);
            e = empresas.listar().stream().filter(x -> x.cnpj() != null && x.cnpj().startsWith(raiz))
                    .filter(x -> cnaePrincipal(x)[0] != null).findFirst();
        }
        String[] cnae = e.map(ClassificacaoService::cnaePrincipal).orElse(new String[2]);
        return new PerfilEmpresa(PerfilAtividade.doCnae(cnae[0]), cnae[0], cnae[1]);
    }

    /** {código, descrição} do CNAE principal guardado na última consulta de CNPJ. */
    private static String[] cnaePrincipal(Empresa e) {
        Object p = e.dadosCadastrais() == null ? null : e.dadosCadastrais().get("cnaePrincipal");
        if (p instanceof Map<?, ?> m && m.get("codigo") != null) {
            Object d = m.get("descricao");
            return new String[] { String.valueOf(m.get("codigo")), d == null ? null : String.valueOf(d) };
        }
        return new String[2];
    }


    /** Classifica todos os itens importados, com vigência na {@code data}, avisando o {@code andamento}. */
    public ResultadoClassificacao classificar(Importacao imp, LocalDate data, Andamento andamento) {
        return classificar(imp, data, null, andamento);
    }

    /**
     * Classifica só as saídas ({@link FiltroSaidas}): notas de entrada ficam de fora e, com {@code cnpjEmpresa}, só
     * entram os XMLs e SPEDs da empresa (matriz e filiais, pela raiz do CNPJ; cada filial com o próprio cadastro).
     *
     * @param cnpjEmpresa empresa escolhida na tela; null para não filtrar por emitente
     */
    public ResultadoClassificacao classificar(Importacao importada, LocalDate data, String cnpjEmpresa,
            Andamento andamento) {
        Importacao imp = FiltroSaidas.aplicar(importada, cnpjEmpresa);
        Map<String, Agregado> agregados = Agregado.agregar(imp);

        // análises distintas (NCM/NBS × modelo), em paralelo: cada uma consulta a base e as tabelas oficiais
        Set<ChaveAnalise> chaves = new LinkedHashSet<>();
        for (Agregado a : agregados.values()) {
            ChaveAnalise k = a.chaveAnalise();
            if (k != null) {
                chaves.add(k);
            }
        }
        List<ChaveAnalise> listaChaves = new ArrayList<>(chaves);
        andamento.etapa("Analisando os NCM/NBS na base oficial", listaChaves.size());
        List<AnaliseNomenclatura> resultados = Paralelo.mapear(listaChaves, props.paralelismo(),
                k -> catalogo.analisar(k.tipo(), k.codigo(), data, k.modelo()), andamento);
        Map<ChaveAnalise, AnaliseNomenclatura> analises = new HashMap<>();
        for (int i = 0; i < listaChaves.size(); i++) {
            analises.put(listaChaves.get(i), resultados.get(i));
        }

        ResultadoClassificacao res = new ResultadoClassificacao();
        res.dataReferencia = data.toString();
        res.geradoEm = Valores.dataHoraGeracao();
        res.arquivos.putAll(imp.arquivos);
        res.avisos.addAll(imp.avisos);
        Set<String> contribuintes = new LinkedHashSet<>();
        imp.speds.forEach(s -> contribuintes.add(s.nome() + " – CNPJ " + EmpresaService.formatarCnpj(s.cnpj()) + " (" + s.tipo() + ", "
                + s.dataInicial() + " a " + s.dataFinal() + ")"));
        res.contribuintes.addAll(contribuintes);
        res.vendasPorNcm = VendasPorNcm.calcular(imp, catalogo.descricoesNomenclatura(data));

        Map<String, Map<String, Object>> tabela = catalogo.classificacoes(data);
        andamento.etapa("Montando a classificação dos itens", 0);
        Map<String, PerfilEmpresa> perfis = new java.util.LinkedHashMap<>();
        for (Agregado a : agregados.values()) {
            ChaveAnalise k = a.chaveAnalise();
            PerfilEmpresa perfil = perfis.computeIfAbsent(a.donoCnpj == null ? "" : a.donoCnpj, this::perfil);
            res.linhas.add(montarLinha(a, k == null ? null : analises.get(k), tabela, data, perfil));
        }
        perfis.forEach((cnpj, p) -> res.avisos.add("Atividade usada na classificação"
                + (cnpj.isEmpty() ? "" : " de " + EmpresaService.formatarCnpj(cnpj)) + ": " + p.texto()
                + (p.perfil().anexosLiberadosVazio()
                        ? ". Benefícios de anexos que descrevem um produto específico (dispositivos médicos, "
                                + "acessibilidade, insumos agropecuários...) ficam como alternativa a confirmar, com "
                                + "sugestão de tributação integral."
                        : ".")
                + (p.perfil() == PerfilAtividade.SEM_CNAE
                        ? " Cadastre a empresa com a consulta de CNPJ para o hub usar o CNAE principal." : "")));
        conferenciaLinhas.conferir(res, imp, data, andamento);
        for (LinhaClassificacao l : res.linhas) {
            List<String> codigos = new ArrayList<>();
            l.operacoes.forEach(o -> codigos.add(o.cClassTrib()));
            codigos.add(l.cClassTribSugerido);
            for (String cod : codigos) {
                Map<String, Object> reg = cod == null ? null : tabela.get(cod);
                if (reg != null) {
                    res.descricoesClassTrib.putIfAbsent(cod, J.str(reg, "descricao"));
                }
            }
        }
        res.linhas.sort(Comparator.comparing((LinhaClassificacao l) -> l.status)
                .thenComparing(l -> l.descricao == null ? "" : l.descricao));
        res.totalItens = res.linhas.size();
        res.contagemStatus.putAll(StatusClassificacao.contagemZerada());
        res.linhas.forEach(l -> res.contagemStatus.merge(l.status.name(), 1, Integer::sum));
        return res;
    }


    private LinhaClassificacao montarLinha(Agregado a, AnaliseNomenclatura an, Map<String, Map<String, Object>> tabela,
            LocalDate data, PerfilEmpresa perfil) {
        LinhaClassificacao l = new LinhaClassificacao();
        l.atividadeEmpresa = perfil.texto();
        l.donoCnpj = a.donoCnpj;
        l.donoNome = a.donoNome;
        l.codigo = a.codigo;
        l.descricao = a.descricao;
        l.tipoItemSped = a.tipoItem == null ? null : TIPOS_ITEM_SPED.getOrDefault(a.tipoItem, a.tipoItem);
        l.origens = String.join(", ", a.origens);
        l.cfopsSaida = String.join(", ", a.cfopsSaida);
        l.cfopsEntrada = String.join(", ", a.cfopsEntrada);
        l.ocorrencias = a.ocorrencias;
        a.operacoes.forEach((k, v) -> {
            String[] p = k.split("\\|", -1);
            l.operacoes.add(new LinhaClassificacao.Operacao(p[0].isEmpty() ? null : p[0], p[1].isEmpty() ? null : p[1],
                    p[2].isEmpty() ? null : p[2], v[0].intValue(), v[1]));
        });
        l.operacoes.sort(Comparator.comparing((LinhaClassificacao.Operacao o) -> o.cfop() == null ? "" : o.cfop())
                .thenComparing(o -> o.cClassTrib() == null ? "" : o.cClassTrib()));
        l.valorTotal = a.valor;
        String par = Agregado.maisFrequente(a.paresNotas);
        if (par != null) {
            l.cstAtual = par.substring(0, par.indexOf('/'));
            l.cClassTribAtual = par.substring(par.indexOf('/') + 1);
            a.paresNotas.keySet().stream().filter(p -> !p.equals(par)).sorted().forEach(l.outrosParesNotas::add);
        }
        if (a.paresNotas.size() > 1) {
            l.observacoes.add("Notas usam mais de uma classificação para o item (CST/cClassTrib: itens): "
                    + a.paresNotas.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                            .map(e -> e.getKey() + ": " + e.getValue()).collect(Collectors.joining(", "))
                    + ". Pode ser correto se as operações forem diferentes (ex.: venda e transferência); todas foram "
                    + "conferidas na calculadora oficial.");
        }
        if (a.ncms.size() > 1) {
            l.observacoes.add("Item com mais de um NCM nos arquivos: " + a.ncms + ". Analisado o primeiro.");
        }

        if (an == null) {
            l.revisar = "09".equals(a.tipoItem)
                    ? "Serviço sem NBS: o SPED não traz a NBS. Informe a NBS para classificar."
                    : "Item sem NCM/NBS: preencha o NCM no cadastro.";
            return l.definirStatus(StatusClassificacao.SEM_NOMENCLATURA);
        }
        l.tipoNomenclatura = an.tipo();
        l.nomenclatura = an.codigo();
        l.descricaoNomenclatura = an.descricaoCompleta() != null ? an.descricaoCompleta() : an.descricao();
        l.modeloAnalisado = an.tipoDfe();
        l.impostoSeletivo = an.impostoSeletivo();
        if (!an.valida()) {
            l.revisar = "Corrija o " + an.tipo() + " no cadastro: " + an.mensagem();
            return l.definirStatus(StatusClassificacao.INVALIDO);
        }
        l.observacoes.addAll(an.observacoes());

        // candidatas do anexo, compatíveis com o documento
        List<Candidata> especificas = an.especificas().stream().filter(Candidata::dfeCompativel).toList();
        l.alternativas.addAll(an.especificas());
        List<Candidata> semCondicao = especificas.stream().filter(c -> !c.condicional()).toList();
        // anexos que descrevem um produto específico: só viram sugestão se a atividade da empresa combina
        List<Candidata> restritas = semCondicao.stream().filter(perfil.perfil()::restringe).toList();
        List<Candidata> principais = semCondicao.stream().filter(c -> !perfil.perfil().restringe(c)).toList();
        Candidata sugerida = !principais.isEmpty() ? principais.get(0) : null;
        if (sugerida == null) {
            Map<String, Object> integral = tabela.get(RegrasStatus.INTEGRAL);
            if (integral != null) {
                sugerida = catalogo.candidata(integral, null, catalogo.fundamentacoes(data), an.tipoDfe(), data);
            }
        }
        if (sugerida != null) {
            l.cstSugerido = sugerida.cst();
            l.cClassTribSugerido = sugerida.cClassTrib();
            l.descricaoSugerido = sugerida.descricao();
            l.tratamentoSugerido = sugerida.reducaoResumo();
            l.anexoSugerido = sugerida.anexo() == null ? null
                    : "Anexo " + sugerida.anexo() + (sugerida.itemAnexo() == null ? "" : ", item " + sugerida.itemAnexo())
                            + (sugerida.textoAnexo() == null ? "" : " – " + sugerida.textoAnexo());
            l.fundamentacaoSugerido = sugerida.fundamentacao();
        }
        // possibilidades por atividade (principalmente serviços)
        an.situacionais().stream()
                .filter(c -> c.categoria() == Categoria.BENEFICIO_ATIVIDADE)
                .filter(c -> perfil.perfil().mostraPossibilidade(c.cClassTrib()))
                .limit(25)
                .forEach(c -> l.outrasPossibilidades.add(c.cClassTrib() + " (" + c.reducaoResumo() + ": "
                        + abreviar(c.descricao(), 70) + ")"));

        // indicações por CFOP
        Set<String> indicados = new LinkedHashSet<>();
        for (String cfop : a.cfopsSaida) {
            Cfops.Indicacao ind = Cfops.indicacao(cfop);
            if (ind != null) {
                l.sugestoesPorCfop.add((ind.cClassTrib() == null ? "" : ind.cClassTrib() + " – ") + ind.descricao());
                if (ind.cClassTrib() != null) {
                    indicados.add(ind.cClassTrib());
                }
            }
        }

        return l.definirStatus(regras.avaliar(l, a, an, especificas, principais, sugerida, indicados, tabela,
                restritas, perfil.texto()));
    }

    static String abreviar(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}
