package br.com.escritorio.hubfiscal.relatorio;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;

import br.com.escritorio.hubfiscal.empresa.EmpresaService;
import br.com.escritorio.hubfiscal.projecao.ClassificadorOperacao;
import br.com.escritorio.hubfiscal.projecao.ResultadoProjecao;
import br.com.escritorio.hubfiscal.projecao.ResultadoProjecao.Cenario;
import br.com.escritorio.hubfiscal.projecao.ResultadoProjecao.Mes;

/**
 * Estudo tributário em PDF no formato de apresentação (páginas 16:9, uma seção por página): capa, crédito do estoque,
 * o que muda, tributos atuais × cenário, vendas de mercadorias × serviços (se houver serviço), compras e créditos, conciliação, despesas, créditos por mês, CBS mês a mês,
 * comparativo final, itens recusados e premissas. Os números são os do {@link ResultadoProjecao} (IBS/CBS calculados
 * pela calculadora oficial). Fontes padrão do PDF (Helvetica, WinAnsi): símbolos fora dela viram equivalentes simples.
 */
public final class EstudoPdf {

    private static final PDRectangle PAGINA = new PDRectangle(960, 540);
    private static final float M = 48;
    private static final float LARGURA = PAGINA.getWidth() - 2 * M;
    private static final float[] AZUL = { 0.09f, 0.20f, 0.36f };
    private static final float[] AZUL_CLARO = { 0.91f, 0.94f, 0.98f };
    private static final float[] DESTAQUE = { 0.00f, 0.33f, 0.83f };
    private static final float[] CINZA = { 0.36f, 0.39f, 0.44f };
    private static final float[] LINHA = { 0.84f, 0.86f, 0.90f };
    private static final float[] TEXTO = { 0.12f, 0.13f, 0.15f };
    private static final float[] BRANCO = { 1, 1, 1 };
    private static final float[] VERDE = { 0.14f, 0.44f, 0.25f };
    private static final Locale BR = Locale.forLanguageTag("pt-BR");
    private static final String SERVICOS = ClassificadorOperacao.Categoria.SERVICO.rotulo();

    private final PDFont normal = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
    private final PDFont negrito = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
    private final Map<Character, String> trocas = new HashMap<>();
    private final PDDocument doc = new PDDocument();
    private PDPageContentStream cs;
    private int secao;
    private float y;
    private final ResultadoProjecao r;
    private final Cenario c;
    private final byte[] logo;
    private final String autor;

    private EstudoPdf(ResultadoProjecao r, Cenario c, byte[] logo, String autor) {
        this.r = r;
        this.c = c;
        this.logo = logo;
        this.autor = autor;
    }

