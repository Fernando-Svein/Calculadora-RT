package br.com.escritorio.hubfiscal.projecao;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import br.com.escritorio.hubfiscal.config.HubProperties;
import br.com.escritorio.hubfiscal.empresa.Empresa.Regime;
import br.com.escritorio.hubfiscal.empresa.EmpresaService;
import br.com.escritorio.hubfiscal.empresa.EmpresaService.EmpresaEncontrada;
import br.com.escritorio.hubfiscal.estudo.EstudoRepositorio.Estudo;
import br.com.escritorio.hubfiscal.estudo.EstudoService;
import br.com.escritorio.hubfiscal.importacao.CategoriaDespesa;
import br.com.escritorio.hubfiscal.importacao.ContaContabil;
import br.com.escritorio.hubfiscal.importacao.SpedProjecaoParser.Apuracao;
import br.com.escritorio.hubfiscal.importacao.SpedProjecaoParser.Inventario;
import br.com.escritorio.hubfiscal.infra.FilaLotes;
import br.com.escritorio.hubfiscal.infra.ResultadoStore;
import br.com.escritorio.hubfiscal.infra.Valores;
import br.com.escritorio.hubfiscal.projecao.ClassificadorOperacao.Tipo;
import br.com.escritorio.hubfiscal.projecao.DadosProjecao.Grupo;
import br.com.escritorio.hubfiscal.projecao.DadosProjecao.Soma;
import br.com.escritorio.hubfiscal.relatorio.EstudoPdf;
import br.com.escritorio.hubfiscal.seguranca.UsuarioSessao;

/**
 * Projeção do IBS/CBS e estudo comparativo (Simulador Regime Regular → Projeção), em duas etapas: (1) importar os
 * arquivos (SPED, XML, ZIP, ECD, ECF, PDF contábil), que devolve o resumo para o escritório revisar (apurações, contas
 * de despesa, estoque); (2) calcular os cenários na calculadora oficial. Os dois passam pela fila dos lotes e podem
 * ser acompanhados em {@code /hub/lote/andamento/{tarefa}}. Ferramenta exigida: Simulador Regime Regular.
 */
@RestController
@RequestMapping("/hub/projecao")
public class ProjecaoController {

    private static final MediaType XLSX = MediaType
            .parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    private final ImportacaoProjecao importacao;
    private final ProjecaoService projecao;
    private final ResultadoStore store;
    private final FilaLotes fila;
    private final Path arquivoLogo;
    private final EmpresaService empresas;
    private final EstudoService estudos;

    public ProjecaoController(ImportacaoProjecao importacao, ProjecaoService projecao, ResultadoStore store, FilaLotes fila,
            HubProperties props, EmpresaService empresas, EstudoService estudos) {
        this.importacao = importacao;
        this.projecao = projecao;
        this.store = store;
        this.fila = fila;
        this.arquivoLogo = Path.of(props.arquivoLogo());
        this.empresas = empresas;
        this.estudos = estudos;
    }

    /** Cenários oferecidos (alíquota de teste e o do application.yml, ex.: CBS 10,5%). */
    @GetMapping("/cenarios")
    public List<ProjecaoService.CenarioPedido> cenarios() {
        return projecao.cenariosPadrao();
    }

