/* Precificação de mercadoria tributada pelo ICMS no Pará: custo, preço de venda, DRE e comparativo 2026 × 2027. */
'use strict';

(() => {
  // ================================================================== motor (só contas, nenhuma tela)
  // Exposto em Hub.motorPrecificacao para conferência. Percentuais chegam em % (19 = 19%) e saem em fração (0,19).
  const Motor = (() => {
    // LC 123/2006, Anexo I (comércio): receita até, alíquota nominal, parcela a deduzir e repartição dos tributos
    const REP_1_2 = { irpj: 0.055, csll: 0.035, cof: 0.1274, pis: 0.0276, cpp: 0.415, icms: 0.34 };
    const REP_3_5 = { irpj: 0.055, csll: 0.035, cof: 0.1274, pis: 0.0276, cpp: 0.42, icms: 0.335 };
    const ANEXO_I = [
      { ate: 180000, nominal: 0.04, deducao: 0, reparticao: REP_1_2 },
      { ate: 360000, nominal: 0.073, deducao: 5940, reparticao: REP_1_2 },
      { ate: 720000, nominal: 0.095, deducao: 13860, reparticao: REP_3_5 },
      { ate: 1800000, nominal: 0.107, deducao: 22500, reparticao: REP_3_5 },
      { ate: 3600000, nominal: 0.143, deducao: 87300, reparticao: REP_3_5 },
      { ate: 4800000, nominal: 0.19, deducao: 378000, reparticao: { irpj: 0.135, csll: 0.1, cof: 0.2827, pis: 0.0613, cpp: 0.421, icms: 0 } },
    ];
    const LIMITE_SIMPLES = 4800000;

    /** Faixa do Anexo I pela RBT12. Acima do limite usa a 6ª faixa só como referência (empresa sujeita à exclusão). */
    function simples(rbt12) {
      let i = ANEXO_I.findIndex((f) => rbt12 <= f.ate);
      if (i === -1) i = ANEXO_I.length - 1;
      const f = ANEXO_I[i];
      return {
        faixa: i + 1, nominal: f.nominal, deducao: f.deducao,
        efetiva: rbt12 > 0 ? (rbt12 * f.nominal - f.deducao) / rbt12 : f.nominal,
        inicio: i ? ANEXO_I[i - 1].ate : 0, limite: f.ate, reparticao: f.reparticao,
        // 6ª faixa = acima do sublimite de R$ 3,6 milhões: o ICMS sai do DAS e é apurado pelo regime normal
        icmsForaDoDas: i === ANEXO_I.length - 1, acimaDoLimite: rbt12 > LIMITE_SIMPLES,
      };
    }

    // Os 4 cenários do produto no Simples. Em 2027 "mono" passa a significar CBS fora do DAS (DAS sem a parcela que era de PIS/Cofins).
    const CENARIOS = [
      { n: 1, campo: 'das1', st: 0, mono: 0, rotulo: 'ICMS tributado · PIS/Cofins tributado', rotulo2027: 'CBS no DAS · ICMS tributado' },
      { n: 2, campo: 'das2', st: 0, mono: 1, rotulo: 'ICMS tributado · PIS/Cofins monofásico', rotulo2027: 'CBS fora do DAS · ICMS tributado' },
      { n: 3, campo: 'das3', st: 1, mono: 0, rotulo: 'ICMS-ST · PIS/Cofins tributado', rotulo2027: 'CBS no DAS · ICMS-ST' },
      { n: 4, campo: 'das4', st: 1, mono: 1, rotulo: 'ICMS-ST · PIS/Cofins monofásico', rotulo2027: 'CBS fora do DAS · ICMS-ST' },
    ];
    const cenarioDe = (st, mono) => CENARIOS.find((c) => c.st === +!!st && c.mono === +!!mono);
    // no ST sai a parcela do ICMS; no monofásico saem as de PIS e Cofins
    const tributoNoDas = (tributo, c) => !((c.mono && (tributo === 'pis' || tributo === 'cof')) || (c.st && tributo === 'icms'));

    /** Alíquota do DAS (%) de cada cenário, pela RBT12. */
    function aliquotasDosCenarios(rbt12) {
      const x = simples(rbt12);
      const r = x.reparticao;
      const e = x.efetiva * 100;
      const excluida = (c) => (c.st ? r.icms : 0) + (c.mono ? r.pis + r.cof : 0);
      const out = {};
      CENARIOS.forEach((c) => { out[c.campo] = Math.round(e * (1 - excluida(c)) * 10000) / 10000; });
      return out;
    }

    // Origem da compra (para empresa no Pará): define a alíquota de entrada (Resolução do Senado 22/1989 e 13/2012)
    const ORIGENS = {
      int: { rotulo: 'Interna – fornecedor do Pará', aliq: 19 },
      s7: { rotulo: 'Sul e Sudeste, exceto ES (7%)', aliq: 7 },
      n12: { rotulo: 'Norte, Nordeste, Centro-Oeste e ES (12%)', aliq: 12 },
      imp: { rotulo: 'Importada ou com conteúdo de importação acima de 40% (4%)', aliq: 4 },
    };
    /** Alíquota interestadual da venda a partir do Pará: 12% a qualquer UF; 4% para mercadoria importada. */
    const aliqInterestadualSaida = (origem) => (origem === 'imp' ? 4 : 12);

    /** MVA aplicada: ajustada quando a carga do substituto (alíquota de entrada) é menor que a interna. */
    function mva(p) {
      const aliqEntrada = p.icmsEnt / 100;
      const interna = p.icmsInt / 100;
      const ajustada = aliqEntrada < interna;
      return { ajustada, aplicada: ajustada ? (1 + p.mva / 100) * (1 - aliqEntrada) / (1 - interna) - 1 : p.mva / 100 };
    }

    /** ICMS da venda: alíquota interna do Pará ou, na venda a não contribuinte de outra UF, a interestadual. */
    const aliqSaidaDe = (p) => (p.dif ? aliqInterestadualSaida(p.origem) : p.icmsSai) / 100;

    function precificar(p, descontoAlternativo) {
      if (p.modelo === '2027') return precificar2027(p, descontoAlternativo);
      const simplesNacional = p.reg === 'S';
      const lucroReal = p.reg === 'R';
      const st = !!p.st;
      const mono = !!p.mono;
      const faixaSimples = simples(p.rbt12);
      const icmsForaDoDas = simplesNacional && faixaSimples.icmsForaDoDas;
      const compra = p.pc;
      const ipi = compra * p.ipi / 100;
      const frete = compra * p.frete / 100;
      const aliqEntrada = p.icmsEnt / 100;
      const aliqSaida = aliqSaidaDe(p);
      const aliqPis = lucroReal ? 0.0165 : 0.0065;
      const aliqCofins = lucroReal ? 0.076 : 0.03;

      // ---- custo: o frete destacado na NF de compra integra a base do ICMS da compra
      const icmsProprioCompra = (compra + frete) * aliqEntrada;
      const creditoIcms = (st || (simplesNacional && !icmsForaDoDas)) ? 0 : icmsProprioCompra;
      const baseCreditoPisCofins = compra + ipi + frete - creditoIcms; // Lei 14.592/2023: sem o ICMS destacado
      const temCreditoPisCofins = lucroReal && !mono;
      const creditoPis = temCreditoPisCofins ? baseCreditoPisCofins * aliqPis : 0;
      const creditoCofins = temCreditoPisCofins ? baseCreditoPisCofins * aliqCofins : 0;
      const m = mva(p);
      const baseSt = st ? (compra + ipi + frete) * (1 + m.aplicada) : 0;
      const stRetido = st && p.stModo === 'retido';
      const stInformado = stRetido && p.stRetido > 0;
      const icmsSt = st ? (stInformado ? p.stRetido : Math.max(0, baseSt * p.icmsInt / 100 - icmsProprioCompra)) : 0;
      // antecipação na entrada interestadual: custo só para o Simples (no regime normal vira crédito na apuração)
      const antecipacao = simplesNacional && !st ? compra * p.antec / 100 : 0;
      const custo = compra - creditoIcms - creditoPis - creditoCofins + ipi + frete + icmsSt + antecipacao;

      // ---- tributos sobre a venda (% do preço)
      const debitaIcmsProprio = !st && (!simplesNacional || icmsForaDoDas);
      const icmsVenda = debitaIcmsProprio ? aliqSaida : 0;
      const difal = (!simplesNacional && !st && p.dif) ? Math.max(0, p.destR / 100 - aliqSaida) : 0;
      const baseSemIcms = 1 - icmsVenda; // STF, Tema 69: ICMS fora da base do PIS/Cofins
      const pisVenda = (simplesNacional || mono) ? 0 : aliqPis * baseSemIcms;
      const cofinsVenda = (simplesNacional || mono) ? 0 : aliqCofins * baseSemIcms;
      const irpjCsll = simplesNacional ? 0 : p.irpj / 100;
      const margemOperacional = p.mg / 100;
      const lucroDesejado = p.lucro / 100;
      const cenario = cenarioDe(st, mono);
      const dasPeloMedio = simplesNacional && p.modoDas === 'medio';
      const das = simplesNacional ? (dasPeloMedio ? p.dasMedio : p[cenario.campo]) / 100 : 0;
      const tributosVenda = icmsVenda + difal + irpjCsll + pisVenda + cofinsVenda + das;

      // STJ, Tema 1125: o ICMS-ST pago na entrada sai da base do PIS/Cofins da venda
      const aliqExclusaoSt = (!simplesNacional && st && !mono) ? pisVenda + cofinsVenda : 0;
      const icmsStExcluido = st ? icmsSt : 0;
      const economiaTema1125 = aliqExclusaoSt * icmsStExcluido;
      const custoParaPreco = custo - economiaTema1125;

      // ---- preço (método A: divisor pelo lucro desejado · método B: índice sobre a compra)
      const fatorA = 1 - tributosVenda - margemOperacional - lucroDesejado;
      const precoA = fatorA > 0 ? custoParaPreco / fatorA : NaN;
      const precoB = p.idxMode === 'add' ? compra * (1 + p.idx) : compra * p.idx;
      const lucroImplicitoB = precoB > 0 ? 1 - tributosVenda - margemOperacional - custoParaPreco / precoB : NaN;
      const fatorB = precoB > 0 ? custoParaPreco / precoB : NaN;
      const preco = p.m === 'A' ? precoA : precoB;

      // ---- desconto e lucro
      const desconto = (descontoAlternativo ?? p.desc) / 100;
      const precoComDesconto = preco * (1 - desconto);
      const stExcluidoNaVenda = Math.min(icmsStExcluido, Math.max(precoComDesconto, 0));
      const lucro = precoComDesconto * (1 - tributosVenda - margemOperacional) - custo + aliqExclusaoSt * stExcluidoNaVenda;
      const sobra = 1 - tributosVenda - margemOperacional;

      return {
        simplesNacional, lucroReal, st, mono, faixaSimples, icmsForaDoDas, cenario, das, dasPeloMedio, antecipacao,
        compra, ipi, frete, creditoIcms, creditoPis, creditoCofins, temCreditoPisCofins, aliqPis, aliqCofins,
        icmsProprioCompra, mvaAjustada: m.ajustada, mvaAplicada: m.aplicada, baseSt, icmsSt, stRetido, stInformado, custo,
        aliqSaida, aliqIcms: icmsVenda, icmsVenda, difal, pisVenda, cofinsVenda, irpjCsll, margemOperacional, lucroDesejado, tributosVenda,
        aliqExclusaoSt, icmsStExcluido, economiaTema1125, stExcluidoNaVenda, custoParaPreco,
        fatorA, precoA, precoB, lucroImplicitoB, fatorB, preco, desconto, precoComDesconto, lucro,
        margem: precoComDesconto ? lucro / precoComDesconto : NaN,
        descontoMaximo: sobra > 0 ? 1 - custoParaPreco / sobra / preco : NaN,
        indiceEquivalenteA: p.idxMode === 'add' ? precoA / compra - 1 : precoA / compra,
        totalNota: precoComDesconto, cbsVenda: 0, ibsVenda: 0, multiplicadorNota: 1,
      };
    }

    // ---- Modelo 2027 (LC 214/2025): PIS/Cofins extintos; CBS e IBS cobrados por fora do preço, com crédito na compra.
    // Simples: CBS/IBS dentro do DAS (cenários 1 e 3) ou pelo regime regular (cenários 2 e 4 = DAS sem a parcela que era de PIS/Cofins).
    function precificar2027(p, descontoAlternativo) {
      const simplesNacional = p.reg === 'S';
      const lucroReal = p.reg === 'R';
      const st = !!p.st;
      const simplesFora = simplesNacional && p.snIbsCbs === 'fora';
      const cobraPorFora = !simplesNacional || simplesFora; // destaca CBS/IBS na nota e toma crédito na compra
      const faixaSimples = simples(p.rbt12);
      const icmsForaDoDas = simplesNacional && faixaSimples.icmsForaDoDas;
      const compra = p.pc;
      const ipi = compra * p.ipi / 100;
      const frete = compra * p.frete / 100;
      const aliqEntrada = p.icmsEnt / 100;
      const aliqSaida = aliqSaidaDe(p);
      const reducao = (p.redCbs || 0) / 100;
      // 2027–2028: o IBS de teste (0,1%) é compensado na CBS; aliqCbs é a carga total por fora (CBS + IBS)
      const aliqCbs = p.aliqCbs / 100 * (1 - reducao);
      const aliqIbs = Math.min(p.aliqIbs / 100 * (1 - reducao), aliqCbs);

      // ---- custo: o preço de compra informado é o TOTAL da NF de compra (com ICMS próprio e CBS/IBS; sem ICMS-ST)
      const fornecedorRegular = p.fornecedor !== 'simples';
      const naBase = p.cbsBaseIcms ? 1 : 0;
      // compra: decisão judicial é da empresa, não do fornecedor; a nota de compra segue a orientação do fisco
      const naBaseCompra = 1;
      const aliqCbsIbsForn = fornecedorRegular ? (p.cbsForn / 100) * (1 - reducao) : 0;
      // fornecedor regular: com CBS/IBS na base do ICMS, o total da NF é a própria base do ICMS;
      // a CBS/IBS incide sobre o valor sem ICMS (LC 214/2025, art. 12, § 2º): valor = (total − ICMS) ÷ (1 + alíquota)
      const decompor = (total) => {
        if (fornecedorRegular && naBaseCompra) { const icms = total * aliqEntrada; return { icms, sem: (total - icms) / (1 + aliqCbsIbsForn) }; }
        return { icms: total * aliqEntrada, sem: total * (1 - aliqEntrada) };
      };
      const nfProdutos = decompor(compra);
      const nfFrete = decompor(frete);
      const cbsIbsCompra = aliqCbsIbsForn * nfProdutos.sem;
      const cbsIbsFreteCompra = aliqCbsIbsForn * nfFrete.sem;
      const icmsProprioCompra = nfProdutos.icms + nfFrete.icms;
      const creditoIcms = (st || (simplesNacional && !icmsForaDoDas)) ? 0 : icmsProprioCompra;
      const m = mva(p);
      const baseSt = st ? (compra + ipi + frete) * (1 + m.aplicada) : 0;
      const stRetido = st && p.stModo === 'retido';
      const stInformado = stRetido && p.stRetido > 0;
      const icmsSt = st ? (stInformado ? p.stRetido : Math.max(0, baseSt * p.icmsInt / 100 - icmsProprioCompra)) : 0;
      const antecipacao = simplesNacional && !st ? compra * p.antec / 100 : 0;
      // crédito: integral do destacado pelo fornecedor regular; de fornecedor do Simples, o informado (parcela de CBS/IBS do DAS dele)
      const creditoCbsIbs = cobraPorFora ? (fornecedorRegular ? cbsIbsCompra + cbsIbsFreteCompra : (compra + frete) * (p.credSimples || 0) / 100) : 0;
      const custo = compra - creditoIcms - creditoCbsIbs + ipi + frete + icmsSt + antecipacao;

      // ---- tributos dentro do preço (% do preço sem CBS/IBS)
      const debitaIcmsProprio = !st && (!simplesNacional || icmsForaDoDas);
      const aliqIcms = debitaIcmsProprio ? aliqSaida : 0;
      // com CBS/IBS na base do ICMS: ICMS = alíquota × (preço + CBS + IBS), sendo CBS/IBS = alíquota × (preço − ICMS)
      const tPorFora = cobraPorFora ? aliqCbs : 0;
      const icmsVenda = aliqIcms * (1 + naBase * tPorFora) / (1 + aliqIcms * naBase * tPorFora);
      const difal = (!simplesNacional && !st && p.dif) ? Math.max(0, p.destR / 100 - aliqSaida) : 0;
      const irpjCsll = simplesNacional ? 0 : p.irpj / 100;
      const margemOperacional = p.mg / 100;
      const lucroDesejado = p.lucro / 100;
      const cenario = cenarioDe(st, simplesFora ? 1 : 0);
      const dasPeloMedio = simplesNacional && p.modoDas === 'medio';
      const das = simplesNacional ? (dasPeloMedio ? p.dasMedio : p[cenario.campo]) / 100 : 0;
      const tributosVenda = icmsVenda + difal + irpjCsll + das;

      // ---- preço sem CBS/IBS (métodos A e B) e total da nota
      const fatorA = 1 - tributosVenda - margemOperacional - lucroDesejado;
      const precoA = fatorA > 0 ? custo / fatorA : NaN;
      const precoB = p.idxMode === 'add' ? compra * (1 + p.idx) : compra * p.idx;
      const lucroImplicitoB = precoB > 0 ? 1 - tributosVenda - margemOperacional - custo / precoB : NaN;
      const fatorB = precoB > 0 ? custo / precoB : NaN;
      const preco = p.m === 'A' ? precoA : precoB;
      const desconto = (descontoAlternativo ?? p.desc) / 100;
      const precoComDesconto = preco * (1 - desconto);
      const multiplicadorNota = 1 + tPorFora * (1 - icmsVenda);
      const baseCbsIbs = precoComDesconto * (1 - icmsVenda);
      const cbsVenda = cobraPorFora ? (aliqCbs - aliqIbs) * baseCbsIbs : 0;
      const ibsVenda = cobraPorFora ? aliqIbs * baseCbsIbs : 0;
      const lucro = precoComDesconto * (1 - tributosVenda - margemOperacional) - custo;
      const sobra = 1 - tributosVenda - margemOperacional;

      return {
        modelo2027: true, simplesNacional, lucroReal, st, mono: false, faixaSimples, icmsForaDoDas, cenario, das, dasPeloMedio, antecipacao,
        compra, ipi, frete, creditoIcms, creditoPis: 0, creditoCofins: 0, temCreditoPisCofins: false, aliqPis: 0, aliqCofins: 0,
        mvaAjustada: m.ajustada, mvaAplicada: m.aplicada, baseSt, icmsSt, stRetido, stInformado, custo,
        aliqSaida, icmsVenda, aliqIcms, difal, pisVenda: 0, cofinsVenda: 0, irpjCsll, margemOperacional, lucroDesejado, tributosVenda,
        aliqExclusaoSt: 0, icmsStExcluido: 0, economiaTema1125: 0, stExcluidoNaVenda: 0, custoParaPreco: custo,
        fatorA, precoA, precoB, lucroImplicitoB, fatorB, preco, desconto, precoComDesconto, lucro,
        margem: precoComDesconto ? lucro / precoComDesconto : NaN, descontoMaximo: sobra > 0 ? 1 - custo / sobra / preco : NaN,
        indiceEquivalenteA: p.idxMode === 'add' ? precoA / compra - 1 : precoA / compra,
        cobraPorFora, simplesFora, reducao, aliqCbs, aliqIbs, cbsNaBaseIcms: !!naBase, multiplicadorNota,
        cbsVenda, ibsVenda, totalNota: precoComDesconto + cbsVenda + ibsVenda, fornecedorRegular, cbsIbsCompra, creditoCbsIbs,
        valorSemTributosCompra: nfProdutos.sem, aliqCbsIbsForn, cbsIbsFreteCompra, freteSemTributos: nfFrete.sem, icmsProprioCompra,
      };
    }

    return { simples, CENARIOS, cenarioDe, tributoNoDas, aliquotasDosCenarios, precificar, ORIGENS, aliqInterestadualSaida, LIMITE_SIMPLES };
  })();

  if (typeof Hub === 'undefined') return; // carregado fora do hub (conferência das contas)
  Hub.motorPrecificacao = Motor;

  // ================================================================== tela
  const { esc, fmt, comp } = Hub;

  // Alíquota interna de cada UF de destino, com o adicional de fundo de pobreza (referência de 12/2026: confirme a vigente)
  const UF_DESTINO = {
    AC: 19, AL: 20, AM: 20, AP: 18, BA: 20.5, CE: 20, DF: 20, ES: 17, GO: 19, MA: 23, MG: 18, MS: 17, MT: 17,
    PB: 20, PE: 20.5, PI: 22.5, PR: 19.5, RJ: 22, RN: 20, RO: 19.5, RR: 20, RS: 17, SC: 17, SE: 20, SP: 18, TO: 20,
  };

  // Valores de exemplo: empresa comercial do Pará, compra de São Paulo (7%), revenda interna a 19%
  const PADRAO = {
    modelo: '2027', reg: 'P', rbt12: '1.200.000,00', modoDas: 'cenarios', dasMedio: '6', snIbsCbs: 'dentro',
    pc: '100,00', ipi: '0', frete: '0', origem: 's7', icmsEnt: '7', icmsSai: '19', st: 'nao', stModo: 'entrada', stRetido: '0',
    icmsInt: '19', mva: '40', antec: '12', mono: 'nao', irpj: '2,28', redCbs: '0', cbsBaseIcms: 'sim', fornecedor: 'regular',
    cbsForn: '', credSimples: '0', mg: '15', dif: 'nao', uf: 'SP', destR: '18', m: 'A', lucro: '20', idx: '1', idxMode: 'add', desc: '0',
    das1: '', das2: '', das3: '', das4: '',
  };
  // campos que o hub preenche sozinho até o usuário digitar outro valor
  const AUTOMATICOS = ['icmsEnt', 'das1', 'das2', 'das3', 'das4', 'destR', 'antec', 'cbsForn'];
  const CHAVE = 'hub.precificacao';
  const NUMERICOS = ['rbt12', 'dasMedio', 'pc', 'ipi', 'frete', 'icmsEnt', 'icmsSai', 'stRetido', 'icmsInt', 'mva', 'antec', 'irpj',
    'redCbs', 'cbsForn', 'credSimples', 'mg', 'destR', 'lucro', 'idx', 'desc', 'das1', 'das2', 'das3', 'das4'];

  /** Número digitado: "1.250" e "3.600.000" são milhar (sem vírgula); "19,5" e "19.5" são decimais. */
  function numBr(v) {
    const s = String(v ?? '').trim().replace(/\s|R\$|%/g, '');
    return Hub.numero(/^-?\d{1,3}(\.\d{3})+$/.test(s) ? s.replace(/\./g, '') : s);
  }
  const pct = (v, d = 2) => (v === null || v === undefined || !isFinite(v) ? '–'
    : (v * 100).toLocaleString('pt-BR', { minimumFractionDigits: d, maximumFractionDigits: d }) + '%');
  const brl = (v) => (isFinite(v) ? fmt.moeda(Math.abs(v) < 0.005 ? 0 : v) : '–');
  const dec = (v, d = 4) => (isFinite(v) ? v.toLocaleString('pt-BR', { minimumFractionDigits: d, maximumFractionDigits: d }) : '–');
  const txtNum = (v, d = 4) => String(Math.round(v * 10 ** d) / 10 ** d).replace('.', ',');
  /** Número da tela em % para relatório (duas casas). */
  const pctRel = (v) => (isFinite(v) ? Math.round(v * 10000) / 100 : null);

  const sel = (name, opcoes, extra = '') => `<select name="${name}" ${extra}>${opcoes.map(([v, t]) => `<option value="${v}">${esc(t)}</option>`).join('')}</select>`;
  const num = (name, extra = '') => `<input name="${name}" inputmode="decimal" autocomplete="off" ${extra}>`;
  const SIM_NAO = [['nao', 'Não'], ['sim', 'Sim']];

  function lerSalvo() {
    try { return Object.assign({}, PADRAO, JSON.parse(localStorage.getItem(CHAVE) || '{}')); } catch { return Object.assign({}, PADRAO); }
  }

  Hub.registrar({
    rota: 'precificacao',
    titulo: 'Precificação – ICMS (Pará)',
    grupo: 'Planejamento tributário',
    ordem: 1,
    etiquetas: ['Pará', 'Preço de venda', 'Markup', 'Simples', 'Presumido', 'Real'],
    descricao: 'Formação do preço de venda de mercadoria tributada pelo ICMS no Pará: custo com créditos, ICMS-ST, preço pelo lucro desejado ou por índice, DRE do produto e comparativo 2026 × 2027.',
    render(el) {
      el.innerHTML = '<div data-tela-prec></div>';
      const raiz = el.firstElementChild; // ouvintes presos à tela, não ao #conteudo (que é o mesmo para todas)
      raiz.innerHTML = comp.cabecalho('Precificação de mercadorias – ICMS no Pará',
        'Calcula o custo, o preço de venda e o resultado de um produto para empresa do Pará no Simples Nacional, Lucro Presumido ou Lucro Real, '
        + 'no modelo atual (PIS/Cofins) ou no de 2027 (CBS/IBS). <strong>Simulação feita pelo hub</strong>, com as premissas informadas: não usa a calculadora oficial.')
        + `<div data-empresa></div>
        <div class="card"><div class="card-cab"><h3>Modelo e regime</h3><div class="acoes">
            <button class="btn btn-peq" type="button" data-pgdas-btn title="Empresa do Simples Nacional: lê a RBT12 e o DAS do extrato e passa o regime para Simples">Importar extrato do PGDAS-D (PDF)</button>
            <input type="file" accept="application/pdf,.pdf" hidden data-pgdas aria-label="Extrato do PGDAS-D em PDF">
            <button class="btn btn-sec btn-peq" type="button" data-restaurar>Restaurar premissas</button></div></div>
          <div class="grade g4">
            ${comp.campo('Modelo de tributação', sel('modelo', [['2026', '2026 – PIS/Cofins'], ['2027', '2027 – CBS/IBS']]))}
            ${comp.campo('Regime da empresa', sel('reg', [['S', 'Simples Nacional'], ['P', 'Lucro Presumido'], ['R', 'Lucro Real']]))}
            ${comp.campo('Como formar o preço', sel('m', [['A', 'Pelo lucro desejado (divisor)'], ['B', 'Por índice sobre a compra']]))}
            ${comp.campo('Desconto concedido (%)', num('desc'), 'Sobre o preço de venda; tributos e margem incidem sobre o valor com desconto.')}
          </div>
        </div>

        <div class="card" data-so="simples"><div class="card-cab"><h3>Simples Nacional – Anexo I (revenda de mercadorias)</h3></div>
          <p class="sutil">Use <strong>Importar extrato do PGDAS-D</strong>, no quadro acima. O extrato (PDF gerado pelo PGDAS-D) traz a RBT12 do mês seguinte ao da apuração e confere o DAS declarado. Nome e CNPJ do arquivo não são guardados.</p>
          <div class="grade g4">
            ${comp.campo('Receita bruta dos 12 meses anteriores – RBT12 (R$)', num('rbt12'))}
            ${comp.campo('Como informar o DAS', sel('modoDas', [['cenarios', 'Pela faixa da RBT12 (por cenário)'], ['medio', 'Percentual médio recolhido']]))}
            ${comp.campo('CBS e IBS em 2027', sel('snIbsCbs', [['dentro', 'Dentro do DAS'], ['fora', 'Fora do DAS (regime regular)']]), 'Opção do art. 41 da LC 214/2025.', '')}
            <div data-so="medio">${comp.campo('Percentual médio do DAS (%)', num('dasMedio'), 'DAS pago ÷ receita bruta; vale para todos os produtos.')}</div>
          </div>
          <div class="memoria" data-faixa></div>
          <div data-extrato></div>
          <div data-so="cenarios">
            <p class="sutil u-mt-8">Alíquota do DAS em cada cenário do produto: o hub preenche pela RBT12; digite outro valor se a apuração do PGDAS-D for diferente.</p>
            <div class="grade g4">
              ${comp.campo('1 · ICMS e PIS/Cofins tributados (%)', num('das1'))}
              ${comp.campo('2 · ICMS tributado, PIS/Cofins monofásico (%)', num('das2'))}
              ${comp.campo('3 · ICMS-ST, PIS/Cofins tributado (%)', num('das3'))}
              ${comp.campo('4 · ICMS-ST e PIS/Cofins monofásico (%)', num('das4'))}
            </div>
          </div>
        </div>

        <div class="grade g2">
          <div class="card"><h3>Produto e nota de compra</h3>
            <div class="grade g2">
              ${comp.campo('Preço de compra (R$)', num('pc'), 'Valor da mercadoria na nota de compra. Em 2027, o total da nota com CBS/IBS.')}
              ${comp.campo('Origem da mercadoria', sel('origem', Object.entries(Motor.ORIGENS).map(([k, o]) => [k, o.rotulo])))}
              ${comp.campo('Alíquota de ICMS na entrada (%)', num('icmsEnt'), 'Pela origem; altere se a nota destacar outra carga.')}
              ${comp.campo('IPI (%)', num('ipi'), 'Entra no custo.')}
              ${comp.campo('Frete na nota (% do preço)', num('frete'))}
              <div data-so="2027">${comp.campo('Fornecedor', sel('fornecedor', [['regular', 'Regime regular'], ['simples', 'Simples Nacional']]))}</div>
              <div data-so="forn-regular">${comp.campo('CBS/IBS destacados pelo fornecedor (%)', num('cbsForn'))}</div>
              <div data-so="forn-simples">${comp.campo('Crédito de CBS/IBS informado pelo fornecedor do Simples (% da compra)', num('credSimples'))}</div>
            </div>
          </div>
          <div class="card"><h3>ICMS no Pará</h3>
            <div class="grade g2">
              ${comp.campo('Alíquota interna do Pará (%)', num('icmsSai'), 'Modal de 19%; confirme a do produto (cesta básica, combustíveis e outros têm carga própria).')}
              ${comp.campo('Produto sujeito a ICMS-ST?', sel('st', SIM_NAO))}
              <div data-so="st">${comp.campo('Como o ICMS-ST chega', sel('stModo', [['entrada', 'Recolhido na entrada (fornecedor não é substituto)'], ['retido', 'Retido na nota pelo fornecedor substituto']]))}</div>
              <div data-so="retido">${comp.campo('ICMS-ST retido na nota de compra (R$)', num('stRetido'), 'Deixe 0 para estimar pela MVA.')}</div>
              <div data-so="st">${comp.campo('Alíquota interna usada na ST (%)', num('icmsInt'))}</div>
              <div data-so="st">${comp.campo('MVA original (%)', num('mva'), 'Do convênio, protocolo ou da legislação do Pará para o produto.')}</div>
              <div data-so="st" class="u-gc-span-2"><div class="memoria" data-mva></div></div>
              <div data-so="antec">${comp.campo('Antecipação do ICMS na entrada interestadual (% da compra)', num('antec'),
                'No Simples, custo sem crédito: diferença entre a alíquota interna e a interestadual. Use 0 se a mercadoria não estiver sujeita.')}</div>
            </div>
          </div>
        </div>

        <div class="grade g2">
          <div class="card"><h3 data-tit-federais>Tributos federais</h3>
            <div class="grade g2">
              <div data-so="2026">${comp.campo('PIS/Cofins monofásico?', sel('mono', SIM_NAO), 'Revenda de produto com PIS/Cofins concentrado no fabricante ou importador.')}</div>
              <div data-so="2026" class="u-gc-span-2"><div class="memoria" data-pis></div></div>
              <div data-so="2027">${comp.campo('CBS + IBS de teste (%)', num('aliqCbs', 'readonly title="Definida pelo seletor CBS no topo da página"'),
                'CBS do seletor CBS do topo + IBS de teste de 0,1% (compensado na CBS).')}</div>
              <div data-so="2027">${comp.campo('Redução de alíquota do produto', sel('redCbs', [['0', 'Nenhuma'], ['60', '60% (LC 214/2025)'], ['100', '100% (alíquota zero)']]))}</div>
              <div data-so="2027">${comp.campo('CBS/IBS na base do ICMS da venda?', sel('cbsBaseIcms', [['sim', 'Sim – entendimento dos fiscos estaduais'], ['nao', 'Não – somente com decisão judicial']]),
                'SP e PR já orientaram incluir a partir de 2027; o Pará ainda não publicou orientação própria. Use "Não" só com decisão judicial da empresa.')}</div>
              <div data-so="lucro">${comp.campo('IRPJ e CSLL (% sobre a receita)', num('irpj'),
                'Presumido no comércio: IRPJ 1,2% + CSLL 1,08% = 2,28%, sem o adicional. No Real, informe a carga efetiva.')}</div>
            </div>
          </div>
          <div class="card"><h3>Operação</h3>
            <div class="grade g2">
              ${comp.campo('Margem operacional e outros (%)', num('mg'), 'Despesas fixas, comissão, frete de venda etc.')}
              ${comp.campo('Venda a não contribuinte de outra UF?', sel('dif', SIM_NAO))}
              <div data-so="dif">${comp.campo('UF de destino', sel('uf', Object.entries(UF_DESTINO).map(([u, a]) => [u, `${u} – ${String(a).replace('.', ',')}%`])))}</div>
              <div data-so="dif">${comp.campo('Alíquota interna do destino, com fundo de pobreza (%)', num('destR'), 'Referência; confirme a vigente.')}</div>
              <div data-so="metodo-a">${comp.campo('Lucro desejado (% do preço)', num('lucro'))}</div>
              <div data-so="metodo-b">${comp.campo('Índice sobre o preço de compra', num('idx'))}</div>
              <div data-so="metodo-b">${comp.campo('Como aplicar o índice', sel('idxMode', [['add', 'Acréscimo: compra × (1 + índice)'], ['mult', 'Multiplicador: compra × índice']]))}</div>
            </div>
          </div>
        </div>
        <div data-res></div>`;

      const res = el.querySelector('[data-res]');
      const campo = (n) => el.querySelector(`[name="${n}"]`);
      let premissas = null;
      let ultimo = null;
      let extrato = null; // extrato do PGDAS-D lido nesta tela (só na memória)

      // ---- preencher e ler
      function preencher(d) {
        Object.entries(d).forEach(([k, v]) => { const c = campo(k); if (c) c.value = v; });
        AUTOMATICOS.forEach((k) => { const c = campo(k); if (c) delete c.dataset.manual; });
        // valor salvo diferente do automático conta como digitado
        if (d.manuais) d.manuais.forEach((k) => { const c = campo(k); if (c) c.dataset.manual = '1'; });
      }
      function gravar() {
        const d = {};
        Object.keys(PADRAO).forEach((k) => { const c = campo(k); if (c) d[k] = c.value; });
        d.manuais = AUTOMATICOS.filter((k) => campo(k) && campo(k).dataset.manual);
        try { localStorage.setItem(CHAVE, JSON.stringify(d)); } catch { /* sem armazenamento */ }
      }
      const valor = (k) => numBr(campo(k).value) || 0;
      const definirAuto = (k, v) => { const c = campo(k); if (c && !c.dataset.manual) c.value = txtNum(v); };

      // CBS do seletor do topo (única fonte); em 2027 o IBS de teste (0,1%) é compensado e a carga por fora é CBS + 0,1
      const aliqCbs2027 = () => Hub.cenarioCbs.aliquotaNominal('2027-01-01') + 0.1;

      function ler() {
        const reg = campo('reg').value;
        const origem = campo('origem').value;
        definirAuto('icmsEnt', Motor.ORIGENS[origem].aliq);
        const das = Motor.aliquotasDosCenarios(valor('rbt12'));
        ['das1', 'das2', 'das3', 'das4'].forEach((k) => definirAuto(k, das[k]));
        definirAuto('destR', UF_DESTINO[campo('uf').value] || 0);
        const interestadual = origem !== 'int';
        definirAuto('antec', interestadual && campo('st').value !== 'sim' ? Math.max(0, valor('icmsSai') - valor('icmsEnt')) : 0);
        const cbs = aliqCbs2027();
        campo('aliqCbs').value = txtNum(cbs, 2);
        definirAuto('cbsForn', cbs);
        const p = {};
        NUMERICOS.forEach((k) => { p[k] = valor(k); });
        Object.assign(p, {
          modelo: campo('modelo').value, reg, modoDas: campo('modoDas').value, snIbsCbs: campo('snIbsCbs').value, origem,
          st: campo('st').value === 'sim', stModo: campo('stModo').value, mono: campo('mono').value === 'sim',
          cbsBaseIcms: campo('cbsBaseIcms').value === 'sim', fornecedor: campo('fornecedor').value, dif: campo('dif').value === 'sim',
          m: campo('m').value, idxMode: campo('idxMode').value, aliqCbs: cbs, aliqIbs: 0.1,
        });
        // ICMS-ST: na compra interna a alíquota da ST acompanha a interna do Pará
        if (!p.icmsInt) p.icmsInt = p.icmsSai;
        return p;
      }

      function mostrarConforme(p) {
        const condicoes = {
          simples: p.reg === 'S', medio: p.modoDas === 'medio', cenarios: p.modoDas !== 'medio',
          2026: p.modelo === '2026', 2027: p.modelo === '2027',
          'forn-regular': p.modelo === '2027' && p.fornecedor === 'regular', 'forn-simples': p.modelo === '2027' && p.fornecedor === 'simples',
          st: p.st, retido: p.st && p.stModo === 'retido', antec: p.reg === 'S' && !p.st, lucro: p.reg !== 'S',
          dif: p.dif, 'metodo-a': p.m === 'A', 'metodo-b': p.m === 'B',
        };
        el.querySelectorAll('[data-so]').forEach((x) => { x.hidden = !condicoes[x.dataset.so]; });
        campo('snIbsCbs').closest('.campo').hidden = p.modelo !== '2027';
        el.querySelector('[data-tit-federais]').textContent = p.modelo === '2027' ? 'CBS/IBS e IRPJ/CSLL' : 'PIS/Cofins e IRPJ/CSLL';
      }

      function quadrosDePremissas(p, r) {
        const x = r.faixaSimples;
        el.querySelector('[data-faixa]').innerHTML = x.acimaDoLimite
          ? '<strong>RBT12 acima do limite de R$ 4,8 milhões:</strong> a empresa está sujeita à exclusão do Simples. A 6ª faixa é usada só como referência.'
          : `<strong>${x.faixa}ª faixa</strong> (${brl(x.inicio + (x.inicio ? 0.01 : 0))} a ${brl(x.limite)}) · alíquota nominal ${pct(x.nominal)} · `
            + `parcela a deduzir ${brl(x.deducao)} · <strong>alíquota efetiva ${pct(x.efetiva, 4)}</strong>`
            + (x.icmsForaDoDas ? ' · acima do sublimite de R$ 3,6 milhões: o ICMS sai do DAS e é apurado pelo regime normal' : '');
        el.querySelector('[data-mva]').innerHTML = r.st
          ? `MVA aplicada: <strong>${pct(r.mvaAplicada)}</strong>${r.mvaAjustada
            ? ` (ajustada: [(1 + ${txtNum(p.mva, 2)}%) × (1 − ${txtNum(p.icmsEnt, 2)}%) ÷ (1 − ${txtNum(p.icmsInt, 2)}%)] − 1)` : ' (original: compra interna)'}`
          : '';
        el.querySelector('[data-pis]').innerHTML = p.reg === 'S' ? 'No Simples, PIS e Cofins estão dentro do DAS.'
          : p.reg === 'R' ? 'Lucro Real: PIS 1,65% e Cofins 7,6% não cumulativos, com crédito na compra.'
            : 'Lucro Presumido: PIS 0,65% e Cofins 3% cumulativos, sem crédito na compra.';
        quadroExtrato(p);
      }

      // ---- extrato do PGDAS-D
      const mesTexto = (d) => String(d.getMonth() + 1).padStart(2, '0') + '/' + d.getFullYear();
      const nomeAtividade = (a) => (a.revenda
        ? 'Revenda – ' + (/Com substitui/i.test(a.descricao) ? 'com ST/monofásico' : 'sem ST/monofásico')
          + (/exterior/i.test(a.descricao) && !/exceto para o exterior/i.test(a.descricao) ? ' (exterior)' : '')
        : a.descricao.length > 70 ? a.descricao.slice(0, 70) + '…' : a.descricao);
      const iguais = (a, b) => a != null && b != null && Math.abs(a - b) < 0.005;

      /** Origem da RBT12, memória de cálculo da projeção e conferência do DAS declarado com o recalculado. */
      function quadroExtrato(p) {
        const caixa = el.querySelector('[data-extrato]');
        if (!extrato) { caixa.innerHTML = ''; return; }
        const x = extrato;
        const usada = iguais(p.rbt12, x.rbt12Proximo) ? 'proximo' : iguais(p.rbt12, x.rbt12) ? 'extrato' : 'digitada';
        const hoje = new Date();
        const atual = mesTexto(hoje);
        const anterior = mesTexto(new Date(hoje.getFullYear(), hoje.getMonth() - 1, 1));
        const avisos = [...(x.avisos || [])];
        if (x.confereEmpresa === false) avisos.unshift('O extrato é de outra empresa: o CNPJ dele não é o da empresa escolhida acima.');
        if (x.paProximo && x.paProximo !== atual) avisos.push(`A RBT12 projetada é a de ${x.paProximo}; o mês atual é ${atual}. Para o preço deste mês, carregue o extrato de ${anterior}.`);
        if (usada === 'digitada') avisos.push('A RBT12 informada acima foi alterada e não é mais a do extrato.');
        const origem = usada === 'proximo'
          ? `RBT12 de <strong>${esc(x.paProximo)}</strong> projetada pelo extrato do PGDAS-D de ${esc(x.pa)}: os 11 meses anteriores do histórico somados à receita do PA.`
          : `RBT12 do extrato do PGDAS-D de <strong>${esc(x.pa)}</strong>.`;
        let memoria = '';
        if (x.rbt12Proximo != null) {
          const provaOk = x.prova != null && iguais(x.prova, x.rbt12Proximo);
          memoria = `<h4 class="u-mt-8">RBT12 de ${esc(x.paProximo)}</h4>` + tabela('<th>Memória de cálculo</th><th class="num">R$</th>',
            `<tr class="sub"><td>Receita bruta de ${esc(x.inicioJanela)} a ${esc(mesAnterior(x.pa))} (11 meses do histórico)</td><td class="num">${brl(x.somaOnzeMeses)}</td></tr>`
            + `<tr class="sub"><td>(+) Receita bruta do PA ${esc(x.pa)}</td><td class="num">${brl(x.rpa)}</td></tr>`
            + `<tr class="tot"><td>= RBT12 de ${esc(x.paProximo)}</td><td class="num">${brl(x.rbt12Proximo)}</td></tr>`
            + (x.prova != null ? `<tr><td>Prova: RBT12 do PA ${esc(x.pa)} ${brl(x.rbt12)} − receita de ${esc(x.mesQueSai)} ${brl(x.valorQueSai)} + receita do PA ${brl(x.rpa)}`
              + ` <span class="etq ${provaOk ? 'etq-verde' : 'etq-vermelho'}">${provaOk ? 'confere' : 'diverge'}</span></td><td class="num">${brl(x.prova)}</td></tr>` : ''));
        }
        // conferência: alíquota efetiva pela RBT12 que valeu no PA do extrato, sem as parcelas de ICMS (ST) e PIS/Cofins (monofásico)
        const f = Motor.simples(x.rbt12);
        const rep = f.reparticao;
        const linhas = (x.atividades || []).map((a) => {
          const parcelas = a.parcelas.length > 1 || a.parcelas.some((q) => q.substituicaoIcms || q.monofasico)
            ? '<br><small class="sutil">' + a.parcelas.map((q) => brl(q.valor) + (q.substituicaoIcms || q.monofasico
              ? ' (' + [q.substituicaoIcms ? 'ICMS-ST' : '', q.monofasico ? 'monofásico' : ''].filter(Boolean).join(' + ') + ')' : '')).join(' · ') + '</small>' : '';
          if (!a.revenda) {
            return `<tr><td>${esc(nomeAtividade(a))}${parcelas}</td><td class="num">${brl(a.receita)}</td><td class="num">${brl(a.total)}</td><td class="num">–</td>`
              + '<td><span class="etq etq-amarelo">outro anexo</span></td></tr>';
          }
          const recalculado = a.parcelas.reduce((s, q) => s + q.valor * f.efetiva
            * (1 - (q.monofasico ? rep.pis + rep.cof : 0) - (q.substituicaoIcms ? rep.icms : 0)), 0);
          const ok = a.total != null && Math.abs(recalculado - a.total) <= Math.max(1, a.total * 0.001);
          return `<tr><td>${esc(nomeAtividade(a))}${parcelas}</td><td class="num">${brl(a.receita)}</td><td class="num">${brl(a.total)}</td>`
            + `<td class="num">${brl(recalculado)}</td><td><span class="etq ${ok ? 'etq-verde' : 'etq-vermelho'}">${ok ? 'confere' : 'diverge'}</span></td></tr>`;
        }).join('');
        const conferencia = linhas ? `<h4 class="u-mt-8">Conferência do DAS · PA ${esc(x.pa)}</h4>`
          + tabela('<th>Atividade</th><th class="num">Receita</th><th class="num">DAS declarado</th><th class="num">Recalculado</th><th></th>', linhas)
          + `<p class="sutil">Recalculado pelo Anexo I com a RBT12 que valeu no PA ${esc(x.pa)} (${brl(x.rbt12)}, ${f.faixa}ª faixa, efetiva ${pct(f.efetiva, 4)}).`
          + ' Atividades de outros anexos (serviços, indústria, locação) não entram na precificação de mercadorias.</p>' : '';
        caixa.innerHTML = `<div class="info-caixa u-mt-8"><div class="card-cab"><strong>Extrato do PGDAS-D · PA ${esc(x.pa)}${x.uf ? ' · ' + esc(x.uf) : ''}</strong>`
          + '<div class="acoes"><button class="btn btn-sec btn-peq" type="button" data-sem-extrato>Deixar de usar o extrato</button></div></div>'
          + avisos.map((a) => `<div class="aviso">${esc(a)}</div>`).join('')
          + `<p>${origem}${x.fatorR && !/n[aã]o se aplica/i.test(x.fatorR) ? ` Fator r: ${esc(x.fatorR)}.` : ''}</p>`
          + memoria + conferencia + '</div>';
        caixa.querySelector('[data-sem-extrato]').onclick = () => { extrato = null; recalcular(true); };
      }
      function mesAnterior(mmaaaa) {
        const [m, a] = mmaaaa.split('/').map(Number);
        return m === 1 ? `12/${a - 1}` : `${String(m - 1).padStart(2, '0')}/${a}`;
      }

      async function carregarExtrato(arquivo) {
        if (!arquivo) return;
        if (arquivo.size > 5 * 1024 * 1024) { Hub.toast('O arquivo tem mais de 5 MB: não parece um extrato do PGDAS-D.', 'erro'); return; }
        const dados = new FormData();
        dados.append('arquivo', arquivo);
        const e = emp.empresa();
        if (e && e.cnpj) dados.append('cnpj', e.cnpj);
        const botao = el.querySelector('[data-pgdas-btn]');
        botao.disabled = true;
        botao.textContent = 'Lendo o extrato…';
        const r = await Hub.api.post('/hub/pgdas/extrato', dados);
        botao.disabled = false;
        botao.textContent = 'Importar extrato do PGDAS-D (PDF)';
        if (!res.isConnected) return;
        if (!r.ok) { Hub.modal(Hub.problema(r, 'Extrato não lido')); return; }
        extrato = r.data;
        const rbt = extrato.rbt12Proximo ?? extrato.rbt12;
        campo('reg').value = 'S';
        campo('modoDas').value = 'cenarios';
        campo('rbt12').value = rbt.toLocaleString('pt-BR', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
        ['das1', 'das2', 'das3', 'das4'].forEach((k) => delete campo(k).dataset.manual);
        recalcular(true);
        Hub.toast(extrato.rbt12Proximo != null
          ? `Extrato de ${extrato.pa} lido: RBT12 de ${extrato.paProximo} = ${brl(rbt)}.`
          : `Extrato de ${extrato.pa} lido: RBT12 ${brl(rbt)} (histórico incompleto para projetar o mês seguinte).`);
      }

      // ---- resultados
      const linha = (rot, v, cls = '', extra = '') => `<tr class="${cls}"><td>${rot}</td>${extra}<td class="num${v < -0.004 ? ' neg' : ''}">${brl(v)}</td></tr>`;
      const tabela = (cab, corpo) => `<div class="tabela-wrap u-maxh-none"><table class="tab tab-prec"><thead><tr>${cab}</tr></thead><tbody>${corpo}</tbody></table></div>`;

      function custoLinhas(r) {
        const l = [['Preço de compra', r.compra, '']];
        l.push(['(−) Crédito de ICMS', -r.creditoIcms, 'sub']);
        if (r.modelo2027) l.push(['(−) Crédito de CBS/IBS', -r.creditoCbsIbs, 'sub']);
        else { l.push(['(−) Crédito de PIS', -r.creditoPis, 'sub']); l.push(['(−) Crédito de Cofins', -r.creditoCofins, 'sub']); }
        l.push(['(+) IPI', r.ipi, 'sub'], ['(+) Frete na nota', r.frete, 'sub']);
        if (r.st) l.push([r.stRetido ? '(+) ICMS-ST retido pelo fornecedor' : '(+) ICMS-ST recolhido na entrada (guia própria)', r.icmsSt, 'sub']);
        if (r.antecipacao) l.push(['(+) Antecipação do ICMS na entrada', r.antecipacao, 'sub']);
        l.push(['= Custo do produto', r.custo, 'tot']);
        return l;
      }

      function fatorLinhas(r) {
        const l = [];
        if (r.simplesNacional) l.push([`DAS – cenário ${r.cenario.n}${r.dasPeloMedio ? ' (percentual médio)' : ''}`, r.das]);
        if (r.icmsVenda) l.push([r.modelo2027 && r.cbsNaBaseIcms && r.cobraPorFora ? `ICMS ${pct(r.aliqIcms, 1)} com CBS/IBS na base` : 'ICMS', r.icmsVenda]);
        if (r.difal) l.push(['Diferencial de alíquota (DIFAL) ao destino', r.difal]);
        if (r.pisVenda) l.push(['PIS', r.pisVenda]);
        if (r.cofinsVenda) l.push(['Cofins', r.cofinsVenda]);
        if (r.irpjCsll) l.push(['IRPJ e CSLL', r.irpjCsll]);
        l.push(['Margem operacional e outros', r.margemOperacional], ['Lucro desejado', r.lucroDesejado]);
        return l;
      }

      function deducoesDre(r) {
        if (r.simplesNacional) return [[`DAS – cenário ${r.cenario.n}`, r.das]].concat(r.icmsVenda ? [['ICMS (fora do DAS, sublimite)', r.icmsVenda]] : []);
        const l = [['ICMS', r.icmsVenda], ['DIFAL', r.difal], ['IRPJ e CSLL', r.irpjCsll]];
        if (!r.modelo2027) l.push(['PIS', r.pisVenda], ['Cofins', r.cofinsVenda]);
        return l.filter(([, v]) => v);
      }

      function desenhar(p, r) {
        const M27 = !!r.modelo2027;
        const comNota = M27 && r.cobraPorFora;
        const avisos = [];
        if (!(r.fatorA > 0)) avisos.push('Tributos, margem operacional e lucro desejado somam 100% ou mais do preço: o método pelo lucro desejado não tem solução. Reduza a margem ou o lucro.');
        if (r.simplesNacional && r.faixaSimples.acimaDoLimite) avisos.push('RBT12 acima de R$ 4,8 milhões: limite do Simples Nacional ultrapassado.');
        if (r.simplesNacional && p.dif) avisos.push('Optante do Simples na venda a não contribuinte de outra UF: o DIFAL não foi incluído (a cobrança do remetente do Simples está suspensa pelo STF, ADI 5.464).');
        if (M27 && !Hub.cenarioCbs.ativo()) avisos.push(`CBS de 2027 pela alíquota "Oficial" configurada no hub (${fmt.pct(Hub.cenarioCbs.aliquotaNominal('2027-01-01'))}). Para usar o cenário, escolha-o no seletor CBS do topo.`);
        if (!(p.pc > 0)) { res.innerHTML = '<div class="aviso">Informe o preço de compra.</div>'; ultimo = null; return; }

        const kpis = `<div class="kpis">
          <div class="kpi destaque"><small>${comNota ? 'Preço sem CBS/IBS' : 'Preço de venda'} · ${p.m === 'A' ? 'pelo lucro desejado' : 'pelo índice'}</small><strong>${brl(r.preco)}</strong></div>
          ${comNota ? `<div class="kpi"><small>Total da nota, com CBS/IBS</small><strong>${brl(r.preco * r.multiplicadorNota)}</strong></div>` : ''}
          ${r.desconto ? `<div class="kpi"><small>Com ${pct(r.desconto, 1)} de desconto</small><strong>${brl(r.precoComDesconto)}</strong></div>` : ''}
          <div class="kpi"><small>Lucro por unidade · margem ${pct(r.margem, 1)}</small><strong class="${r.lucro < 0 ? 'neg' : ''}">${brl(r.lucro)}</strong></div>
          <div class="kpi"><small>Desconto máximo (lucro zero)</small><strong>${pct(r.descontoMaximo)}</strong></div>
          ${r.desconto && p.m === 'A' && r.desconto < 1 ? `<div class="kpi"><small>Preço de tabela para manter o lucro após o desconto</small><strong>${brl(r.precoA / (1 - r.desconto))}</strong></div>` : ''}
        </div>`;

        // composição do custo
        const custoHtml = tabela('<th>Item</th><th class="num">R$</th><th class="num">% da compra</th>',
          custoLinhas(r).map(([rot, v, cls]) => `<tr class="${cls}"><td>${rot}</td><td class="num${v < -0.004 ? ' neg' : ''}">${brl(v)}</td><td class="num">${pct(r.compra ? v / r.compra : 0)}</td></tr>`).join(''));

        // composição do fator (método A)
        const fl = fatorLinhas(r);
        const fatorHtml = tabela('<th>Componente</th><th class="num">% do preço</th><th class="num">R$</th>',
          fl.map(([rot, v]) => `<tr class="sub"><td>${rot}</td><td class="num">${pct(v)}</td><td class="num">${brl(v * r.precoA)}</td></tr>`).join('')
          + `<tr class="tot"><td>Total</td><td class="num">${pct(1 - r.fatorA)}</td><td class="num">${brl((1 - r.fatorA) * r.precoA)}</td></tr>`
          + `<tr><td>Fator (1 − total) · custo de ${brl(r.custoParaPreco)}</td><td class="num">${dec(r.fatorA)}</td><td></td></tr>`
          + (r.economiaTema1125 > 0 ? `<tr class="sub"><td colspan="3">Custo já líquido da economia de PIS/Cofins sobre o ICMS-ST (STJ, Tema 1125): ${brl(r.economiaTema1125)}</td></tr>` : '')
          + `<tr class="tot"><td>${comNota ? 'Preço sem CBS/IBS' : 'Preço de venda'} = custo ÷ fator</td><td class="num">${dec(1 / r.fatorA)}×</td><td class="num">${brl(r.precoA)}</td></tr>`
          + (comNota ? `<tr class="sub"><td>(+) CBS/IBS por fora (${pct(r.aliqCbs, 2)} sobre o preço sem ICMS)</td><td></td><td class="num">${brl(r.aliqCbs * r.precoA * (1 - r.icmsVenda))}</td></tr>`
            + `<tr class="tot"><td>= Total da nota</td><td></td><td class="num">${brl(r.precoA * r.multiplicadorNota)}</td></tr>` : ''));

        // métodos A × B
        const custoBase = r.custoParaPreco;
        const metodosHtml = tabela('<th></th><th class="num">Pelo lucro desejado</th><th class="num">Por índice sobre a compra</th>',
          `<tr><td>Preço de venda${comNota ? ' (sem CBS/IBS)' : ''}</td><td class="num">${brl(r.precoA)}</td><td class="num">${brl(r.precoB)}</td></tr>`
          + `<tr><td>Fator (custo ÷ preço)</td><td class="num">${dec(r.fatorA)}</td><td class="num">${dec(r.fatorB)}</td></tr>`
          + `<tr><td>Multiplicador sobre o custo</td><td class="num">${dec(1 / r.fatorA)}×</td><td class="num">${dec(r.precoB / custoBase)}×</td></tr>`
          + `<tr><td>Índice sobre a compra (${p.idxMode === 'add' ? 'acréscimo' : 'multiplicador'})</td><td class="num">${dec(r.indiceEquivalenteA)}</td><td class="num">${dec(p.idx)}</td></tr>`
          + `<tr class="tot"><td>Lucro sobre o preço, sem desconto</td><td class="num">${pct(r.lucroDesejado)}</td><td class="num${r.lucroImplicitoB < 0 ? ' neg' : ''}">${pct(r.lucroImplicitoB)}</td></tr>`)
          + `<div class="acoes u-mt-8"><button class="btn btn-sec btn-peq" type="button" data-levar-lucro>Usar o lucro do índice no preço pelo lucro desejado</button></div>`;

        // notas fiscais (quadro "Cálculo do imposto")
        const aliqEnt = p.icmsEnt / 100;
        const baseIcmsCompra = aliqEnt > 0 ? r.icmsProprioCompra / aliqEnt : r.compra + r.frete;
        const totalCompra = r.compra + r.ipi + r.frete + (r.stRetido ? r.icmsSt : 0);
        const nfCompra = [
          ['Base de cálculo do ICMS', baseIcmsCompra], [`ICMS (${pct(aliqEnt, 2)})`, r.icmsProprioCompra],
          ...(r.st ? [['Base do ICMS-ST', r.baseSt], [r.stRetido ? 'ICMS-ST retido na nota' : 'ICMS-ST a recolher na entrada (fora da nota)', r.icmsSt]] : []),
          ...(M27 && r.fornecedorRegular ? [['Base da CBS/IBS', r.valorSemTributosCompra + r.freteSemTributos], [`CBS/IBS (${pct(r.aliqCbsIbsForn, 2)})`, r.cbsIbsCompra + r.cbsIbsFreteCompra]] : []),
          ['Valor dos produtos', r.compra], ['IPI', r.ipi], ['Frete', r.frete], ['Total da nota', totalCompra],
        ];
        const R = r.precoComDesconto;
        const icmsV = R * r.icmsVenda;
        const nfVenda = [['Valor dos produtos', r.preco], ['Desconto', -r.preco * r.desconto]];
        if (r.simplesNacional && !r.icmsVenda) nfVenda.push(['ICMS', 'no DAS']);
        else if (r.icmsVenda) nfVenda.push(['Base de cálculo do ICMS', r.aliqIcms ? icmsV / r.aliqIcms : R], [`ICMS (${pct(r.aliqIcms, 2)})`, icmsV]);
        if (r.st) nfVenda.push(['ICMS', 'já recolhido por substituição tributária']);
        if (r.difal) nfVenda.push([`DIFAL ao destino (${pct(r.difal, 2)})`, R * r.difal]);
        if (!M27 && (r.pisVenda || r.cofinsVenda)) {
          const basePc = R - icmsV - (r.aliqExclusaoSt ? r.stExcluidoNaVenda : 0);
          nfVenda.push(['Base do PIS/Cofins (sem o ICMS – Tema 69)', basePc], ['PIS e Cofins (já no preço)', basePc * (p.reg === 'R' ? 0.0925 : 0.0365)]);
        }
        if (M27 && r.cobraPorFora) nfVenda.push(['Base da CBS/IBS (sem o ICMS)', R * (1 - r.icmsVenda)], ['CBS', r.cbsVenda], ['IBS', r.ibsVenda]);
        nfVenda.push(['Total da nota', r.totalNota]);
        const nfHtml = (l) => tabela('<th>Campo</th><th class="num">Valor</th>',
          l.map(([rot, v], i) => `<tr class="${i === l.length - 1 ? 'tot' : ''}"><td>${rot}</td><td class="num">${typeof v === 'string' ? esc(v) : brl(v)}</td></tr>`).join(''));

        // DRE
        const ded = deducoesDre(r);
        const exclusaoSt = r.aliqExclusaoSt * r.stExcluidoNaVenda;
        const totalDed = R * r.tributosVenda - exclusaoSt;
        const lucroBruto = R - totalDed - r.custo;
        const lDre = (rot, v, cls = '', aliq) => `<tr class="${cls}"><td>${rot}</td><td class="num">${aliq !== undefined ? pct(aliq) : ''}</td>`
          + `<td class="num${v < -0.004 ? ' neg' : ''}">${brl(v)}</td><td class="num">${R ? pct(v / R, 1) : ''}</td></tr>`;
        const ehPc = (rot) => rot === 'PIS' || rot === 'Cofins';
        const dreHtml = tabela('<th>Conta</th><th class="num">Alíquota</th><th class="num">R$</th><th class="num">% da receita</th>',
          lDre('Receita bruta', r.preco) + (r.desconto ? lDre('(−) Desconto', -r.preco * r.desconto, 'sub', r.desconto) : '')
          + lDre('= Receita após desconto', R, 'tot')
          + (comNota ? `<tr class="sub"><td colspan="2">CBS/IBS destacados por fora (não compõem a receita)</td><td class="num">${brl(r.cbsVenda + r.ibsVenda)}</td><td></td></tr>` : '')
          + lDre('(−) Deduções', -totalDed)
          + ded.map(([rot, v]) => lDre(rot + (ehPc(rot) && exclusaoSt > 0 ? ' (base sem o ICMS-ST)' : ''), -(ehPc(rot) && exclusaoSt > 0 ? R - r.stExcluidoNaVenda : R) * v, 'sub', v)).join('')
          + lDre('(−) Custo da mercadoria vendida', -r.custo) + lDre('= Lucro bruto', lucroBruto, 'tot')
          + lDre('(−) Margem operacional e outros', -R * r.margemOperacional, '', r.margemOperacional)
          + `<tr class="tot"><td>= Lucro</td><td></td><td class="num${r.lucro < 0 ? ' neg' : ''}">${brl(r.lucro)}</td><td class="num">`
          + `<span class="etq ${r.lucro < 0 ? 'etq-vermelho' : r.margem < r.lucroDesejado - 1e-9 ? 'etq-amarelo' : 'etq-verde'}">${pct(r.margem, 1)}</span></td></tr>`);

        // sensibilidade ao desconto
        const faixas = [0, 5, 10, 15, 20, 25, 30, 35, 40, 45, 50];
        if (!faixas.includes(p.desc)) faixas.push(p.desc);
        faixas.sort((a, b) => a - b);
        const sensHtml = tabela('<th class="num">Desconto</th><th class="num">Preço final</th><th class="num">Lucro</th><th class="num">Margem</th>',
          faixas.map((d) => {
            const x = Motor.precificar(p, d);
            return `<tr class="${d === p.desc ? 'atual' : ''}"><td class="num">${pct(d / 100, 1)}</td><td class="num">${brl(x.precoComDesconto)}</td>`
              + `<td class="num${x.lucro < 0 ? ' neg' : ''}">${brl(x.lucro)}</td><td class="num${x.lucro < 0 ? ' neg' : ''}">${pct(x.margem, 1)}</td></tr>`;
          }).join(''));

        // Simples: repartição do DAS e os 4 cenários
        let simplesHtml = '';
        if (r.simplesNacional) {
          const x = r.faixaSimples;
          const TRIB = [['irpj', 'IRPJ'], ['csll', 'CSLL'], ['cof', M27 ? 'CBS (antes Cofins)' : 'Cofins'], ['pis', M27 ? 'CBS (antes PIS/Pasep)' : 'PIS/Pasep'], ['cpp', 'CPP'], ['icms', 'ICMS']];
          const soma = TRIB.reduce((a, [k]) => a + (Motor.tributoNoDas(k, r.cenario) ? x.efetiva * x.reparticao[k] : 0), 0);
          const repHtml = tabela('<th>Tributo</th><th class="num">Repartição</th><th class="num">% da receita</th><th class="num">Neste produto</th>',
            TRIB.map(([k, rot]) => `<tr class="sub"><td>${rot}</td><td class="num">${pct(x.reparticao[k])}</td><td class="num">${pct(x.efetiva * x.reparticao[k], 4)}</td>`
              + `<td class="num">${Motor.tributoNoDas(k, r.cenario) && x.reparticao[k] ? pct(x.efetiva * x.reparticao[k], 4) : '<span class="etq etq-verde">fora</span>'}</td></tr>`).join('')
            + `<tr class="tot"><td>Total</td><td class="num">100,00%</td><td class="num">${pct(x.efetiva, 4)}</td><td class="num">${pct(soma, 4)}</td></tr>`);
          const cenHtml = tabela('<th>Cenário</th><th class="num">DAS</th><th class="num">Custo</th><th class="num">Preço</th><th class="num">Lucro com desconto</th><th></th>',
            Motor.CENARIOS.map((c) => {
              const variacao = M27 ? { st: !!c.st, snIbsCbs: c.mono ? 'fora' : 'dentro' } : { st: !!c.st, mono: !!c.mono };
              const mm = Motor.precificar(Object.assign({}, p, variacao, { m: 'A' }));
              const atual = c === r.cenario;
              return `<tr class="${atual ? 'atual' : ''}"><td><strong>${c.n}</strong> · ${M27 ? c.rotulo2027 : c.rotulo}</td><td class="num">${pct(mm.das, 4)}</td>`
                + `<td class="num">${brl(mm.custo)}</td><td class="num">${brl(mm.precoA)}</td><td class="num${mm.lucro < 0 ? ' neg' : ''}">${brl(mm.lucro)} · ${pct(mm.margem, 1)}</td>`
                + `<td>${atual ? '<span class="etq etq-azul">em uso</span>' : `<button class="btn btn-sec btn-peq" type="button" data-cenario="${c.n}">Usar</button>`}</td></tr>`;
            }).join(''));
          simplesHtml = `<div class="card"><h3>Simples Nacional – repartição do DAS</h3>
              <p class="sutil">Anexo I · ${x.faixa}ª faixa · alíquota efetiva ${pct(x.efetiva, 4)}. No produto com ICMS-ST sai a parcela do ICMS; no monofásico (ou, em 2027, com CBS fora do DAS) saem as de PIS e Cofins.</p>
              ${repHtml}
              <p class="sutil u-mt-8">Alíquota em uso no preço: <strong>${pct(r.das, 4)}</strong>${r.dasPeloMedio ? ' (percentual médio informado)' : ''}.</p></div>
            <div class="card"><h3>Preço nos 4 cenários do Simples</h3>
              <p class="sutil">Mesmo produto, margem e lucro desejado; muda só a alíquota do DAS e, com ICMS-ST, o custo da substituição.</p>${cenHtml}</div>`;
        }

        // comparativo 2026 × 2027
        let cmpHtml = '';
        let cmpLinhas = [];
        if (M27) {
          const r26 = Motor.precificar(Object.assign({}, p, { modelo: '2026' }));
          cmpLinhas = [
            ['Custo do produto', r26.custo, r.custo, 'moeda'],
            ['Preço sem tributos por fora', r26.preco, r.preco, 'moeda'],
            ['Total da nota (preço cheio)', r26.preco, r.preco * r.multiplicadorNota, 'moeda'],
            [`Total da nota com ${pct(r26.desconto, 1)} de desconto`, r26.precoComDesconto, r.totalNota, 'moeda'],
            ['CBS/IBS destacados na nota', 0, r.cbsVenda + r.ibsVenda, 'moeda'],
            ['Lucro com desconto', r26.lucro, r.lucro, 'moeda'],
            ['Margem com desconto', r26.margem, r.margem, 'pct'],
          ];
          cmpHtml = `<div class="card"><h3>Comparativo 2026 × 2027</h3>
            <p class="sutil">Mesmo produto e mesmas premissas. Em 2027 o PIS/Cofins sai do preço e a CBS/IBS é cobrada por fora, com crédito na compra.</p>
            ${tabela('<th>Item</th><th class="num">2026 – PIS/Cofins</th><th class="num">2027 – CBS/IBS</th><th class="num">Variação</th>',
              cmpLinhas.map(([rot, a, b, t]) => `<tr><td>${rot}</td><td class="num">${t === 'pct' ? pct(a, 1) : brl(a)}</td><td class="num">${t === 'pct' ? pct(b, 1) : brl(b)}</td>`
                + `<td class="num">${t === 'pct' ? (isFinite(b - a) ? (Math.round((b - a) * 1000) / 10).toLocaleString('pt-BR') + ' p.p.' : '–') : (a ? pct(b / a - 1, 1) : '–')}</td></tr>`).join(''))}</div>`;
        }

        res.innerHTML = `<div class="card"><div class="card-cab"><h2>Resultado por unidade</h2><div class="acoes">${Hub.relatorio.botoes()}</div></div>
            ${Hub.empresas.faixaResultado(emp.empresa())}
            ${avisos.map((a) => `<div class="aviso">${esc(a)}</div>`).join('')}
            ${kpis}
          </div>
          <div class="grade g2">
            <div class="card"><h3>Composição do custo</h3><p class="sutil">Preço de compra ajustado pelos créditos e acréscimos.</p>${custoHtml}</div>
            <div class="card"><h3>Composição do preço pelo lucro desejado</h3><p class="sutil">Percentuais sobre o preço de venda${comNota ? ' sem CBS/IBS' : ''}.</p>${fatorHtml}</div>
          </div>
          <div class="card"><h3>Preço pelo lucro desejado × por índice sobre a compra</h3>${metodosHtml}</div>
          <div class="grade g2">
            <div class="card"><h3>Nota fiscal de compra</h3><p class="sutil">Cálculo do imposto da nota do fornecedor, a partir do preço de compra.</p>${nfHtml(nfCompra)}</div>
            <div class="card"><h3>Nota fiscal de venda</h3><p class="sutil">Cálculo do imposto com o preço escolhido e o desconto informado.</p>${nfHtml(nfVenda)}</div>
          </div>
          <div class="grade g2">
            <div class="card"><h3>DRE do produto</h3><p class="sutil">Por unidade, com o preço escolhido e o desconto informado.</p>${dreHtml}</div>
            <div class="card"><h3>Sensibilidade ao desconto</h3><p class="sutil">Resultado por unidade conforme o desconto.</p>${sensHtml}</div>
          </div>
          ${simplesHtml}${cmpHtml}
          <div class="info-caixa"><strong>Premissas do cálculo</strong><ul>
            <li>Custo = compra − créditos de ICMS e de PIS/Cofins (só no Lucro Real, fora do monofásico) ou de CBS/IBS (2027) + IPI + frete + ICMS-ST + antecipação. O crédito de PIS/Cofins exclui o ICMS destacado (Lei 14.592/2023).</li>
            <li>Alíquotas interestaduais na compra para o Pará: 7% das UFs do Sul e Sudeste (exceto ES), 12% das demais e 4% para importados. Na venda a partir do Pará, 12% a qualquer UF (4% para importados).</li>
            <li>ICMS-ST = base (compra + IPI + frete) × (1 + MVA aplicada) × alíquota interna − ICMS próprio da compra. Na compra interestadual a MVA é ajustada: [(1 + MVA original) × (1 − alíquota interestadual) ÷ (1 − alíquota interna)] − 1.</li>
            <li>Antecipação na entrada (Simples): percentual sobre a compra informado ou, por padrão, a diferença entre a alíquota interna e a interestadual. Confira se a mercadoria está sujeita e se há redução de base no RICMS-PA.</li>
            <li>PIS/Cofins da venda sem o ICMS na base (STF, Tema 69) e, com ICMS-ST, sem o ICMS-ST pago na entrada (STJ, Tema 1125).</li>
            <li>2027 (LC 214/2025): PIS e Cofins deixam de existir; CBS cobrada por fora, com o IBS de teste de 0,1% compensado na própria CBS. A base da CBS/IBS exclui o ICMS (art. 12, § 2º). A CBS vem do seletor CBS do topo.</li>
            <li>Simples Nacional (Anexo I): alíquota efetiva = (RBT12 × alíquota nominal − parcela a deduzir) ÷ RBT12. Acima de R$ 3,6 milhões o ICMS sai do DAS.</li>
            <li>Preço pelo lucro desejado = custo ÷ fator, sendo fator = 1 − (tributos sobre a venda + margem operacional + lucro). IRPJ/CSLL como percentual da receita.</li>
            <li>Desconto máximo: lucro zero. Preço de tabela: preço cheio que, depois do desconto, ainda entrega o lucro desejado.</li>
          </ul></div>`;

        res.querySelectorAll('[data-cenario]').forEach((b) => {
          b.onclick = () => {
            const c = Motor.CENARIOS.find((q) => String(q.n) === b.dataset.cenario);
            campo('st').value = c.st ? 'sim' : 'nao';
            if (p.modelo === '2027') campo('snIbsCbs').value = c.mono ? 'fora' : 'dentro';
            else campo('mono').value = c.mono ? 'sim' : 'nao';
            recalcular();
          };
        });
        res.querySelector('[data-levar-lucro]').onclick = () => {
          if (!isFinite(r.lucroImplicitoB)) return;
          campo('lucro').value = txtNum(r.lucroImplicitoB * 100, 2);
          campo('m').value = 'A';
          recalcular();
        };
        ultimo = { p, r, cmpLinhas, nfCompra, nfVenda, ded, R, lucroBruto, totalDed };
        Hub.relatorio.ligar(res, montarRelatorio);
      }

      async function montarRelatorio() {
        const { p, r, cmpLinhas } = ultimo;
        const reg = { S: 'Simples Nacional', P: 'Lucro Presumido', R: 'Lucro Real' }[p.reg];
        const resumo = [
          ['Modelo', p.modelo === '2027' ? '2027 – CBS/IBS' : '2026 – PIS/Cofins'], ['Regime', reg],
          ['Preço de compra', brl(p.pc)], ['Origem da mercadoria', Motor.ORIGENS[p.origem].rotulo],
          ['ICMS na entrada / interno do Pará', `${fmt.pct(p.icmsEnt)} / ${fmt.pct(p.icmsSai)}`],
          ['Substituição tributária', p.st ? `Sim – ${p.stModo === 'retido' ? 'retido pelo fornecedor' : 'recolhido na entrada'}, MVA aplicada ${pct(r.mvaAplicada)}` : 'Não'],
        ];
        if (r.simplesNacional) resumo.push(['RBT12 e faixa', `${brl(p.rbt12)} · ${r.faixaSimples.faixa}ª faixa · efetiva ${pct(r.faixaSimples.efetiva, 4)}`], ['DAS no preço', pct(r.das, 4)]);
        if (r.simplesNacional && extrato && (iguais(p.rbt12, extrato.rbt12Proximo) || iguais(p.rbt12, extrato.rbt12))) {
          resumo.push(['Origem da RBT12', iguais(p.rbt12, extrato.rbt12Proximo)
            ? `Extrato do PGDAS-D de ${extrato.pa}: RBT12 de ${extrato.paProximo} (11 meses do histórico + receita do PA)`
            : `Extrato do PGDAS-D de ${extrato.pa}`]);
        }
        if (r.antecipacao) resumo.push(['Antecipação na entrada', `${fmt.pct(p.antec)} da compra`]);
        if (p.modelo === '2027') resumo.push(['CBS + IBS', `${pct(r.aliqCbs)}${r.reducao ? ` (redução de ${pct(r.reducao, 0)})` : ''} · ${r.cbsNaBaseIcms ? 'na base do ICMS' : 'fora da base do ICMS (decisão judicial)'}`]);
        if (p.dif) resumo.push(['Venda a não contribuinte de outra UF', `${p.uf} – interna do destino ${fmt.pct(p.destR)}`]);
        resumo.push(['Margem operacional', fmt.pct(p.mg)], ['Forma do preço', p.m === 'A' ? `Lucro desejado de ${fmt.pct(p.lucro)}` : `Índice ${txtNum(p.idx)} (${p.idxMode === 'add' ? 'acréscimo' : 'multiplicador'})`],
          ['Desconto', fmt.pct(p.desc)], ['Preço de venda', brl(r.preco)], ['Total da nota', brl(r.totalNota)],
          ['Lucro por unidade', `${brl(r.lucro)} (${pct(r.margem, 1)})`], ['Desconto máximo', pct(r.descontoMaximo)]);
        const linhas = [['Composição do custo', null, null]];
        custoLinhas(r).forEach(([rot, v]) => linhas.push([rot, v, r.compra ? pctRel(v / r.compra) : null]));
        linhas.push(['Composição do preço (% do preço)', null, null]);
        fatorLinhas(r).forEach(([rot, v]) => linhas.push([rot, v * r.precoA, pctRel(v)]));
        linhas.push([`Preço = custo ÷ fator (${dec(r.fatorA)})`, r.precoA, null]);
        linhas.push(['DRE do produto (% da receita)', null, null]);
        const R = ultimo.R;
        const pR = (v) => (R ? pctRel(v / R) : null);
        linhas.push(['Receita após desconto', R, 100], ['(−) Deduções', -ultimo.totalDed, pR(-ultimo.totalDed)],
          ['(−) Custo da mercadoria vendida', -r.custo, pR(-r.custo)], ['= Lucro bruto', ultimo.lucroBruto, pR(ultimo.lucroBruto)],
          ['(−) Margem operacional', -R * r.margemOperacional, pR(-R * r.margemOperacional)], ['= Lucro', r.lucro, pR(r.lucro)]);
        if (cmpLinhas.length) {
          linhas.push(['Comparativo: 2026 → 2027', null, null]);
          cmpLinhas.filter((l) => l[3] === 'moeda').forEach(([rot, a, b]) => linhas.push([`${rot}: 2026 ${brl(a)}`, b, a ? pctRel(b / a - 1) : null]));
        }
        return {
          titulo: 'Precificação – ICMS (Pará)', arquivo: 'precificacao-icms-para',
          empresa: await emp.linhasRelatorio(), resumo,
          colunas: [{ titulo: 'Item', tipo: 'texto', largura: 50 }, { titulo: 'R$', tipo: 'moeda', largura: 18 }, { titulo: '%', tipo: 'percentual', largura: 14 }],
          linhas: linhas.map(([a, b, c]) => [a, b === null ? null : Math.round(b * 100) / 100, c]),
          observacoes: [
            'Simulação feita pelo Hub Fiscal com as premissas informadas; não usa a calculadora oficial e não substitui a apuração.',
            'ICMS do Pará: alíquota modal de 19%; confirme a carga do produto, a MVA e a sujeição à antecipação no RICMS-PA.',
            p.modelo === '2027' ? `CBS de 2027: ${Hub.cenarioCbs.descricao()}.` : '',
          ],
        };
      }

      let assinatura = '';
      /**
       * Redesenha só quando alguma premissa mudou: o "change" de um campo dispara ao sair dele, e redesenhar nesse
       * momento trocaria o botão que o usuário está clicando (o clique se perdia). forcar: empresa ou CBS mudou.
       */
      function recalcular(forcar) {
        if (!res.isConnected) return; // recálculo agendado depois que o usuário saiu da tela
        premissas = ler();
        const nova = JSON.stringify(premissas);
        if (forcar !== true && nova === assinatura) return;
        assinatura = nova;
        mostrarConforme(premissas);
        const r = Motor.precificar(premissas);
        quadrosDePremissas(premissas, r);
        desenhar(premissas, r);
        gravar();
      }

      // ---- empresa da simulação: regime e opção do IBS/CBS
      function aplicarEmpresa(e) {
        if (!e) { recalcular(true); return {}; }
        const D = Hub.empresas.definir;
        const usadas = [];
        const reg = Hub.empresas.ehSimples(e) ? 'S' : e.regime === 'NORMAL' ? (e.regimeApuracao === 'LUCRO_REAL' ? 'R' : 'P') : null;
        if (reg && D(campo('reg'), reg)) usadas.push('regime ' + Hub.empresas.regimeTexto(e));
        if (Hub.empresas.ehSimples(e) && D(campo('snIbsCbs'), e.ibscbsForaSimples ? 'fora' : 'dentro')) usadas.push(`CBS/IBS ${e.ibscbsForaSimples ? 'fora' : 'dentro'} do DAS`);
        let aviso = '';
        if (e.uf && e.uf !== 'PA') aviso = `Esta empresa está cadastrada em ${esc(e.uf)}: a precificação usa as regras de ICMS do Pará.`;
        recalcular(true);
        return { usadas, aviso };
      }
      const emp = Hub.empresas.seletor(el.querySelector('[data-empresa]'), { raiz: el, aoMudar: aplicarEmpresa });

      // ---- eventos
      preencher(lerSalvo());
      const agendar = Hub.debounce(recalcular, 150);
      raiz.addEventListener('input', (ev) => {
        if (ev.target.name && AUTOMATICOS.includes(ev.target.name)) ev.target.dataset.manual = '1';
        agendar();
      });
      raiz.addEventListener('change', (ev) => {
        // trocar a origem devolve a alíquota de entrada (e a antecipação) ao automático
        if (ev.target.name === 'origem') { delete campo('icmsEnt').dataset.manual; delete campo('antec').dataset.manual; }
        if (ev.target.name === 'uf') delete campo('destR').dataset.manual;
        if (ev.target.name === 'rbt12') ['das1', 'das2', 'das3', 'das4'].forEach((k) => delete campo(k).dataset.manual);
        recalcular();
      });
      el.querySelector('[data-restaurar]').onclick = () => { preencher(PADRAO); recalcular(); };
      const entradaPgdas = el.querySelector('[data-pgdas]');
      el.querySelector('[data-pgdas-btn]').onclick = () => entradaPgdas.click();
      entradaPgdas.onchange = () => { const f = entradaPgdas.files[0]; entradaPgdas.value = ''; carregarExtrato(f); };
      Hub.cenarioCbs.aoMudar(res, () => { delete campo('cbsForn').dataset.manual; recalcular(true); });
      Hub.cenarioCbs.pronto.then(() => { if (res.isConnected) recalcular(true); });
      recalcular(true);
    },
  });
})();