    /**
     * @param cenarioId cenário principal do estudo (id); null = o primeiro de 2027 em diante (o que substitui PIS/Cofins)
     */
    public static byte[] gerar(ResultadoProjecao r, String cenarioId, byte[] logo, String autor) {
        if (r.cenarios.isEmpty()) {
            throw new IllegalArgumentException("A projeção não tem cenário calculado.");
        }
        Cenario escolhido = r.cenarios.stream().filter(x -> x.id != null && x.id.equals(cenarioId)).findFirst()
                .orElse(r.cenarios.stream().filter(x -> x.substituiPisCofins).findFirst().orElse(r.cenarios.get(0)));
        EstudoPdf e = new EstudoPdf(r, escolhido, logo, autor);
        try {
            return e.montar();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private byte[] montar() throws IOException {
        try (doc) {
            capa();
            if (r.cenarios.size() > 1) {
                comparativoCenarios();
            }
            if (!r.estoque.isEmpty() && c.substituiPisCofins) {
                estoque();
            }
            oQueMuda();
            tributosAtuais();
            if (c.porCategoria.stream().anyMatch(x -> x.natureza().startsWith("Vendas") && SERVICOS.equals(x.categoria()))) {
                vendasPorTipo();
            }
            if (!c.classificacoesVendas.isEmpty()) {
                classificacoes();
            }
            compras();
            conciliacao();
            despesas();
            creditosPorMes();
            cbsMesAMes();
            comparativoFinal();
            if (!c.estabelecimentos.isEmpty()) {
                porEstabelecimento();
            }
            if (!c.rejeitados.isEmpty()) {
                recusados();
            }
            premissas();
            rodape();
            cs.close();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    // ------------------------------------------------------------------ páginas

    private void capa() throws IOException {
        nova(null, null);
        cs.setNonStrokingColor(AZUL[0], AZUL[1], AZUL[2]);
        cs.addRect(0, 0, 300, PAGINA.getHeight());
        cs.fill();
        if (logo != null) {
            try {
                PDImageXObject img = PDImageXObject.createFromByteArray(doc, logo, "logo");
                float w = Math.min(200, img.getWidth() * 60f / img.getHeight());
                float h = w * img.getHeight() / img.getWidth();
                cs.setNonStrokingColor(1f, 1f, 1f);
                cs.addRect(M - 8, PAGINA.getHeight() - M - h - 8, w + 16, h + 16);
                cs.fill();
                cs.drawImage(img, M, PAGINA.getHeight() - M - h, w, h);
            } catch (IOException | RuntimeException e) {
                // logo ilegível: segue sem ela
            }
        }
        texto("01", negrito, 44, M, 120, BRANCO);
        texto("ESTUDO TRIBUTÁRIO", negrito, 11, M, 96, BRANCO);
        float x = 340;
        String hoje = LocalDate.now().format(DateTimeFormatter.ofPattern("dd/MM/yyyy"));
        texto("Data de referência: " + hoje + " | CNPJ " + EmpresaService.formatarCnpj(String.valueOf(r.empresa.get("cnpj"))),
                normal, 10, x, 470, CINZA);
        float yy = 420;
        for (String l : quebrar(String.valueOf(r.empresa.get("nome") == null ? "Empresa" : r.empresa.get("nome")).toUpperCase(BR),
                negrito, 30, LARGURA - x + M)) {
            texto(l, negrito, 30, x, yy, AZUL);
            yy -= 36;
        }
        texto("Tributação atual e cenário de " + c.ano, negrito, 18, x, yy - 6, TEXTO);
        texto("Comparativo mensal e análise de possíveis créditos", normal, 14, x, yy - 30, CINZA);
        texto("Base: " + periodoExtenso(), normal, 12, x, yy - 54, CINZA);
        y = yy - 90;
        paragrafo("Cenário: " + c.rotulo + ". IBS e CBS calculados item a item pela calculadora oficial da Receita Federal; "
                + "histórico repetido mês a mês. Valores condicionados à documentação e à elegibilidade dos créditos.", x, 11);
        texto("Estudo preliminar para apresentação ao cliente" + (autor == null ? "" : " · preparado por " + autor), normal, 9.5f, x,
                M, CINZA);
    }

    private void comparativoCenarios() throws IOException {
        nova("Comparativo dos cenários", "Carga atual × cenários calculados na calculadora oficial");
        List<String[]> kp = new ArrayList<>();
        for (Cenario x : r.cenarios) {
            kp.add(new String[] { x.rotulo, moeda(x.total.cargaCenario), "diferença " + moeda(x.total.diferenca) + " ("
                    + variacao(x.total) + ")" });
        }
        kpis(kp, -1);
        List<List<String>> linhas = new ArrayList<>();
        for (Cenario x : r.cenarios) {
            linhas.add(List.of(x.rotulo, moeda(x.total.cargaAtual), moeda(x.total.getCbsBruta()), moeda(x.total.getCreditosCbs()),
                    moeda(x.total.cbsRecolher), moeda(x.total.ibsRecolher), moeda(x.total.cargaCenario)));
        }
        tabela(new String[] { "Cenário", "Carga atual", "CBS bruta", "Créditos CBS", "CBS a recolher", "IBS a recolher", "Carga no cenário" },
                new float[] { 3.2f, 1, 1, 1, 1, 1, 1.1f }, linhas, false);
        nota("Em 2026 a CBS e o IBS de teste são informativos: a carga do cenário de 2026 mantém PIS, Cofins e ICMS.");
    }

    private void estoque() throws IOException {
        nova("Crédito presumido do estoque inicial", "LC 214/2025, art. 381 | Crédito exclusivo de CBS");
        BigDecimal valor = (BigDecimal) r.estoque.get("valor");
        BigDecimal pct = (BigDecimal) r.estoque.get("percentual");
        BigDecimal credito = (BigDecimal) r.estoque.get("credito");
        int parcelas = r.estoque.get("parcelas") == null ? 12 : (Integer) r.estoque.get("parcelas");
        BigDecimal parcela = credito.divide(BigDecimal.valueOf(parcelas), 2, RoundingMode.HALF_EVEN);
        kpis(List.of(new String[] { "Estoque informado", moeda(valor), null },
                new String[] { "Crédito potencial: " + num(pct) + "%", moeda(credito), null },
                new String[] { "Parcela mensal estimada", moeda(parcela), parcelas + " parcelas" }), 1);
        int mesIni = r.estoque.get("mesPrimeiraParcela") == null ? 2 : (Integer) r.estoque.get("mesPrimeiraParcela");
        paragrafo("Estoque reconhecido na abertura de janeiro de " + c.ano + ". Utilização em " + parcelas + " parcelas a partir de "
                + mesExtenso(mesIni) + " de " + c.ano + ".", M, 12);
        paragrafo("No período projetado: " + contarParcelas() + " parcela(s), " + moeda(c.total.creditoEstoque) + ". Saldo para parcelas "
                + "posteriores: " + moeda(credito.subtract(c.total.creditoEstoque).max(BigDecimal.ZERO)) + ".", M, 12);
        nota("Percentual informado pelo escritório: confirme na LC 214/2025 o percentual aplicável ao regime da empresa"
                + ("2".equals(r.empresa.get("incidencia")) ? " (a EFD Contribuições indica regime cumulativo)." : "."));
    }

    private void oQueMuda() throws IOException {
        nova("O que muda para a empresa em " + c.ano, "LC 214/2025 | transição da Reforma Tributária do consumo");
        kpis(List.of(new String[] { "Tributos substituídos", "PIS e Cofins", null },
                new String[] { "Tributo federal novo", "CBS", c.substituiPisCofins ? "alíquota " + aliquotaCbs() : "alíquota de teste" },
                new String[] { "Tributos que coexistem", "ICMS e IBS", "IBS " + aliquotaIbs() }), -1);
        paragrafo("O ICMS permanece na transição. " + (c.substituiPisCofins ? "CBS de " + aliquotaCbs()
                + ": hipótese do cenário, não alíquota legal definitiva." : "Em 2026 vigoram as alíquotas de teste da base oficial."), M, 12);
        String inc = String.valueOf(r.empresa.get("incidencia"));
        paragrafo(switch (inc) {
            case "1" -> "Incidência não cumulativa do PIS/Cofins identificada na EFD Contribuições (Lucro Real).";
            case "2" -> "Incidência cumulativa do PIS/Cofins identificada na EFD Contribuições (em regra, Lucro Presumido): "
                    + "no IBS/CBS a empresa passa a ter crédito amplo sobre as aquisições.";
            case "3" -> "Incidências cumulativa e não cumulativa do PIS/Cofins na EFD Contribuições.";
            default -> "2".equals(r.empresa.get("incidenciaNotas"))
                    ? "Regime cumulativo do PIS/Cofins indicado pelas alíquotas das notas (0,65% e 3%; em regra, Lucro Presumido). "
                            + "Sem a EFD Contribuições, o PIS e a Cofins atuais são os destacados nas notas emitidas: "
                            + "no IBS/CBS a empresa passa a ter crédito amplo sobre as aquisições."
                    : "1".equals(r.empresa.get("incidenciaNotas"))
                            ? "Regime não cumulativo do PIS/Cofins indicado pelas alíquotas das notas (1,65% e 7,6%)."
                            : "Regime do PIS/Cofins não identificado (envie a EFD Contribuições).";
        } + " Bases e créditos futuros sujeitos à validação.", M, 12);
    }

    private void tributosAtuais() throws IOException {
        nova("Tributos atuais e cenário bruto de " + c.ano, "EFD Contribuições (M200/M600) e calculadora oficial | histórico repetido");
        List<List<String>> l = new ArrayList<>();
        for (Mes m : c.meses) {
            l.add(List.of(nomeMes(m.mes), moeda(m.baseVendas), moeda(m.pis.add(m.cofins)), moeda(m.getCbsBruta()), moeda(m.getIbsBruto())));
        }
        Mes t = c.total;
        l.add(List.of("Total", moeda(t.baseVendas), moeda(t.pis.add(t.cofins)), moeda(t.getCbsBruta()), moeda(t.getIbsBruto())));
        tabela(new String[] { "Mês", "Base das vendas (calculadora)", "PIS + Cofins", "CBS bruta " + aliquotaCbs(), "IBS bruto " + aliquotaIbs() },
                new float[] { 1.2f, 1.6f, 1.2f, 1.2f, 1.2f }, l, true);
    }

    /** Vendas separadas em mercadorias e serviços (só quando há serviço prestado: NFS-e ou serviço do SPED). */
    private void vendasPorTipo() throws IOException {
        nova("Vendas: mercadorias e serviços", "Débito de CBS e IBS de cada tipo de venda | calculadora oficial");
        BigDecimal baseMerc = BigDecimal.ZERO, baseServ = BigDecimal.ZERO, cbsServ = BigDecimal.ZERO;
        BigDecimal base = BigDecimal.ZERO, cbs = BigDecimal.ZERO, ibs = BigDecimal.ZERO;
        List<List<String>> l = new ArrayList<>();
        // ordem: mercadorias (e demais vendas), serviços, devoluções
        List<ResultadoProjecao.Linha> ordem = new ArrayList<>(c.porCategoria);
        ordem.sort(java.util.Comparator.comparingInt(x -> x.natureza().startsWith("Devoluções de vendas") ? 2
                : SERVICOS.equals(x.categoria()) ? 1 : 0));
        for (ResultadoProjecao.Linha x : ordem) {
            boolean devolucao = x.natureza().startsWith("Devoluções de vendas");
            if (!devolucao && !x.natureza().startsWith("Vendas")) {
                continue;
            }
            // devoluções reduzem o débito: entram negativas, e o total fecha com a CBS bruta
            BigDecimal sinal = devolucao ? BigDecimal.ONE.negate() : BigDecimal.ONE;
            BigDecimal b = x.base().multiply(sinal), cb = x.cbs().multiply(sinal), ib = x.ibs().multiply(sinal);
            String tipo = devolucao ? "Devoluções de vendas" : x.categoria().isEmpty() ? "Vendas" : x.categoria();
            l.add(List.of(tipo, moeda(b), moeda(cb), moeda(ib)));
            base = base.add(b);
            cbs = cbs.add(cb);
            ibs = ibs.add(ib);
            if (!devolucao && SERVICOS.equals(x.categoria())) {
                baseServ = baseServ.add(x.base());
                cbsServ = cbsServ.add(x.cbs());
            } else if (!devolucao) {
                baseMerc = baseMerc.add(x.base());
            }
        }
        l.add(List.of("Total", moeda(base), moeda(cbs), moeda(ibs)));
        BigDecimal vendas = baseMerc.add(baseServ);
        String parte = vendas.signum() == 0 ? null
                : baseServ.multiply(BigDecimal.valueOf(100)).divide(vendas, 1, RoundingMode.HALF_EVEN).toPlainString().replace('.', ',')
                        + "% das vendas";
        kpis(List.of(new String[] { "Base das mercadorias", moeda(baseMerc), null },
                new String[] { "Base dos serviços", moeda(baseServ), parte },
                new String[] { "CBS dos serviços", moeda(cbsServ), "alíquota " + aliquotaCbs() + ", com as reduções" }), 2);
        tabela(new String[] { "Tipo de venda", "Base", "CBS", "IBS" }, new float[] { 2.2f, 1, 1, 1 }, l, true);
        nota("Serviços: NFS-e emitidas (padrão nacional e municipal) e serviços da EFD Contribuições. Base = valor do serviço − "
                + "desconto incondicionado − ISS (até 2032 o ISS sai da base do IBS e da CBS); NFS-e canceladas ou substituídas não "
                + "entram. O ISS não entra na comparação: fica igual até 2028 e cai de 2029 a 2032.");
        if ("2".equals(r.empresa.get("incidencia")) || "2".equals(r.empresa.get("incidenciaNotas"))) {
            nota("Hoje os serviços pagam PIS (0,65%) e Cofins (3%) cumulativos sobre o valor, já somados no PIS + Cofins atual "
                    + "deste estudo.");
        }
        nota("A redução de alíquota de cada serviço (cClassTrib) aparece em \"Vendas por classificação aplicada\".");
    }

    private void compras() throws IOException {
        nova("Compras e créditos", "Notas de entrada (XML/SPED) | crédito calculado pela calculadora oficial");
        Mes t = c.total;
        if (c.semNotasDeCompra) {
            kpis(List.of(new String[] { "Notas de compra", "não enviadas", "créditos não estimados" },
                    new String[] { "Estorno de CBS", moeda(t.devolucaoCompraCbs.negate()), "devoluções de compra" },
                    new String[] { "Estorno de IBS", moeda(t.devolucaoCompraIbs.negate()), "devoluções de compra" }), 0);
            paragrafo("Nenhuma nota de compra (XML de entrada ou EFD ICMS/IPI) foi enviada: o crédito de IBS e CBS sobre as compras "
                    + "não foi estimado, e a CBS e o IBS a recolher deste estudo ficam acima do que seriam. As devoluções de compra "
                    + "emitidas pela empresa estornam o crédito da compra original e aparecem como valor negativo.", M, 12);
        } else {
            kpis(List.of(new String[] { "Base das compras", moeda(t.baseCompras), null },
                    new String[] { "CBS potencial (compras)", moeda(t.creditoComprasCbs), t.devolucaoCompraCbs.signum() > 0
                            ? "estorno de devoluções: " + moeda(t.devolucaoCompraCbs.negate()) : null },
                    new String[] { "IBS potencial (compras)", moeda(t.creditoComprasIbs), t.devolucaoCompraIbs.signum() > 0
                            ? "estorno de devoluções: " + moeda(t.devolucaoCompraIbs.negate()) : null }), 1);
        }
        List<List<String>> l = new ArrayList<>();
        for (ResultadoProjecao.Linha x : c.porCategoria) {
            // despesas do balancete têm página própria e não entram na base das compras
            if ((x.natureza().startsWith("Compras") || x.natureza().startsWith("Devoluções de compras"))
                    && !"Despesas do balancete".equals(x.categoria())) {
                l.add(List.of(x.natureza(), x.categoria().isEmpty() ? "–" : x.categoria(), moeda(x.base()), moeda(x.cbs()), moeda(x.ibs())));
            }
        }
        if (!l.isEmpty()) {
            tabela(new String[] { "Natureza", "Categoria", "Base", "CBS", "IBS" }, new float[] { 1.4f, 1.6f, 1, 1, 1 }, l, false);
        }
        nota("Crédito condicionado à elegibilidade, à tributação do fornecedor e à extinção do débito."
                + (c.comprasSimples.signum() > 0 ? " Compras de fornecedores do Simples (" + moeda(c.comprasSimples) + ") não entraram." : ""));
    }

    private void conciliacao() throws IOException {
        nova("Conciliação das vendas e devoluções", "Notas × EFD Contribuições (M210) × contabilidade | não equivale à receita contábil");
        Map<String, BigDecimal> k = r.conciliacao;
        List<String[]> kp = new ArrayList<>();
        kp.add(new String[] { "Vendas (notas)", moeda(k.get("vendas")), null });
        kp.add(new String[] { "Devoluções de vendas", moeda(k.get("devolucoes")), null });
        if (k.containsKey("receitaEfdContribuicoes")) {
            kp.add(new String[] { "Receita bruta (M210)", moeda(k.get("receitaEfdContribuicoes")), null });
        } else if (k.containsKey("receitaContabil")) {
            kp.add(new String[] { "Receitas (contabilidade)", moeda(k.get("receitaContabil")), null });
        }
        kpis(kp, -1);
        paragrafo("Vendas menos devoluções: " + moeda(k.get("vendasLiquidas")) + "."
                + (k.containsKey("diferencaEfdContribuicoes") ? " Diferença em relação à receita da EFD Contribuições: "
                        + moeda(k.get("diferencaEfdContribuicoes")) + "." : ""), M, 12);
        nota("A diferença exige conciliação dos documentos, exclusões tributárias (ex.: ICMS fora da base do PIS/Cofins) e períodos. "
                + "Não comprova erro fiscal.");
    }

    private void despesas() throws IOException {
        nova("Créditos potenciais das despesas", "Balancete/DRE (ECD, ECF ou PDF) | só as contas marcadas pelo escritório");
        BigDecimal base = BigDecimal.ZERO;
        List<List<String>> l = new ArrayList<>();
        for (ResultadoProjecao.DespesaUsada d : c.despesas) {
            base = base.add(d.valor());
            l.add(List.of((d.conta() == null ? "" : d.conta() + " ") + d.descricao(), d.cClassTrib(), moeda(d.valor()), moeda(d.cbs()), moeda(d.ibs())));
        }
        kpis(List.of(new String[] { "Despesas selecionadas", moeda(base), null },
                new String[] { "CBS potencial", moeda(c.total.creditoDespesasCbs), null },
                new String[] { "Média mensal (referência)", moeda(c.meses.isEmpty() ? BigDecimal.ZERO
                        : c.total.creditoDespesasCbs.divide(BigDecimal.valueOf(c.meses.size()), 2, RoundingMode.HALF_EVEN)), null }), 1);
        if (l.isEmpty()) {
            paragrafo("Nenhuma despesa do balancete foi marcada como geradora de crédito. Aluguel, energia, fretes, serviços e outras "
                    + "despesas sem nota importada podem gerar crédito e permanecem pendentes de análise.", M, 12);
        } else {
            tabela(new String[] { "Conta", "cClassTrib", "Base", "Crédito CBS", "Crédito IBS" }, new float[] { 3, 0.8f, 1, 1, 1 },
                    l.size() > 10 ? l.subList(0, 10) : l, false);
            if (l.size() > 10) {
                nota((l.size() - 10) + " conta(s) a mais na planilha Excel.");
            }
        }
        nota("Folha de pagamento, tributos, despesas financeiras e depreciação não geram crédito automático.");
    }

    private void creditosPorMes() throws IOException {
        nova("Créditos potenciais por mês", "Compras, despesas e estoque | valores condicionados");
        List<List<String>> l = new ArrayList<>();
        for (Mes m : c.meses) {
            l.add(List.of(nomeMes(m.mes), moeda(m.getCbsBruta()), creditoCompras(m), moeda(m.devolucaoCompraCbs.negate()),
                    moeda(m.creditoDespesasCbs), moeda(m.creditoEstoque)));
        }
        Mes t = c.total;
        l.add(List.of("Total", moeda(t.getCbsBruta()), creditoCompras(t), moeda(t.devolucaoCompraCbs.negate()), moeda(t.creditoDespesasCbs),
                moeda(t.creditoEstoque)));
        tabela(new String[] { "Mês", "CBS bruta", "Compras", "Estorno (devol. compras)", "Despesas", "Estoque" },
                new float[] { 1.2f, 1, 1, 1.2f, 1, 1 }, l, true);
        nota("Total dos créditos de CBS do cenário (compras − estornos + despesas + estoque): " + moeda(t.getCreditosCbs()) + "."
                + (c.semNotasDeCompra ? " Sem notas de compra no envio: o crédito das compras não foi estimado." : ""));
    }

    private void cbsMesAMes() throws IOException {
        nova("CBS e créditos mês a mês", "Apuração com saldo credor transportado | calculadora oficial");
        List<List<String>> l = new ArrayList<>();
        for (Mes m : c.meses) {
            l.add(List.of(nomeMes(m.mes), moeda(m.pis.add(m.cofins)), moeda(m.getCbsBruta()), moeda(m.getCreditosCbs()), moeda(m.cbsRecolher)));
        }
        Mes t = c.total;
        l.add(List.of("Total", moeda(t.pis.add(t.cofins)), moeda(t.getCbsBruta()), moeda(t.getCreditosCbs()), moeda(t.cbsRecolher)));
        tabela(new String[] { "Mês", "PIS + Cofins (atual)", "CBS bruta " + c.ano, "Créditos", "CBS a recolher" },
                new float[] { 1.2f, 1, 1, 1, 1 }, l, true);
        if (t.saldoCredorCbs.signum() > 0) {
            nota("Saldo credor de CBS no fim do período: " + moeda(t.saldoCredorCbs) + ".");
        }
    }

    private void comparativoFinal() throws IOException {
        nova("Comparativo da carga atual e cenário " + c.ano, "IBS e CBS da calculadora oficial; ICMS do histórico mantido");
        Mes t = c.total;
        kpis(List.of(new String[] { "Atual: valores a recolher", moeda(t.cargaAtual), null },
                new String[] { c.ano + ": subtotal do cenário", moeda(t.cargaCenario), null },
                new String[] { "Diferença no cenário", moeda(t.diferenca), variacao(t) }), 2);
        List<List<String>> l = new ArrayList<>();
        l.add(List.of("PIS e Cofins / CBS bruta", moeda(t.pis.add(t.cofins)), moeda(t.getCbsBruta())));
        l.add(List.of("Crédito: compras", "–", c.semNotasDeCompra ? "não estimado" : "− " + moeda(t.creditoComprasCbs)));
        if (t.devolucaoCompraCbs.signum() != 0) {
            l.add(List.of("Estorno: devoluções de compra", "–", "+ " + moeda(t.devolucaoCompraCbs)));
        }
        l.add(List.of("Crédito: despesas selecionadas", "–", "− " + moeda(t.creditoDespesasCbs)));
        l.add(List.of("Crédito: estoque", "–", "− " + moeda(t.creditoEstoque)));
        l.add(List.of("CBS a recolher", "–", moeda(t.cbsRecolher)));
        l.add(List.of("ICMS próprio / IBS a recolher", moeda(t.icms), moeda(t.icms.add(t.ibsRecolher))));
        l.add(List.of("Subtotal apresentado", moeda(t.cargaAtual), moeda(t.cargaCenario)));
        tabela(new String[] { "Composição", "Atual", "Cenário " + c.ano }, new float[] { 2.2f, 1, 1 }, l, true);
        nota("Não é previsão de imposto efetivo: validar estoque, despesas, estornos e créditos com o responsável fiscal."
                + (c.substituiPisCofins ? "" : " Em 2026 a CBS e o IBS de teste não aumentam a carga."));
    }

    /** Crédito das compras do mês, ou "não estimado" sem notas de compra no envio. */
    private String creditoCompras(Mes m) {
        return c.semNotasDeCompra ? "não estimado" : moeda(m.creditoComprasCbs);
    }

    /** Matriz e filiais: o resultado de cada estabelecimento, com o município dele, e o consolidado da empresa no fim. */
    private void porEstabelecimento() throws IOException {
        nova("Resultado por estabelecimento e consolidado", "Cada estabelecimento calculado com o próprio município | " + c.ano);
        List<List<String>> l = new ArrayList<>();
        for (ResultadoProjecao.PorEstabelecimento e : c.estabelecimentos) {
            Mes t = e.total;
            l.add(List.of(e.getRotulo(), moeda(t.cargaAtual), moeda(t.baseVendas), moeda(t.cbsRecolher), moeda(t.ibsRecolher),
                    moeda(t.icms), moeda(t.cargaCenario), moeda(t.diferenca)));
        }
        Mes t = c.total;
        l.add(List.of("Consolidado (empresa)", moeda(t.cargaAtual), moeda(t.baseVendas), moeda(t.cbsRecolher), moeda(t.ibsRecolher),
                moeda(t.icms), moeda(t.cargaCenario), moeda(t.diferenca)));
        tabela(new String[] { "Estabelecimento", "Carga atual", "Base das vendas", "CBS a recolher", "IBS a recolher", "ICMS",
                "Carga no cenário", "Diferença" }, new float[] { 3f, 1, 1, 1, 1, 1, 1, 1 }, l, true);
        nota("Despesas do balancete e crédito do estoque são da empresa: entram só no consolidado. PIS e Cofins vêm da EFD "
                + "Contribuições, que é centralizada na matriz. O detalhe mês a mês de cada estabelecimento está na planilha Excel.");
    }

    /** Vendas por classificação aplicada e os benefícios que ficaram para o contador confirmar. */
    private void classificacoes() throws IOException {
        nova("Vendas por classificação aplicada", "De onde vem cada redução de alíquota");
        List<List<String>> l = new ArrayList<>();
        java.math.BigDecimal total = java.math.BigDecimal.ZERO;
        for (ResultadoProjecao.ClassificacaoVendas x : c.classificacoesVendas) {
            l.add(List.of(x.cClassTrib(), x.tratamento() == null ? "" : x.tratamento(), x.origem(), String.valueOf(x.ncms()),
                    moeda(x.base())));
            total = total.add(x.base());
        }
        l.add(List.of("Total", "", "", "", moeda(total)));
        tabela(new String[] { "cClassTrib", "Tratamento", "Origem da classificação", "NCMs/NBS", "Base de vendas" },
                new float[] { 0.8f, 1.3f, 2.6f, 0.5f, 1.1f }, l, true);
        nota("Ordem: a classificação da própria nota; sem ela, a que a empresa usa nas demais notas do mesmo NCM/NBS; sem nenhuma, "
                + "a sugestão pelo NCM/NBS da tabela oficial, sem alíquota zero e só com benefício de anexo que combina com a atividade "
                + "da empresa" + (c.atividadeEmpresa == null ? "" : " (" + c.atividadeEmpresa + ")") + ".");
        if (!c.beneficiosNaoAplicados.isEmpty()) {
            List<List<String>> b = new ArrayList<>();
            java.math.BigDecimal soma = java.math.BigDecimal.ZERO;
            for (ResultadoProjecao.BeneficioNaoAplicado x : c.beneficiosNaoAplicados) {
                soma = soma.add(x.base());
                if (b.size() < 12) {
                    b.add(List.of(x.ncm(), x.cClassTrib() + " – " + x.tratamento(), x.aplicada(), motivoCurto(x.motivo()),
                            moeda(x.base())));
                }
            }
            tabela(new String[] { "NCM/NBS", "Benefício na tabela", "Aplicada", "Por que ficou fora", "Base de vendas" },
                    new float[] { 0.8f, 1.3f, 0.7f, 2.9f, 1 }, b, false);
            nota("Benefícios a confirmar: " + moeda(soma) + " de vendas de NCMs/NBS com redução ou alíquota zero na tabela oficial "
                    + "ficaram com a classificação aplicada acima. Se o benefício valer para o produto, a carga projetada fica menor."
                    + (c.beneficiosNaoAplicados.size() > 12 ? " Lista completa na planilha." : ""));
        }
    }

    /** Motivo resumido para caber na célula (o texto inteiro fica na tela e na planilha). */
    private static String motivoCurto(String m) {
        if (m == null) {
            return "";
        }
        if (m.startsWith("alíquota zero")) {
            return "Alíquota zero: confirmar";
        }
        if (m.startsWith("o Anexo ")) {
            return "Anexo " + m.substring(8, m.indexOf(' ', 8)) + " não combina com o CNAE";
        }
        if (m.startsWith("as notas")) {
            return "Notas da empresa usam outra";
        }
        return m;
    }

    private void recusados() throws IOException {
        nova("Itens recusados pela calculadora oficial", "Fora dos totais | corrija a classificação e calcule de novo");
        List<List<String>> l = new ArrayList<>();
        for (ResultadoProjecao.Rejeitado x : c.rejeitados.subList(0, Math.min(12, c.rejeitados.size()))) {
            l.add(List.of(x.mes(), x.natureza(), x.nomenclatura() == null ? "–" : x.nomenclatura(), x.cClassTrib(), moeda(x.baseEstimada()),
                    x.mensagem()));
        }
        tabela(new String[] { "Mês", "Natureza", "NCM/NBS", "cClassTrib", "Base", "Motivo" }, new float[] { 0.8f, 1.2f, 0.9f, 0.8f, 1, 3.6f },
                l, false);
        nota(c.rejeitados.size() + " item(ns) recusado(s), base estimada de " + moeda(c.baseRejeitada) + ". Lista completa na planilha.");
    }

    private void premissas() throws IOException {
        nova("Premissas e limitações", "Leia antes de apresentar");
        for (String p : r.premissas) {
            if (y < M + 40) {
                nova("Premissas e limitações (continuação)", null);
            }
            marcador(p);
        }
        for (String a : c.avisos) {
            if (y < M + 40) {
                nova("Premissas e limitações (continuação)", null);
            }
            marcador(a);
        }
    }

    // ------------------------------------------------------------------ blocos de layout

    /** Nova página com número da seção, título e subtítulo (null = capa, sem cabeçalho). */
    private void nova(String titulo, String subtitulo) throws IOException {
        if (cs != null) {
            if (secao > 1) {
                rodape(); // a capa não tem rodapé
            }
            cs.close();
        }
        PDPage p = new PDPage(PAGINA);
        doc.addPage(p);
        cs = new PDPageContentStream(doc, p);
        secao++;
        y = PAGINA.getHeight() - M;
        if (titulo == null) {
            return;
        }
        String n = String.format("%02d", secao);
        float wn = largura(n, negrito, 26);
        texto(n, negrito, 26, M + LARGURA - wn, y - 22, LINHA);
        texto(titulo, negrito, 22, M, y - 20, AZUL);
        y -= 30;
        if (subtitulo != null) {
            texto(subtitulo, normal, 10.5f, M, y - 12, CINZA);
            y -= 18;
        }
        linha(y - 6, DESTAQUE, 1.4f, 70);
        y -= 26;
    }

    private void rodape() throws IOException {
        linha(M - 14, LINHA, 0.5f, LARGURA);
        texto(cortar("Hub Fiscal · Estudo preliminar · IBS/CBS calculados pela calculadora oficial da Receita Federal · " + c.rotulo,
                normal, 8, LARGURA - 60), normal, 8, M, M - 26, CINZA);
        String pg = String.valueOf(secao);
        texto(pg, normal, 8, M + LARGURA - largura(pg, normal, 8), M - 26, CINZA);
    }

    /** Quadros de destaque: [rótulo, valor, complemento]; {@code realce} = índice do quadro em azul (-1: nenhum). */
    private void kpis(List<String[]> quadros, int realce) throws IOException {
        int n = quadros.size();
        float gap = 16;
        float w = (LARGURA - gap * (n - 1)) / n;
        float h = 78;
        for (int i = 0; i < n; i++) {
            String[] q = quadros.get(i);
            float x = M + i * (w + gap);
            boolean azul = i == realce;
            float[] fundo = azul ? AZUL : AZUL_CLARO;
            cs.setNonStrokingColor(fundo[0], fundo[1], fundo[2]);
            cs.addRect(x, y - h, w, h);
            cs.fill();
            texto(cortar(q[0], normal, 10.5f, w - 24), normal, 10.5f, x + 12, y - 20, azul ? BRANCO : CINZA);
            float tam = 22;
            while (tam > 12 && largura(q[1], negrito, tam) > w - 24) {
                tam -= 1;
            }
            texto(q[1], negrito, tam, x + 12, y - 48, azul ? BRANCO : AZUL);
            if (q[2] != null) {
                texto(cortar(q[2], normal, 9.5f, w - 24), normal, 9.5f, x + 12, y - 66, azul ? BRANCO : CINZA);
            }
        }
        y -= h + 20;
    }

    /** Tabela com cabeçalho azul; colunas numéricas (todas menos a primeira) alinhadas à direita. */
    private void tabela(String[] titulos, float[] pesos, List<List<String>> linhas, boolean ultimaTotal) throws IOException {
        float soma = 0;
        for (float p : pesos) {
            soma += p;
        }
        float[] w = new float[pesos.length];
        for (int i = 0; i < w.length; i++) {
            w[i] = pesos[i] / soma * LARGURA;
        }
        float tam = linhas.size() > 11 ? 9 : 10;
        float alt = linhas.size() > 11 ? 18 : 21;
        float cab = 24;
        cs.setNonStrokingColor(AZUL[0], AZUL[1], AZUL[2]);
        cs.addRect(M, y - cab, LARGURA, cab);
        cs.fill();
        float x = M;
        for (int i = 0; i < titulos.length; i++) {
            String t = cortar(titulos[i], negrito, tam, w[i] - 12);
            boolean direita = !linhas.isEmpty() && i < linhas.get(0).size() && numerico(linhas.get(0).get(i));
            float px = direita ? x + w[i] - 8 - largura(t, negrito, tam) : x + 8;
            texto(t, negrito, tam, px, y - cab + 8, BRANCO);
            x += w[i];
        }
        y -= cab;
        for (int n = 0; n < linhas.size(); n++) {
            if (y - alt < M + 6) {
                nova("(continuação)", null);
            }
            boolean total = ultimaTotal && n == linhas.size() - 1;
            if (total || n % 2 == 1) {
                float[] f = total ? AZUL_CLARO : new float[] { 0.97f, 0.975f, 0.985f };
                cs.setNonStrokingColor(f[0], f[1], f[2]);
                cs.addRect(M, y - alt, LARGURA, alt);
                cs.fill();
            }
            x = M;
            List<String> l = linhas.get(n);
            for (int i = 0; i < titulos.length && i < l.size(); i++) {
                PDFont f = total ? negrito : normal;
                String t = cortar(l.get(i) == null ? "" : l.get(i), f, tam, w[i] - 12);
                float px = !numerico(t) ? x + 8 : x + w[i] - 8 - largura(t, f, tam);
                float[] cor = t.startsWith("− ") ? VERDE : TEXTO;
                texto(t, f, tam, px, y - alt + 6.5f, cor);
                x += w[i];
            }
            y -= alt;
            linha(y, LINHA, 0.4f, LARGURA);
        }
        y -= 14;
    }

    /** Valor (R$, número ou %): alinhado à direita na tabela. */
    private static boolean numerico(String s) {
        return s != null && (s.startsWith("R$") || s.startsWith("− R$") || s.equals("–") || s.matches("[-+]?[\\d.,]+%?"));
    }

    private void paragrafo(String s, float x, float tam) throws IOException {
        for (String l : quebrar(s, normal, tam, M + LARGURA - x)) {
            texto(l, normal, tam, x, y - tam, TEXTO);
            y -= tam + 5;
        }
        y -= 6;
    }

    private void nota(String s) throws IOException {
        if (y < M + 30) {
            return;
        }
        for (String l : quebrar(s, normal, 9.5f, LARGURA)) {
            texto(l, normal, 9.5f, M, y - 9.5f, CINZA);
            y -= 13;
        }
        y -= 4;
    }

    private void marcador(String s) throws IOException {
        List<String> ls = quebrar(s, normal, 11, LARGURA - 16);
        texto("•", negrito, 11, M, y - 11, DESTAQUE);
        for (String l : ls) {
            texto(l, normal, 11, M + 14, y - 11, TEXTO);
            y -= 15;
        }
        y -= 6;
    }

    private void linha(float yl, float[] cor, float esp, float comprimento) throws IOException {
        cs.setStrokingColor(cor[0], cor[1], cor[2]);
        cs.setLineWidth(esp);
        cs.moveTo(M, yl);
        cs.lineTo(M + comprimento, yl);
        cs.stroke();
    }

    private void texto(String s, PDFont f, float tam, float x, float yBase, float[] cor) throws IOException {
        if (s == null || s.isEmpty()) {
            return;
        }
        cs.beginText();
        cs.setFont(f, tam);
        cs.setNonStrokingColor(cor[0], cor[1], cor[2]);
        cs.newLineAtOffset(x, yBase);
        cs.showText(seguro(s, f));
        cs.endText();
    }

    private float largura(String s, PDFont f, float tam) throws IOException {
        return f.getStringWidth(seguro(s, f)) / 1000 * tam;
    }

    private List<String> quebrar(String s, PDFont f, float tam, float max) throws IOException {
        List<String> r = new ArrayList<>();
        StringBuilder atual = new StringBuilder();
        for (String p : (s == null ? "" : s.replaceAll("\\s+", " ").trim()).split(" ")) {
            String t = atual.isEmpty() ? p : atual + " " + p;
            if (largura(t, f, tam) <= max || atual.isEmpty()) {
                atual = new StringBuilder(t);
            } else {
                r.add(atual.toString());
                atual = new StringBuilder(p);
            }
        }
        if (!atual.isEmpty()) {
            r.add(atual.toString());
        }
        return r;
    }

    private String cortar(String s, PDFont f, float tam, float max) throws IOException {
        if (largura(s, f, tam) <= max) {
            return s;
        }
        // corte direto pela proporção (evita medir caractere a caractere em textos longos), depois ajuste fino
        int n = Math.max(1, (int) (s.length() * max / largura(s, f, tam)));
        String t = s.substring(0, Math.min(n, s.length()));
        while (t.length() > 1 && largura(t + "…", f, tam) > max) {
            t = t.substring(0, t.length() - 1);
        }
        return t + "…";
    }

    /** Caracteres fora da codificação WinAnsi das fontes padrão viram equivalentes simples. */
    private String seguro(String s, PDFont f) {
        StringBuilder b = new StringBuilder(s.length());
        for (char ch : s.toCharArray()) {
            b.append(trocas.computeIfAbsent(ch, x -> {
                if (Character.isISOControl(x)) {
                    return " ";
                }
                try {
                    f.encode(String.valueOf(x));
                    return String.valueOf(x);
                } catch (IOException | IllegalArgumentException e) {
                    return switch (x) {
                        case '−' -> "-";
                        case '×' -> "x";
                        case '→' -> "->";
                        case '≥' -> ">=";
                        case '≤' -> "<=";
                        case ' ', ' ' -> " ";
                        default -> "?";
                    };
                }
            }));
        }
        return b.toString();
    }

    // ------------------------------------------------------------------ valores

    private static String moeda(BigDecimal v) {
        NumberFormat nf = NumberFormat.getNumberInstance(BR);
        nf.setMinimumFractionDigits(2);
        nf.setMaximumFractionDigits(2);
        return "R$ " + nf.format(v == null ? BigDecimal.ZERO : v);
    }

    private static String num(BigDecimal v) {
        NumberFormat nf = NumberFormat.getNumberInstance(BR);
        nf.setMaximumFractionDigits(4);
        return v == null ? "–" : nf.format(v);
    }

    private static String variacao(Mes t) {
        if (t.cargaAtual.signum() == 0) {
            return "–";
        }
        BigDecimal p = t.diferenca.multiply(BigDecimal.valueOf(100)).divide(t.cargaAtual, 2, RoundingMode.HALF_EVEN);
        return (p.signum() > 0 ? "+" : "") + num(p) + "%";
    }

    private String aliquotaCbs() {
        return c.cbs == null ? "0,9%" : num(c.cbs) + "%";
    }

    private String aliquotaIbs() {
        return c.ibsUf == null ? "0,1%" : num(c.ibsUf.add(c.ibsMun == null ? BigDecimal.ZERO : c.ibsMun)) + "%";
    }

    private int contarParcelas() {
        return (int) c.meses.stream().filter(m -> m.creditoEstoque.signum() > 0).count();
    }

    private String periodoExtenso() {
        String[] p = r.periodoOrigem == null ? new String[0] : r.periodoOrigem.split(" a ");
        if (p.length != 2) {
            return String.valueOf(r.periodoOrigem);
        }
        YearMonth a = YearMonth.parse(p[0]);
        YearMonth b = YearMonth.parse(p[1]);
        return mesExtenso(a.getMonthValue()) + (a.getYear() == b.getYear() ? "" : " de " + a.getYear()) + " a "
                + mesExtenso(b.getMonthValue()) + " de " + b.getYear();
    }

    private static String mesExtenso(int m) {
        return java.time.Month.of(m).getDisplayName(TextStyle.FULL, BR);
    }

    private static String nomeMes(String aaaaMm) {
        try {
            String s = mesExtenso(YearMonth.parse(aaaaMm).getMonthValue());
            return s.substring(0, 1).toUpperCase(BR) + s.substring(1);
        } catch (RuntimeException e) {
            return aaaaMm;
        }
    }
}