    @PostMapping("/importar")
    public Map<String, Object> importar(@RequestParam("arquivos") List<MultipartFile> arquivos,
            @RequestParam(required = false) String tarefa, @AuthenticationPrincipal UsuarioSessao usuario) {
        return fila.executar(usuario.id(), tarefa, andamento -> {
            andamento.etapa("Lendo os arquivos", 0);
            List<DadosProjecao> empresas = importacao.importarEmpresas(arquivos, andamento);
            String geradoEm = Valores.dataHoraGeracao();
            empresas.forEach(d -> d.geradoEm = geradoEm);
            if (empresas.size() == 1) {
                DadosProjecao d = empresas.get(0);
                d.id = store.guardar(d, usuario.id());
                return comCadastro(resumo(d), d, usuario);
            }
            // várias empresas: um registro só no armazenamento (o limite por usuário é de poucos resultados); a escolhida
            // vira uma importação comum em /{envio}/empresa/{indice}
            String envio = store.guardar(new EmpresasDoEnvio(empresas), usuario.id());
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("envio", envio);
            List<Map<String, Object>> lista = new java.util.ArrayList<>();
            for (int i = 0; i < empresas.size(); i++) {
                DadosProjecao d = empresas.get(i);
                Map<String, Object> e = new LinkedHashMap<>();
                e.put("indice", i);
                e.put("cnpj", d.empresaCnpj);
                e.put("nome", d.empresaNome);
                e.put("uf", d.uf);
                e.put("notasSaida", d.estabelecimentos.values().stream().mapToInt(x -> x.notasEmitidas).sum());
                e.put("notasEntrada", d.estabelecimentos.values().stream().mapToInt(x -> x.notasRecebidas).sum());
                e.put("escrituracoes", d.estabelecimentos.values().stream().mapToInt(x -> x.escrituracoes).sum());
                Map<String, Integer> tipos = new java.util.TreeMap<>();
                d.estabelecimentos.values().forEach(x -> x.tiposEscrituracao.forEach((t, n) -> tipos.merge(t, n, Integer::sum)));
                e.put("tiposEscrituracao", tipos);
                e.put("estabelecimentos", d.estabelecimentos.size());
                lista.add(e);
            }
            r.put("empresas", lista);
            return r;
        });
    }

    /** Empresas lidas num envio com arquivos de várias empresas (cada uma com os próprios dados). */
    record EmpresasDoEnvio(List<DadosProjecao> empresas) {
    }

    /** Escolhe uma empresa do envio: devolve a revisão dela, como se os arquivos fossem só dela. */
    @PostMapping("/{envio}/empresa/{indice}")
    public Map<String, Object> escolherEmpresa(@PathVariable String envio, @PathVariable int indice,
            @AuthenticationPrincipal UsuarioSessao usuario) {
        List<DadosProjecao> empresas = store.obter(envio, EmpresasDoEnvio.class, usuario.id()).empresas();
        if (indice < 0 || indice >= empresas.size()) {
            throw new br.com.escritorio.hubfiscal.config.ErroHandler.ErroNegocio("Empresa não encontrada no envio.");
        }
        DadosProjecao d = empresas.get(indice);
        // renova antes de gravar: senão a gravação podia descartar o envio (o mais antigo) e a próxima escolha falhava
        store.renovar(envio, usuario.id());
        d.id = store.guardar(d, usuario.id());
        return comCadastro(resumo(d), d, usuario);
    }

    /**
     * Estabelecimentos da empresa do estudo (matriz e filiais) que ainda não estão no cadastro: a tela abre a mesma
     * pergunta "Adicionar empresas ao cadastro?" da classificação e da auditoria ({@code empresasEncontradas}). Um
     * erro aqui não atrapalha o estudo.
     */
    private Map<String, Object> comCadastro(Map<String, Object> resumo, DadosProjecao d, UsuarioSessao usuario) {
        try {
            empresas.guardarEncontradas(encontradas(d), usuario.id()).ifPresent(t -> resumo.put("empresasEncontradas", t));
        } catch (RuntimeException e) {
            org.slf4j.LoggerFactory.getLogger(ProjecaoController.class).warn("Empresas da projeção não separadas: {}", e.getMessage());
        }
        return resumo;
    }

    /**
     * Candidatos ao cadastro: cada estabelecimento lido. O regime vem da EFD Contribuições (centralizada na matriz, vale
     * para todos): 1 = não cumulativo (Lucro Real), 2 = cumulativo (em regra, Lucro Presumido).
     */
    static List<EmpresaEncontrada> encontradas(DadosProjecao d) {
        String regime = d.incidencia == null ? null : Regime.NORMAL.name();
        String apuracao = "1".equals(d.incidencia) ? "LUCRO_REAL" : "2".equals(d.incidencia) ? "LUCRO_PRESUMIDO" : null;
        List<EmpresaEncontrada> r = new ArrayList<>();
        for (DadosProjecao.Estabelecimento e : d.estabelecimentos.values()) {
            String nome = e.nome != null && !e.nome.isBlank() ? e.nome : e.cnpj.equals(d.empresaCnpj) ? d.empresaNome : null;
            r.add(new EmpresaEncontrada(e.cnpj, nome, null, e.uf, e.municipio, regime, apuracao, e.escrituracoes > 0 ? "SPED" : "XML"));
        }
        return r;
    }

    /** Pedido de conclusão: o cálculo da tela (se houver) e o cenário aberto (o do PDF). */
    public record Conclusao(String resultado, String cenario) {
    }

    /**
     * Conclui o estudo: arquiva no histórico da empresa (com o PDF, se calculado) e libera a leitura e o cálculo da
     * memória. A tela limpa os arquivos depois disso. Concluir de novo a mesma leitura devolve o mesmo registro.
     */
    @PostMapping("/{id}/concluir")
    public Estudo concluir(@PathVariable String id, @RequestBody(required = false) Conclusao pedido,
            @AuthenticationPrincipal UsuarioSessao usuario) {
        // a leitura sai da memória ao concluir: concluir de novo (outra aba, clique repetido) devolve o que foi arquivado
        java.util.Optional<Estudo> feito = estudos.jaConcluido(id);
        if (feito.isPresent()) {
            return feito.get();
        }
        DadosProjecao d = store.obter(id, DadosProjecao.class, usuario.id());
        ResultadoProjecao r = pedido == null || pedido.resultado() == null || pedido.resultado().isBlank() ? null
                : store.obter(pedido.resultado(), ResultadoProjecao.class, usuario.id());
        Estudo e = estudos.concluir(d, r, pedido == null ? null : pedido.cenario(), logo(), usuario.nome());
        store.descartar(id, usuario.id());
        if (r != null) {
            store.descartar(r.id, usuario.id());
        }
        return e;
    }

    /** Resumo da importação (reabre a revisão sem reenviar os arquivos). */
    @GetMapping("/{id}")
    public Map<String, Object> importacao(@PathVariable String id, @AuthenticationPrincipal UsuarioSessao usuario) {
        return resumo(store.obter(id, DadosProjecao.class, usuario.id()));
    }

    @PostMapping("/{id}/calcular")
    public ResultadoProjecao calcular(@PathVariable String id, @RequestBody ProjecaoService.Parametros parametros,
            @RequestParam(required = false) String tarefa, @AuthenticationPrincipal UsuarioSessao usuario) {
        DadosProjecao d = store.obter(id, DadosProjecao.class, usuario.id());
        return fila.executar(usuario.id(), tarefa, andamento -> {
            ResultadoProjecao r = projecao.calcular(d, parametros, andamento);
            r.id = store.guardar(r, usuario.id());
            return r;
        });
    }

    @GetMapping("/resultado/{id}")
    public ResultadoProjecao resultado(@PathVariable String id, @AuthenticationPrincipal UsuarioSessao usuario) {
        return store.obter(id, ResultadoProjecao.class, usuario.id());
    }

    @GetMapping("/resultado/{id}/excel")
    public ResponseEntity<byte[]> excel(@PathVariable String id, @RequestParam(required = false) String cenario,
            @AuthenticationPrincipal UsuarioSessao usuario) {
        ResultadoProjecao r = store.obter(id, ResultadoProjecao.class, usuario.id()).apenas(cenario);
        return arquivo(ProjecaoExcel.gerar(r), XLSX, "projecao-ibs-cbs", ".xlsx");
    }

    /** Estudo em PDF no formato de apresentação (uma seção por página). */
    @GetMapping("/resultado/{id}/pdf")
    public ResponseEntity<byte[]> pdf(@PathVariable String id, @RequestParam(required = false) String cenario,
            @AuthenticationPrincipal UsuarioSessao usuario) {
        ResultadoProjecao r = store.obter(id, ResultadoProjecao.class, usuario.id()).apenas(cenario);
        return arquivo(EstudoPdf.gerar(r, cenario, logo(), usuario.nome()), MediaType.APPLICATION_PDF, "estudo-reforma-tributaria", ".pdf");
    }

    /** Logo do escritório para o PDF (null sem logo). */
    private byte[] logo() {
        try {
            if (Files.isRegularFile(arquivoLogo)) {
                return Files.readAllBytes(arquivoLogo);
            }
        } catch (Exception e) {
            // sem logo
        }
        return null;
    }

    private static ResponseEntity<byte[]> arquivo(byte[] bytes, MediaType tipo, String prefixo, String extensao) {
        String nome = prefixo + "-" + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE) + extensao;
        HttpHeaders h = new HttpHeaders();
        h.setContentType(tipo);
        h.setContentDisposition(ContentDisposition.attachment().filename(nome, StandardCharsets.UTF_8).build());
        return ResponseEntity.ok().headers(h).body(bytes);
    }

    // ------------------------------------------------------------------ resumo para a tela

    /** Linhas da lista "Arquivos lidos" enviadas à tela (envios de NFC-e têm centenas de milhares de notas). */
    static final int ARQUIVOS_NA_TELA = 1000;

    /**
     * Até {@link #ARQUIVOS_NA_TELA} linhas da lista de arquivos, primeiro as que pedem atenção (ignorados, cancelados,
     * de outra empresa...) e depois as notas lidas normalmente ("emitida/recebida pela empresa"). O total vai à parte.
     */
    static Map<String, String> arquivosParaTela(Map<String, String> arquivos) {
        if (arquivos.size() <= ARQUIVOS_NA_TELA) {
            return arquivos;
        }
        Map<String, String> r = new LinkedHashMap<>();
        for (boolean rotina : new boolean[] { false, true }) {
            for (Map.Entry<String, String> e : arquivos.entrySet()) {
                if (r.size() >= ARQUIVOS_NA_TELA) {
                    return r;
                }
                boolean lida = e.getValue() != null && e.getValue().contains(" pela empresa, ");
                if (lida == rotina) {
                    r.put(e.getKey(), e.getValue());
                }
            }
        }
        return r;
    }

    static Map<String, Object> resumo(DadosProjecao d) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("id", d.id);
        r.put("geradoEm", d.geradoEm);
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("cnpj", d.empresaCnpj);
        e.put("nome", d.empresaNome);
        e.put("uf", d.uf);
        e.put("municipio", d.municipio);
        r.put("empresa", e);
        // matriz primeiro, depois as filiais com mais notas
        r.put("notasSaida", d.estabelecimentos.values().stream().mapToInt(x -> x.notasEmitidas).sum());
        r.put("notasEntrada", d.estabelecimentos.values().stream().mapToInt(x -> x.notasRecebidas).sum());
        r.put("estabelecimentos", ProjecaoService.ordemEstabelecimentos(d).stream()
                .map(x -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("cnpj", x.cnpj);
                    m.put("nome", x.nome);
                    m.put("matriz", x.matriz());
                    m.put("uf", x.uf);
                    m.put("municipio", x.municipio);
                    m.put("nomeMunicipio", x.nomeMunicipio);
                    m.put("notasEmitidas", x.notasEmitidas);
                    m.put("notasRecebidas", x.notasRecebidas);
                    m.put("escrituracoes", x.escrituracoes);
                    m.put("tiposEscrituracao", x.tiposEscrituracao);
                    m.put("semMovimento", x.semMovimento());
                    return m;
                }).toList());
        r.put("incidencia", d.incidencia);
        r.put("incidenciaNotas", d.incidencia == null ? d.incidenciaPelasNotas() : null);
        r.put("documentosXml", d.documentosXml);
        r.put("lancamentosSped", d.lancamentosSped);

        List<Map<String, Object>> meses = new ArrayList<>();
        for (YearMonth m : d.meses()) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("mes", m.toString());
            BigDecimal[] v = new BigDecimal[6]; // vendas, devoluções de venda, compras, compras do Simples, devoluções de compra
            java.util.Arrays.fill(v, BigDecimal.ZERO);
            for (Map.Entry<Grupo, Soma> g : d.grupos.entrySet()) {
                if (!g.getKey().mes().equals(m)) {
                    continue;
                }
                BigDecimal valor = g.getValue().valorOperacao();
                switch (g.getKey().tipo()) {
                    case VENDA -> v[0] = v[0].add(valor);
                    case DEVOLUCAO_VENDA -> v[1] = v[1].add(valor);
                    case COMPRA -> {
                        if (g.getKey().simples()) {
                            v[3] = v[3].add(valor);
                        } else {
                            v[2] = v[2].add(valor);
                        }
                    }
                    case DEVOLUCAO_COMPRA -> v[4] = v[4].add(valor);
                    default -> {
                        // não agregado
                    }
                }
            }
            x.put("vendas", v[0]);
            x.put("devolucoesVenda", v[1]);
            x.put("compras", v[2]);
            x.put("comprasSimples", v[3]);
            x.put("devolucoesCompra", v[4]);
            Apuracao a = d.apuracoes.get(m);
            DadosProjecao.PisCofinsNotas pn = d.pisCofinsNotas.get(m);
            boolean semEfd = a == null || a.pis == null;
            if (semEfd && pn != null && d.pisCofinsDasNotas()) {
                // regime cumulativo sem a EFD Contribuições: o destacado nas notas é o valor a recolher estimado
                x.put("pis", pn.pisCumulativo());
                x.put("cofins", pn.cofinsCumulativo());
                x.put("pisCofinsOrigem", "notas");
            } else {
                x.put("pis", a == null ? null : a.pis);
                x.put("cofins", a == null ? null : a.cofins);
                x.put("pisCofinsOrigem", semEfd ? null : "efd");
            }
            if (semEfd && pn != null) {
                x.put("pisNotas", pn.pis);
                x.put("cofinsNotas", pn.cofins);
            }
            x.put("icms", a == null ? null : a.icms);
            x.put("icmsProprio", a == null ? null : a.icmsProprio);
            x.put("icmsSt", a == null ? null : a.icmsSt);
            x.put("icmsDifal", a == null ? null : a.icmsDifal);
            x.put("icmsSaldoCredor", a == null ? null : a.icmsSaldoCredor);
            x.put("icmsDebitos", a == null ? null : a.icmsDebitos);
            x.put("icmsCreditos", a == null ? null : a.icmsCreditos);
            x.put("icmsSaldoAnterior", a == null ? null : a.icmsSaldoAnterior);
            x.put("receitaBruta", a == null ? null : a.receitaBruta);
            meses.add(x);
        }
        r.put("meses", meses);
        r.put("grupos", d.grupos.size());

        // categorias que já vêm das notas (SPED/XML): marcar a conta do balancete contaria o crédito duas vezes
        java.util.Set<ClassificadorOperacao.Categoria> nasNotas = java.util.EnumSet.noneOf(ClassificadorOperacao.Categoria.class);
        d.grupos.keySet().stream().filter(g -> g.tipo() == Tipo.COMPRA && g.categoria() != null).forEach(g -> nasNotas.add(g.categoria()));
        List<Map<String, Object>> contas = new ArrayList<>();
        for (int i = 0; i < d.contas.size(); i++) {
            ContaContabil c = d.contas.get(i);
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("indice", i);
            x.put("codigo", c.codigo);
            x.put("descricao", c.descricao);
            x.put("tipo", c.tipo.name());
            x.put("origem", c.origem);
            x.put("sintetica", c.sintetica);
            x.put("criterio", c.criterio);
            x.put("total", c.tipo == ContaContabil.Tipo.ESTOQUE ? ultimoSaldo(c) : c.total());
            CategoriaDespesa cat = c.tipo == ContaContabil.Tipo.DESPESA ? CategoriaDespesa.sugerir(c.descricao) : null;
            ClassificadorOperacao.Categoria naNota = cat == null ? null : switch (cat) {
                case ENERGIA -> ClassificadorOperacao.Categoria.ENERGIA;
                case COMUNICACAO -> ClassificadorOperacao.Categoria.COMUNICACAO;
                case FRETE -> ClassificadorOperacao.Categoria.TRANSPORTE;
                case SERVICOS -> ClassificadorOperacao.Categoria.SERVICO;
                case MATERIAIS -> ClassificadorOperacao.Categoria.USO_CONSUMO;
                default -> null;
            };
            boolean duplicaria = naNota != null && nasNotas.contains(naNota);
            x.put("categoria", cat == null ? null : cat.rotulo());
            x.put("apoioAdministrativo", c.tipo == ContaContabil.Tipo.DESPESA && CategoriaDespesa.apoioAdministrativo(c.descricao));
            x.put("geraCredito", cat != null && cat.geraCredito() && !c.sintetica && !duplicaria);
            x.put("modelo", cat == null ? 91 : cat.modelo());
            String nota = cat == null ? null : cat.nota();
            if (duplicaria) {
                nota = "já há notas de " + naNota.rotulo().toLowerCase(java.util.Locale.ROOT) + " no SPED/XML enviado: marque só se "
                        + "esta despesa não estiver nessas notas (senão o crédito conta duas vezes)" + (nota == null ? "" : "; " + nota);
            }
            if (c.sintetica) {
                nota = "conta sintética (soma de outras do mesmo arquivo): marque as contas analíticas" + (nota == null ? "" : "; " + nota);
            }
            x.put("nota", nota);
            contas.add(x);
        }
        r.put("contas", contas);

        // estoque de abertura: inventário (H005) mais recente ou conta de estoque da contabilidade
        List<Map<String, Object>> estoques = new ArrayList<>();
        d.inventarios.stream().sorted(Comparator.comparing(Inventario::data, Comparator.nullsFirst(String::compareTo)).reversed())
                .forEach(inv -> estoques.add(Map.of("origem", "Inventário do SPED (H005) de " + inv.data(), "valor", inv.valor())));
        for (ContaContabil c : d.contas) {
            if (c.tipo == ContaContabil.Tipo.ESTOQUE && !c.porMes.isEmpty()) {
                YearMonth ultimo = c.porMes.keySet().stream().max(YearMonth::compareTo).orElseThrow();
                estoques.add(Map.of("origem", "Conta " + (c.codigo == null ? "" : c.codigo + " ") + c.descricao + " em " + ultimo
                        + " (" + c.origem + ")", "valor", c.porMes.get(ultimo).abs()));
            }
        }
        r.put("estoques", estoques);
        r.put("foraPorCfop", d.foraPorCfop);
        r.put("arquivos", arquivosParaTela(d.arquivos));
        r.put("arquivosTotal", d.arquivos.size());
        r.put("avisos", d.avisos);
        long vendas = d.grupos.keySet().stream().filter(g -> g.tipo() == Tipo.VENDA).count();
        r.put("temMovimento", vendas > 0);
        return r;
    }

    private static BigDecimal ultimoSaldo(ContaContabil c) {
        return c.porMes.entrySet().stream().max(Map.Entry.comparingByKey()).map(x -> x.getValue().abs()).orElse(BigDecimal.ZERO);
    }
}
