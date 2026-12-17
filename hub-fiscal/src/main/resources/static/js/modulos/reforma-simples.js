/* Simulador da reforma no Simples Nacional: IBS/CBS por dentro do DAS × regime híbrido, equivalência, capital de giro e negociação. */
'use strict';

(() => {
  // ================================================================== motor (só contas, nenhuma tela)
  const Motor = (() => {
    // LC 123/2006, Anexos I a V: faixas [receita até, nominal %, dedução]; pc = parcela de PIS/Cofins e ie = de ICMS/ISS no DAS (%)
    const ANEXOS = {
      I: { imp: 'ICMS', f: [[180000, 4, 0], [360000, 7.3, 5940], [720000, 9.5, 13860], [1800000, 10.7, 22500], [3600000, 14.3, 87300], [4800000, 19, 378000]], pc: [15.5, 15.5, 15.5, 15.5, 15.5, 34.4], ie: [34, 34, 33.5, 33.5, 33.5, 0] },
      II: { imp: 'ICMS', f: [[180000, 4.5, 0], [360000, 7.8, 5940], [720000, 10, 13860], [1800000, 11.2, 22500], [3600000, 14.7, 85500], [4800000, 30, 720000]], pc: [14, 14, 14, 14, 14, 25.5], ie: [32, 32, 32, 32, 32, 0] },
      III: { imp: 'ISS', f: [[180000, 6, 0], [360000, 11.2, 9360], [720000, 13.5, 17640], [1800000, 16, 35640], [3600000, 21, 125640], [4800000, 33, 648000]], pc: [15.6, 17.1, 16.6, 16.6, 15.6, 19.5], ie: [33.5, 32, 32.5, 32.5, 33.5, 0] },
      IV: { imp: 'ISS', f: [[180000, 4.5, 0], [360000, 9, 8100], [720000, 10.2, 12420], [1800000, 14, 39780], [3600000, 22, 183780], [4800000, 33, 828000]], pc: [21.5, 25, 24, 23, 22, 25], ie: [44.5, 40, 40, 40, 40, 0] },
      V: { imp: 'ISS', f: [[180000, 15.5, 0], [360000, 18, 4500], [720000, 19.5, 9900], [1800000, 20.5, 17100], [3600000, 23, 62100], [4800000, 30.5, 540000]], pc: [17.15, 17.15, 18.15, 19.15, 17.15, 20], ie: [14, 17, 19, 21, 23.5, 0] },
    };
    // fração do IBS pleno cobrada no ano (e redução do ICMS/ISS na mesma proporção): ADCT, arts. 127 a 129
    const FASE = { 2027: 0, 2029: 0.1, 2030: 0.2, 2031: 0.3, 2032: 0.4, 2033: 1 };
    // regime da atividade no IBS/CBS: [redução %, base %, cliente toma crédito]
    const PRESETS = {
      padrao: [0, 100, 'sim'], d30: [30, 100, 'sim'], d60: [60, 100, 'sim'], zero: [100, 100, 'sim'], bares: [40, 100, 'nao'], hotel: [40, 100, 'nao'],
      transp: [40, 100, 'sim'], turismo: [40, 100, 'sim'], loc: [70, 100, 'sim'], imovel: [50, 100, 'sim'], mono: [100, 100, 'sim'],
    };

    function efetiva(ax, rbt) {
      const A = ANEXOS[ax];
      let fx = A.f.findIndex((r) => rbt <= r[0]);
      if (fx < 0) fx = 5;
      return { A, fx, e: Math.max((rbt * A.f[fx][1] / 100 - A.f[fx][2]) / rbt, 0) };
    }

    /**
     * Resultado mensal por dentro do DAS e no híbrido. i: premissas (percentuais em %). cbsAno: CBS do ano (%), do seletor do topo.
     * pCbs/pIbs: parcelas de CBS e IBS na alíquota efetiva do DAS (% da receita, como no PGDAS-D) ou '' para estimar.
     * bOver: fração de vendas B2B usada no lugar da informada (ponto de virada).
     */
    function calcular(i, bOver) {
      const rbt = Math.max(i.rbt, 1);
      let ax = i.anexo;
      let fr = null;
      if (ax === 'R') { fr = i.folha / rbt; ax = fr >= 0.28 ? 'III' : 'V'; }
      const { A, fx, e } = efetiva(ax, rbt);
      const sub = rbt > 3600000;
      const goods = ax === 'I' || ax === 'II';
      const k = FASE[i.ano];
      const leg = 1 - k;
      const teste = i.ano === '2027';
      const pc = A.pc[fx] / 100;
      const ie = A.ie[fx] / 100;
      // teto de 5% do ISS: só sobre o ISS que ainda resta no DAS; o excedente vai aos tributos federais. Não se aplica ao IBS
      const cap = !goods && leg > 0 && e * ie > 0.05;
      const exc = cap ? (e * ie - 0.05) * leg : 0;
      let cbsSh = pc + (e > 0 ? exc / e * pc / (1 - ie) : 0);
      let ibsSh = ie * k;
      const manual = i.pCbs !== '' || i.pIbs !== '';
      if (i.pCbs !== '') cbsSh = e > 0 ? i.pCbs / 100 / e : 0;
      if (i.pIbs !== '') ibsSh = e > 0 ? i.pIbs / 100 / e : 0;
      const shr = cbsSh + ibsSh; // parcela do DAS que é CBS + IBS
      const R = i.fat;
      const b = bOver === undefined ? i.b2b / 100 : bOver;
      const C = i.compras;
      const redut = i.regime === 'loc' ? i.locUnits * i.redLoc : i.regime === 'imovel' ? i.redImov : 0; // redutores social e de ajuste
      let bp = Math.max(i.basePct, 0) / 100;
      if (redut > 0 && R > 0) bp = Math.max(R * bp - redut, 0) / R;
      const mono = i.regime === 'mono';
      const cli = i.cliCred === 'sim';
      const fRed = mono ? 0 : (1 - Math.min(Math.max(i.redPct, 0), 100) / 100) * bp;
      const cbsY = i.cbsAno / 100;
      const ibsY = (teste ? 0.1 : i.ibs * k) / 100;
      const tStd = cbsY + ibsY;
      const t = tStd * fRed;
      const tI = ibsY * fRed;
      const st = goods ? Math.min(Math.max(i.st, 0), 100) / 100 : 0; // receita com ICMS-ST (substituído)
      const stS = goods ? Math.min(Math.max(i.stSub, 0) / 100, 1 - st) : 0; // receita como substituto
      const stRate = stS * Math.max((1 + i.mva / 100) * i.icmsConc / 100 - i.icmsProprio / 100, 0) * leg; // ICMS-ST retido do cliente, % da receita
      const a = i.isAliq / 100;
      const q = i.isShare / 100; // Imposto Seletivo
      const tac = Math.max(i.tac, 0);
      const credTac = mono ? 0 : tac * i.tacCred / 100; // frete de autônomo PF ou MEI: crédito presumido só no regime regular
      const cred = (mono ? 0 : C * i.fornReg / 100 * tStd / (1 + tStd) + C * (1 - i.fornReg / 100) * i.csSup / 100) + credTac;
      const difal = goods ? C * i.difalShare / 100 * i.difalDif / 100 * leg : 0; // DIFAL e antecipação, custo fora do DAS
      const icmsNom = i.icmsConc / 100 * leg; // ICMS cheio remanescente na transição
      const a23 = goods && i.art23 === 'sim';
      const dasF = mono ? 1 - shr : 1;
      // por dentro (acima do sublimite o IBS e o ICMS/ISS saem do DAS)
      const debI = sub ? R * tI / (1 + tI) : 0;
      const isIn = R * q * a / (1 + a);
      const baseIn = R - debI - isIn;
      const stRedIn = e * ie * leg * st * baseIn;
      const dasIn = e * dasF * baseIn - stRedIn;
      const credI = (sub && tStd > 0) ? cred * ibsY / tStd : 0;
      const netI = debI - credI;
      const legIn = sub ? i.icmsOut / 100 * leg * (1 - st) * baseIn : 0;
      const cbsIbsDas = mono ? 0 : e * shr * baseIn; // IBS/CBS pago dentro do DAS
      const cs = R > 0 ? (cbsIbsDas + debI) / R : 0;
      const csCli = cli ? cs : 0; // crédito de IBS/CBS que o cliente pode tomar
      const cIc = (a23 && cli) ? (sub ? icmsNom : e * ie * leg) * (1 - st - stS) : 0; // crédito de ICMS ao cliente
      const cargaIn = dasIn + netI + legIn + isIn + difal;
      const lucroIn = R - cargaIn - C - tac;
      const stVIn = R * stRate;
      // híbrido
      const bE = cli ? b : 0;
      const nB = i.pol === 'neutro' ? (1 - csCli - cIc) / (1 - cIc) : i.pol === 'absorve' ? 1 / (1 + t) : 1;
      const N = R * bE * nB + R * (1 - bE) / (1 + t);
      const isH = N * q * a / (1 + a);
      const baseH = N - isH;
      const deb = N * t;
      const gross = N + deb;
      const dasH = e * (1 - shr) * baseH - e * ie * leg * st * baseH;
      const legH = sub ? i.icmsOut / 100 * leg * (1 - st) * baseH : 0;
      const net = deb - cred;
      const cargaH = dasH + net + legH + isH + difal;
      const lucroH = N - dasH - legH - isH - difal - C - tac + cred;
      const stVH = N * stRate;
      return {
        tac, credTac, ax, fr, A, fx, e, k, leg, pc, ie, cap, cbsSh, ibsSh, manual, bp, redut, shr, sub, goods, a23, mono, cli, st, stS, cs, csCli, cIc, icmsNom,
        t, tStd, R, b, C, difal, debI, isIn, baseIn, stRedIn, dasIn, cbsIbsDas, credI, netI, legIn, cargaIn, lucroIn, stVIn,
        nB, N, isH, baseH, deb, gross, dasH, legH, cred, net, cargaH, lucroH, stVH, dif: lucroH - lucroIn,
      };
    }

    return { ANEXOS, FASE, PRESETS, efetiva, calcular };
  })();

  if (typeof Hub === 'undefined') return; // carregado fora do hub (conferência das contas)
  Hub.motorReformaSimples = Motor;

  // ================================================================== tela
  const { esc, fmt, comp } = Hub;

  // Exemplo ilustrativo: comércio do Pará no Anexo I (ICMS interno de 19%)
  const PADRAO = {
    anexo: 'I', rbt: '1.800.000', folha: '400.000', fat: '150.000', b2b: '60', compras: '80.000', fornReg: '70', csSup: '3,5', tac: '0', tacCred: '5',
    ano: '2033', ibs: '17,7', regime: 'padrao', redPct: '0', basePct: '100', cliCred: 'sim', locUnits: '0', redLoc: '600', redImov: '0', pCbs: '', pIbs: '',
    pol: 'neutro', icmsOut: '5', st: '0', stCompras: '0', stSub: '0', mva: '40', icmsProprio: '19', stDias: '25', difalShare: '0', difalDif: '7',
    isShare: '0', isAliq: '5', art23: 'sim', pmr: '30', pmp: '30', pme: '20', split: '100', float: '35', juros: '1,5',
    pSeu: '1.000', pConc: '1.000', icmsConc: '19', pFReg: '1.000', pFSim: '900',
  };
  const TEXTOS = ['anexo', 'ano', 'regime', 'cliCred', 'pol', 'art23', 'pCbs', 'pIbs'];
  const CHAVE = 'hub.reformaSimples';
  const ANOS = [['2027', '2027–2028 · CBS plena, IBS de teste 0,1%'], ['2029', '2029 · IBS a 10%'], ['2030', '2030 · IBS a 20%'], ['2031', '2031 · IBS a 30%'],
    ['2032', '2032 · IBS a 40%'], ['2033', '2033 · regime pleno']];

  /** Número digitado: "1.250" e "3.600.000" são milhar (sem vírgula); "19,5" e "19.5" são decimais. */
  function numBr(v) {
    const s = String(v ?? '').trim().replace(/\s|R\$|%/g, '');
    return Hub.numero(/^-?\d{1,3}(\.\d{3})+$/.test(s) ? s.replace(/\./g, '') : s);
  }
  const brl = (v) => (isFinite(v) ? 'R$ ' + Math.round(Math.abs(v) < 0.5 ? 0 : v).toLocaleString('pt-BR') : '–');
  const pct = (v, d = 1) => (isFinite(v) ? (v * 100).toLocaleString('pt-BR', { minimumFractionDigits: d, maximumFractionDigits: d }) + '%' : '–');
  const sinal = (v) => (v >= 0 ? '+' : '−') + brl(Math.abs(v));
  const n2 = (v) => v.toLocaleString('pt-BR', { minimumFractionDigits: 2, maximumFractionDigits: 2 });

  const num = (name, extra = '') => `<input name="${name}" inputmode="decimal" autocomplete="off" ${extra}>`;
  const sel = (name, opcoes) => `<select name="${name}">${opcoes.map(([v, t]) => `<option value="${v}">${esc(t)}</option>`).join('')}</select>`;

  function lerSalvo() {
    try { return Object.assign({}, PADRAO, JSON.parse(localStorage.getItem(CHAVE) || '{}')); } catch { return Object.assign({}, PADRAO); }
  }

  Hub.registrar({
    rota: 'reforma-simples',
    titulo: 'Simulador da reforma no Simples',
    grupo: 'Calculadoras – Simples Nacional',
    ordem: 3,
    etiquetas: ['Simples', 'Híbrido', 'Split payment', 'Capital de giro', 'Planejamento'],
    descricao: 'IBS/CBS por dentro do DAS ou regime híbrido: resultado, ponto de virada, desconto de equivalência, capital de giro com split payment e negociação com clientes e fornecedores.',
    render(el) {
      el.innerHTML = '<div data-tela-reforma></div>';
      const raiz = el.firstElementChild; // ouvintes presos à tela, não ao #conteudo (que é o mesmo para todas)
      raiz.innerHTML = comp.cabecalho('Simulador da reforma no Simples Nacional',
        'Compara, mês a mês, recolher IBS e CBS por dentro do DAS ou pelo regime regular (híbrido), com o efeito no preço ao cliente, '
        + 'o desconto de equivalência, o capital de giro com split payment e os argumentos de negociação. '
        + '<strong>Simulação feita pelo hub</strong> com as premissas informadas: não usa a calculadora oficial. Para a conta oficial de um período, use o Comparador.')
        + `<div data-empresa></div>
        <div class="card"><div class="card-cab"><h3>Empresa</h3><div class="acoes">
            <button class="btn btn-sec btn-peq" type="button" data-restaurar>Restaurar valores de exemplo</button></div></div>
          <div class="grade g4">
            ${comp.campo('Anexo do Simples', sel('anexo', [['I', 'Anexo I – comércio'], ['II', 'Anexo II – indústria'], ['III', 'Anexo III – serviços'],
              ['IV', 'Anexo IV – serviços (CPP fora do DAS)'], ['V', 'Anexo V – serviços'], ['R', 'Serviços sujeitos ao fator r (III ou V)']]))}
            ${comp.campo('Receita bruta dos 12 meses – RBT12 (R$)', num('rbt'))}
            <div data-so="fator-r">${comp.campo('Folha de salários de 12 meses, com pró-labore e encargos (R$)', num('folha'), 'Usada só no fator r.')}</div>
            ${comp.campo('Faturamento mensal (R$)', num('fat'))}
            ${comp.campo('Vendas a clientes que tomam crédito de IBS/CBS (%)', num('b2b'))}
            ${comp.campo('Compras mensais com direito a crédito (R$)', num('compras'))}
            ${comp.campo('Compras de fornecedores do regime regular ou híbrido (%)', num('fornReg'))}
            ${comp.campo('Crédito médio nas compras de fornecedor do Simples (% do preço)', num('csSup'))}
            ${comp.campo('Fretes de transportadores autônomos, PF ou MEI (R$ por mês)', num('tac'), 'Informe à parte das compras.')}
            ${comp.campo('Crédito presumido sobre frete de autônomo (% do frete)', num('tacCred'), 'LC 214/2025, art. 169; use o vigente no ano simulado.')}
          </div>
        </div>

        <div class="card"><h3>Cenário tributário</h3>
          <div class="grade g4">
            ${comp.campo('Ano simulado', sel('ano', ANOS))}
            ${comp.campo('CBS do ano (%)', num('cbsAno', 'readonly'))}
            ${comp.campo('IBS no regime pleno, estimativa (%)', num('ibs'))}
            ${comp.campo('Regime da atividade no IBS/CBS', sel('regime', [['padrao', 'Alíquota padrão'], ['d30', 'Diferenciado: redução de 30%'], ['d60', 'Diferenciado: redução de 60%'],
              ['zero', 'Alíquota zero'], ['bares', 'Específico: bares e restaurantes'], ['hotel', 'Específico: hotelaria e parques'], ['transp', 'Específico: transporte coletivo intermunicipal'],
              ['turismo', 'Específico: agência de turismo (margem)'], ['loc', 'Específico: locação de imóveis'], ['imovel', 'Específico: venda de imóveis'],
              ['mono', 'Específico: revenda monofásica (combustíveis)'], ['custom', 'Personalizado']]), 'Preenche os três campos ao lado; ajuste se precisar.')}
            ${comp.campo('Redução da alíquota (%)', num('redPct'))}
            ${comp.campo('Base tributável (% da receita)', num('basePct'), 'Na agência de turismo a base é a margem, depois dos repasses.')}
            ${comp.campo('Cliente pode tomar crédito de IBS/CBS', sel('cliCred', [['sim', 'Sim'], ['nao', 'Não, vedado ao adquirente']]))}
            ${comp.campo('Preço ao cliente B2B se for para o híbrido', sel('pol', [['neutro', 'Mantém o custo líquido do cliente (neutro)'],
              ['absorve', 'Mantém o preço final (absorve o imposto)'], ['repassa', 'Preço atual + IBS/CBS (repasse integral)']]),
              'Para consumidor final e cliente sem crédito, o preço final atual é mantido.')}
            <div data-so="loc">${comp.campo('Imóveis residenciais locados (quantidade)', num('locUnits'))}</div>
            <div data-so="loc">${comp.campo('Redutor social por imóvel residencial locado (R$ por mês)', num('redLoc'))}</div>
            <div data-so="imovel">${comp.campo('Redutores de ajuste e social nas vendas de imóveis (R$ por mês)', num('redImov'))}</div>
            ${comp.campo('Parcela de CBS na alíquota efetiva do DAS (% da receita)', num('pCbs', 'placeholder="estimar"'),
              'Como no PGDAS-D. Em branco, o hub estima pela partilha dos anexos anteriores à reforma.')}
            ${comp.campo('Parcela de IBS na alíquota efetiva do DAS (% da receita)', num('pIbs', 'placeholder="estimar"'))}
          </div>
        </div>

        <div class="card"><h3>Sublimite, ICMS e Imposto Seletivo</h3>
          <div class="grade g4">
            ${comp.campo('ICMS/ISS fora do DAS acima do sublimite, líquido de créditos (% da receita)', num('icmsOut'), 'Aplicado quando a RBT12 passa de R$ 3,6 milhões.')}
            ${comp.campo('Receita com ICMS já retido por substituição tributária (%)', num('st'))}
            ${comp.campo('ICMS-ST pago nas compras (% das compras)', num('stCompras'))}
            ${comp.campo('Receita em que a empresa é o substituto tributário (%)', num('stSub'))}
            ${comp.campo('MVA média das vendas com ST (%)', num('mva'))}
            ${comp.campo('Alíquota do ICMS próprio deduzido na ST (%)', num('icmsProprio'), 'Interna do Pará (19%) ou a interestadual da operação.')}
            ${comp.campo('Dias entre a venda e o recolhimento do ICMS-ST', num('stDias'), 'Use 0 quando a guia é paga na saída (GNRE por operação).')}
            ${comp.campo('Compras interestaduais com DIFAL ou antecipação (% das compras)', num('difalShare'))}
            ${comp.campo('Diferencial médio de alíquota (pontos percentuais)', num('difalDif'), 'Ex.: compra de SP a 7% para revenda no Pará a 19% = 12.')}
            ${comp.campo('Receita sujeita ao Imposto Seletivo, como fabricante ou importador (%)', num('isShare'))}
            ${comp.campo('Alíquota do Imposto Seletivo do produto (%)', num('isAliq'))}
            ${comp.campo('Cliente B2B aproveita crédito de ICMS (revenda ou industrialização)', sel('art23', [['sim', 'Sim, pelo art. 23 da LC 123'], ['nao', 'Não']]))}
          </div>
        </div>

        <div class="card"><h3>Caixa e prazos</h3>
          <div class="grade g6">
            ${comp.campo('Prazo médio de recebimento (dias)', num('pmr'))}
            ${comp.campo('Prazo médio de pagamento (dias)', num('pmp'))}
            ${comp.campo('Giro de estoque (dias)', num('pme'))}
            ${comp.campo('Recebimentos com split payment (%)', num('split'))}
            ${comp.campo('Dias entre a venda e o vencimento do tributo, sem split', num('float'))}
            ${comp.campo('Custo do capital de giro (% ao mês)', num('juros'))}
          </div>
        </div>
        <div class="card"><h3>Preços para o desconto de equivalência</h3>
          <div class="grade g6">
            ${comp.campo('Preço atual da empresa (R$)', num('pSeu'))}
            ${comp.campo('Preço do concorrente do regime regular, com IBS/CBS (R$)', num('pConc'))}
            ${comp.campo('ICMS interno do concorrente e destino da ST (%)', num('icmsConc'), 'Pará: 19%.')}
            ${comp.campo('Preço do fornecedor regular, com IBS/CBS (R$)', num('pFReg'))}
            ${comp.campo('Preço do fornecedor do Simples por dentro (R$)', num('pFSim'))}
          </div>
        </div>
        <div data-res></div>`;

      const res = el.querySelector('[data-res]');
      const campo = (n) => el.querySelector(`[name="${n}"]`);
      let ultimo = null;

      function preencher(d) {
        Object.entries(d).forEach(([k, v]) => { const c = campo(k); if (c) c.value = v; });
      }
      function gravar() {
        const d = {};
        Object.keys(PADRAO).forEach((k) => { const c = campo(k); if (c) d[k] = c.value; });
        try { localStorage.setItem(CHAVE, JSON.stringify(d)); } catch { /* sem armazenamento */ }
      }
      const cbsDoAno = (ano) => Hub.cenarioCbs.aliquotaNominal(`${ano}-01-01`);

      function ler() {
        const i = {};
        Object.keys(PADRAO).forEach((k) => {
          const c = campo(k);
          if (!c) return;
          if (k === 'pCbs' || k === 'pIbs') { const v = numBr(c.value); i[k] = v === null ? '' : v; return; }
          i[k] = TEXTOS.includes(k) ? c.value : (numBr(c.value) || 0);
        });
        i.cbsAno = cbsDoAno(i.ano);
        campo('cbsAno').value = String(i.cbsAno).replace('.', ',');
        return i;
      }

      function mostrarConforme(i) {
        const cond = { 'fator-r': i.anexo === 'R', loc: i.regime === 'loc', imovel: i.regime === 'imovel' };
        el.querySelectorAll('[data-so]').forEach((x) => { x.hidden = !cond[x.dataset.so]; });
      }

      // ---- gráfico do caixa em 90 dias (SVG com classes: a CSP não aceita estilo inline)
      function grafico(fl) {
        const W = 760; const H = 280; const L = 64; const Rg = 14; const T = 12; const B = 30;
        let mn = 0; let mx = 0;
        fl.forEach((f) => f.p.forEach((v) => { mn = Math.min(mn, v); mx = Math.max(mx, v); }));
        if (mx - mn < 1) mx = mn + 1;
        const raw = (mx - mn) / 5;
        const mag = Math.pow(10, Math.floor(Math.log10(raw)));
        const step = [1, 2, 2.5, 5, 10].map((x) => x * mag).find((x) => x >= raw);
        const y0 = Math.floor(mn / step) * step;
        const y1 = Math.ceil(mx / step) * step;
        const X = (d) => L + (W - L - Rg) * d / 90;
        const Y = (v) => T + (H - T - B) * (1 - (v - y0) / (y1 - y0));
        let g = '';
        for (let v = y0; v <= y1 + step / 2; v += step) {
          g += `<line class="graf-grade" x1="${L}" x2="${W - Rg}" y1="${Y(v)}" y2="${Y(v)}"/><text class="graf-eixo" x="${L - 8}" y="${Y(v) + 4}" text-anchor="end">${(v / 1000).toLocaleString('pt-BR', { maximumFractionDigits: 1 })} mil</text>`;
        }
        [0, 20, 30, 50, 60, 80, 90].forEach((d) => { g += `<text class="graf-eixo" x="${X(d)}" y="${H - 10}" text-anchor="middle">${d === 0 ? 'dia 0' : d}</text>`; });
        if (y0 < 0) g += `<line class="graf-zero" x1="${L}" x2="${W - Rg}" y1="${Y(0)}" y2="${Y(0)}"/>`;
        fl.forEach((f) => {
          const pts = f.p.map((v, d) => `${X(d).toFixed(1)},${Y(v).toFixed(1)}`).join(' ');
          g += `<polyline class="graf-linha ${f.c}" points="${pts}"/><circle class="graf-ponto ${f.c}" cx="${X(90)}" cy="${Y(f.p[90])}" r="3.5"/>`;
        });
        return `<svg class="graf-caixa" viewBox="0 0 ${W} ${H}" role="img" aria-label="Saldo de caixa acumulado em 90 dias nos três cenários">${g}</svg>`;
      }

      function desenhar(i) {
        const r = Motor.calcular(i);
        const hib = r.dif > 0;
        const tabela = (cab, corpo, classe = '') => `<div class="tabela-wrap u-maxh-none"><table class="tab tab-prec ${classe}"><thead><tr>${cab}</tr></thead><tbody>${corpo}</tbody></table></div>`;

        // avisos
        const w = [];
        if (i.rbt > 4800000) w.push('Receita acima do limite de R$ 4,8 milhões do Simples Nacional.');
        if (r.sub) w.push(`Sublimite aplicado (receita acima de R$ 3,6 milhões): IBS e ${r.A.imp} saem do DAS e seguem o regime regular. Por dentro, só a CBS continua no DAS. O efeito começa no ano seguinte, ou no mês seguinte se o excesso passar de 20%.`);
        if (!r.goods && (i.st > 0 || i.stCompras > 0)) w.push('Substituição tributária e crédito de ICMS do art. 23 só entram na conta nos Anexos I e II.');
        if (r.goods && r.leg === 0 && (i.st > 0 || i.stCompras > 0)) w.push('Em 2033 o ICMS e a substituição tributária estão extintos: os campos de ST não alteram o resultado deste ano.');
        if (!r.goods && (i.stSub > 0 || i.difalShare > 0)) w.push('Substituto tributário, DIFAL e antecipação de ICMS só entram na conta nos Anexos I e II.');
        if (r.cap) w.push('Teto do ISS aplicado só ao ISS que ainda resta no DAS no ano simulado; o excedente foi redistribuído aos tributos federais, o que aumenta a parcela de CBS. A parcela de IBS não tem teto.');
        if (!r.cli) w.push('Regime específico com crédito vedado ao adquirente: nenhum cliente toma crédito de IBS/CBS, em qualquer dos regimes. Toda a receita é tratada como venda sem crédito.');
        if (i.regime === 'loc' || i.regime === 'imovel') w.push('Atenção ao enquadramento: locação de imóveis próprios e loteamento ou incorporação são, em regra, vedados ao Simples Nacional (LC 123, art. 17, XIV e XV).');
        if (r.mono) w.push('Receita monofásica: o IBS/CBS foi cobrado em etapa anterior. A revenda não gera débito e o DAS exclui as parcelas de CBS e IBS. Os créditos sobre compras são desconsiderados, por prudência, e os dois regimes empatam.');
        if (i.ano === '2027') w.push('Em 2027–2028 só a CBS pesa: o crédito transferido e o ganho do híbrido ficam menores que no regime pleno. Compare com 2033 antes de decidir a estratégia de preços.');
        if (r.manual && i.ano !== '2027') w.push('As parcelas de CBS e IBS informadas valem para o ano simulado: confira se não são as de outro período (as do cadastro da empresa são as de 2027).');
        if (!Hub.cenarioCbs.ativo()) w.push(`CBS pela alíquota "Oficial" configurada no hub (${fmt.pct(i.cbsAno)}). Para usar o cenário, escolha-o no seletor CBS do topo.`);

        // quadros do resumo
        const d0 = Motor.calcular(i, 0).dif;
        const d1 = Motor.calcular(i, 1).dif;
        let be; let bed;
        if (Math.abs(d1 - d0) < 1) { be = d0 > 0 ? 'Sempre' : 'Nunca'; bed = 'Com essa política de preço, o mix de clientes não altera o resultado.'; } else {
          const x = -d0 / (d1 - d0);
          if (x <= 0 || x >= 1) {
            be = (d0 + d1 > 0) ? 'Sempre' : 'Nunca';
            bed = be === 'Sempre' ? 'O híbrido compensa com qualquer mix de clientes.' : 'O híbrido não compensa com nenhum mix de clientes.';
          } else {
            be = pct(x, 0);
            bed = d1 > d0 ? 'de vendas B2B: acima disso o híbrido compensa.' : 'de vendas B2B: abaixo disso o híbrido compensa.';
          }
        }
        const icmsEff = (r.a23 && r.cli) ? r.icmsNom : 0;
        const den = Math.max(1 - r.csCli - r.cIc, 0.0001);
        const fatConc = r.cli ? (1 - icmsEff) / (1 + r.t) : 1; // custo líquido do cliente por R$ 1 pago ao concorrente
        const eq = 1 - fatConc / den;

        // capital de giro
        const F = i.float; const SD = i.stDias; const s = i.split / 100; const m = Math.min(i.pmr, F);
        const netIPos = Math.max(r.netI, 0); const netPos = Math.max(r.net, 0); const netNeg = Math.max(-r.net, 0);
        const taxIn = r.dasIn + netIPos + r.legIn + r.isIn; // DIFAL fica fora: é pago na entrada da mercadoria
        const wIn = s * (r.cbsIbsDas + netIPos); // IBS/CBS retido no split, por dentro
        const fixH = r.dasH + r.legH + r.isH;
        const sc = [
          { n: 'Por dentro, sem split', rec: (r.R + r.stVIn) * i.pmr / 30, tr: taxIn * F / 30 + r.stVIn * SD / 30 },
          { n: 'Por dentro, com split', rec: (r.R + r.stVIn) * i.pmr / 30, tr: (taxIn - wIn) * F / 30 + wIn * m / 30 + r.stVIn * SD / 30 },
          { n: 'Híbrido, com split', rec: (r.gross + r.stVH) * i.pmr / 30, tr: fixH * F / 30 + r.stVH * SD / 30 + netPos * (s * m + (1 - s) * F) / 30 - netNeg * 2 },
        ];
        const est = (r.C + r.difal) * i.pme / 30;
        const difEst = r.difal * i.pme / 30;
        const forn = r.C * i.pmp / 30;
        const stEst = r.goods ? r.C * i.stCompras / 100 * r.leg * i.pme / 30 : 0;
        sc.forEach((x) => { x.ncg = x.rec + est - forn - x.tr; });
        const base = sc[0].ncg;
        const j = i.juros / 100;
        const dN = sc[hib ? 2 : 1].ncg - base;

        const kpis = `<div class="kpis">
          <div class="kpi destaque"><small>Regime mais vantajoso</small><strong>${Math.abs(r.dif) < 1 ? 'Empate' : hib ? 'Híbrido' : 'Por dentro do DAS'}</strong>
            <small>${brl(Math.abs(r.dif))} por mês a mais de resultado (${brl(Math.abs(r.dif) * 12)} ao ano)</small></div>
          <div class="kpi"><small>Ponto de virada</small><strong>${be}</strong><small>${bed}</small></div>
          <div class="kpi"><small>Desconto de equivalência</small><strong>${pct(eq)}</strong><small>sobre o preço de um concorrente do regime regular</small></div>
          <div class="kpi"><small>Capital de giro adicional</small><strong>${sinal(dN)}</strong><small>${hib ? 'híbrido' : 'por dentro'} com ${pct(s, 0)} de split, contra hoje sem split; custo de ${brl(Math.abs(dN * j))} por mês</small></div>
        </div>`;

        // 1. por dentro × híbrido
        const bi = hib ? 1 : 0;
        const linhas = [];
        const lin = (l, a, b, cls, best) => { linhas.push([l, a, b]); return `<tr class="${cls || ''}"><td>${l}</td><td class="num${best === 0 ? ' melhor' : ''}">${a}</td><td class="num${best === 1 ? ' melhor' : ''}">${b}</td></tr>`; };
        const rows = [];
        rows.push(lin('Valor faturado ao cliente', brl(r.R + r.stVIn), brl(r.gross + r.stVH)));
        if (r.stVIn > 0) rows.push(lin('do qual ICMS-ST retido do cliente e repassado ao estado (substituto)', brl(r.stVIn), brl(r.stVH), 'sub'));
        rows.push(lin('IBS/CBS destacado na nota', r.sub ? brl(r.debI) + ' (IBS)' : 'no DAS', brl(r.deb), 'sub'));
        rows.push(lin('Receita sem IBS/CBS', brl(r.R - r.debI), brl(r.N)));
        rows.push(lin('DAS', brl(r.dasIn), brl(r.dasH)));
        rows.push(lin('Alíquota efetiva do DAS sobre a base', pct(r.baseIn > 0 ? r.dasIn / r.baseIn : 0, 2), pct(r.baseH > 0 ? r.dasH / r.baseH : 0, 2), 'sub'));
        if (r.st > 0 && r.leg > 0) rows.push(lin('Redução do DAS pela receita com ICMS-ST', '−' + brl(r.stRedIn), '−' + brl(r.e * r.ie * r.leg * r.st * r.baseH), 'sub'));
        rows.push(lin('Créditos de IBS/CBS sobre compras', r.sub ? brl(r.credI) + ' (IBS)' : 'não aproveita', brl(r.cred)));
        if (r.tac > 0) rows.push(lin('do qual crédito presumido sobre frete de autônomo', r.sub ? brl(r.credI * (r.cred > 0 ? r.credTac / r.cred : 0)) + ' (IBS)' : 'não aproveita', brl(r.credTac), 'sub'));
        rows.push(lin(r.sub ? 'IBS (por dentro) e IBS/CBS (híbrido) a recolher' : (r.net >= 0 ? 'IBS/CBS a recolher' : 'Saldo credor de IBS/CBS'), r.sub ? brl(r.netI) : 'no DAS', (r.net < 0 && r.sub ? '−' : '') + brl(Math.abs(r.net))));
        if (r.sub) rows.push(lin(`${r.A.imp} fora do DAS (sublimite)`, brl(r.legIn), brl(r.legH)));
        if (r.isIn > 0 || r.isH > 0) rows.push(lin('Imposto Seletivo, fora do DAS e sem crédito', brl(r.isIn), brl(r.isH)));
        if (r.difal > 0) rows.push(lin('DIFAL e antecipação de ICMS nas compras, fora do DAS', brl(r.difal), brl(r.difal)));
        rows.push(lin('Carga total, líquida de créditos', brl(r.cargaIn), brl(r.cargaH)));
        rows.push(lin('Compras', brl(r.C), brl(r.C)));
        if (r.tac > 0) rows.push(lin('Fretes de transportadores autônomos', brl(r.tac), brl(r.tac)));
        rows.push(lin('Resultado após tributos e compras', brl(r.lucroIn), brl(r.lucroH), 'tot', bi));
        const tf = r.cli ? r.t / (1 + r.t) : 0;
        rows.push(lin('Crédito de IBS/CBS do cliente B2B, por R$ 100 pagos', r.cli ? n2(r.csCli * 100) + ' · ' + pct(r.csCli) : 'vedado', r.cli ? n2(tf * 100) + ' · ' + pct(tf) : 'vedado', 'sub'));
        if (r.goods) rows.push(lin(r.sub ? 'Crédito de ICMS do cliente (regime normal, sublimite)' : 'Crédito de ICMS do cliente (art. 23 da LC 123)', pct(r.cIc) + ' do preço', pct(r.cIc) + ' do valor sem IBS/CBS', 'sub'));
        rows.push(lin('Custo líquido do cliente B2B, por R$ 100 do preço atual', n2(100 * (1 - r.csCli - r.cIc)), n2(r.cli ? 100 * r.nB * (1 - r.cIc) : 100), 'sub'));
        let nota = `Faixa ${r.fx + 1} do Anexo ${r.ax}: alíquota efetiva de ${pct(r.e, 2)}, da qual ${pct(r.shr)} corresponde a CBS e IBS no ano simulado (${pct(r.cbsSh)} de CBS e ${pct(r.ibsSh)} de IBS, `
          + `${r.manual ? 'pelas parcelas informadas' : `estimados a partir de ${pct(r.pc)} de PIS/Cofins e ${pct(r.ie)} de ${r.A.imp} na proporção de ${pct(r.k, 0)}`}). Alíquota de IBS/CBS da operação: ${pct(r.t)}.`;
        if (r.cap) nota += ' Teto de 5% aplicado ao ISS remanescente.';
        if (i.regime !== 'padrao') nota += ` Regime da atividade: redução de ${pct(Math.min(i.redPct, 100) / 100, 0)} na alíquota, base de ${pct(r.bp)} da receita${r.redut > 0 ? ` depois de ${brl(r.redut)} de redutores` : ''}, crédito do cliente ${r.cli ? 'permitido' : 'vedado'}.`;
        if (r.fr !== null) {
          const e3 = Motor.efetiva('III', Math.max(i.rbt, 1)).e; const e5 = Motor.efetiva('V', Math.max(i.rbt, 1)).e; const falta = 0.28 * i.rbt - i.folha;
          nota += ` <strong>Fator r de ${pct(r.fr)}</strong>: tributação pelo Anexo ${r.ax}. ` + (falta > 0
            ? `Faltam ${brl(falta)} de folha em 12 meses para chegar a 28% e migrar para o Anexo III, o que reduziria a alíquota efetiva de ${pct(e5, 2)} para ${pct(e3, 2)} (${brl((e5 - e3) * r.R)} por mês de DAS).`
            : `Folga de ${brl(-falta)} de folha sobre os 28%. Abaixo disso a alíquota efetiva subiria de ${pct(e3, 2)} para ${pct(e5, 2)} (${brl((e5 - e3) * r.R)} por mês de DAS).`)
            + ' O fator r não muda com a opção pelo híbrido.';
        }

        // 2. desconto de equivalência
        const cConc = i.pConc * fatConc; const cSeu = i.pSeu * den; const pEq = cConc / den; const desc = i.pSeu > 0 ? 1 - pEq / i.pSeu : 0;
        const retIn = pEq * (1 - (r.baseIn > 0 ? r.dasIn / r.R : 0)); const nH = cConc / (1 - r.cIc); const retH = nH * (1 - (r.baseH > 0 ? r.dasH / r.baseH : 0));
        const kv = (a, b) => `<tr><td>${a}</td><td class="num">${b}</td></tr>`;
        const eqVenda = tabela('<th>Na venda</th><th class="num"></th>',
          kv('Custo líquido do cliente com o concorrente', brl(cConc)) + kv('Custo líquido do cliente com a empresa, por dentro', brl(cSeu))
          + kv('Preço de equivalência, por dentro', brl(pEq)) + kv(desc > 0 ? 'Desconto necessário sobre o preço atual' : 'Folga no preço atual', pct(Math.abs(desc)))
          + kv('O que sobra após o DAS, por dentro, no preço de equivalência', brl(retIn)) + kv('No híbrido, igualando o custo líquido do concorrente (antes dos créditos)', brl(retH)))
          + `<p class="u-mt-8">${desc > 0.0005 ? `<span class="etq etq-amarelo">Ajuste de ${pct(desc)}</span> Para o cliente que toma crédito, o preço precisa cair para ${brl(pEq)} ou a empresa precisa migrar para o híbrido.`
            : '<span class="etq etq-verde">Competitivo</span> O preço atual já entrega custo líquido igual ou menor que o do concorrente.'}</p>`;
        const cb = i.csSup / 100; const nReg = i.pFReg / (1 + r.tStd); const nSim = i.pFSim * (1 - cb); const pSimEq = nReg / (1 - cb); const dPedir = i.pFReg > 0 ? 1 - pSimEq / i.pFReg : 0;
        const pT = Math.min(i.tacCred, 99) / 100;
        const melhorH = nSim <= nReg ? 'do Simples' : 'do regime regular'; const melhorIn = i.pFSim <= i.pFReg ? 'do Simples' : 'do regime regular';
        const eqCompra = tabela('<th>Na compra</th><th class="num"></th>',
          kv('No híbrido: custo líquido do fornecedor regular', brl(nReg)) + kv('No híbrido: custo líquido do fornecedor do Simples', brl(nSim))
          + kv('Preço máximo a aceitar do fornecedor do Simples', brl(pSimEq)) + kv('Desconto de equivalência a pedir sobre o preço do regular', pct(dPedir))
          + kv('Frete de autônomo (PF ou MEI), no híbrido: custo líquido por R$ 1.000', brl(1000 * (1 - pT)))
          + kv('Desconto de equivalência do autônomo contra transportadora do regime regular', pct(1 - 1 / ((1 + r.tStd) * (1 - pT))))
          + kv('Por dentro: custo é o preço cheio, sem crédito', `${brl(i.pFReg)} × ${brl(i.pFSim)}`))
          + `<p class="u-mt-8">No híbrido compensa o fornecedor <strong>${melhorH}</strong>; por dentro, o <strong>${melhorIn}</strong>.${melhorH !== melhorIn ? ' <span class="etq etq-amarelo">A escolha muda com o regime</span>' : ''} Como optante do Simples, a empresa não aproveita crédito de ICMS em nenhum dos dois regimes.</p>`;

        // 3. capital de giro e fluxo de caixa
        const tr = (l, f, cls) => `<tr class="${cls || ''}"><td>${l}</td>${sc.map(f).map((v) => `<td class="num">${v}</td>`).join('')}</tr>`;
        const ncgHtml = tabela(`<th>Saldo médio</th>${sc.map((x) => `<th class="num">${x.n}</th>`).join('')}`,
          tr('Contas a receber', (x) => brl(x.rec)) + tr('Estoque', () => brl(est))
          + (stEst > 0 ? tr('do qual ICMS-ST antecipado na compra', () => brl(stEst), 'sub') : '')
          + (difEst > 0 ? tr('do qual DIFAL e antecipação pagos na entrada', () => brl(difEst), 'sub') : '')
          + tr('Fornecedores (financiam o giro)', () => '−' + brl(forn))
          + tr('Tributos a recolher (financiam o giro)', (x) => (x.tr >= 0 ? '−' : '+') + brl(Math.abs(x.tr)))
          + tr('Necessidade de capital de giro', (x) => brl(x.ncg), 'tot')
          + tr('Variação contra o cenário sem split', (x) => sinal(x.ncg - base), 'sub')
          + tr('Custo financeiro mensal da variação', (x) => sinal((x.ncg - base) * j), 'sub'));
        const flows = [
          { c: 'graf-s1', day: (r.R + r.stVIn - r.C - r.difal - r.tac) / 30, lump: taxIn, st: r.stVIn },
          { c: 'graf-s2', day: (r.R + r.stVIn - wIn - r.C - r.difal - r.tac) / 30, lump: taxIn - wIn, st: r.stVIn },
          { c: 'graf-s3', day: (r.gross + r.stVH - s * netPos - r.C - r.difal - r.tac) / 30, lump: fixH + (1 - s) * netPos, st: r.stVH },
        ];
        flows.forEach((f) => {
          f.p = [0];
          let c = 0;
          for (let d = 1; d <= 90; d++) { c += f.day; if (d % 30 === 20) c -= f.lump; if (SD > 5) { if (d % 30 === 10) c -= f.st; } else c -= f.st / 30; f.p.push(c); }
        });

        // 4. negociação
        const credTxt = r.cIc > 0 ? `${pct(r.csCli + r.cIc)} do que paga (${pct(r.csCli)} de IBS/CBS e ${pct(r.cIc)} de ICMS)` : `${pct(r.csCli)} do que paga`;
        const neg = [];
        const nl = (a, b, c) => neg.push(c === undefined ? `<tr><td><strong>${a}</strong></td><td colspan="2">${b}</td></tr>` : `<tr><td><strong>${a}</strong></td><td>${b}</td><td>${c}</td></tr>`);
        if (r.cli) {
          nl('Cliente do regime regular ou híbrido', `Ele se credita de só ${credTxt}. Contra um concorrente do regime regular com o mesmo preço, espere pedido de desconto de até ${pct(eq)}. Abaixo disso a empresa ainda ganha a disputa.`,
            `Ele se credita de ${pct(tf)} do valor da nota em IBS/CBS${r.cIc > 0 ? `, e o crédito de ICMS de ${pct(r.cIc)} continua igual, porque o ICMS segue no DAS` : ''}. Negocie o preço sem imposto: IBS/CBS é repasse que volta ao cliente como crédito. No split, ele paga o imposto direto ao fisco.`);
        } else {
          nl('Cliente do regime regular ou híbrido', `O crédito de IBS/CBS é vedado ao adquirente neste regime específico, venha a nota de optante por dentro, do híbrido ou do regime regular. A disputa é pelo preço final, e no híbrido os ${pct(r.t)} destacados saem da margem.`);
        }
        nl('Consumidor final, cliente do Simples por dentro, isento', `Ninguém toma crédito; vale o preço final. A carga de ${pct(r.R > 0 ? r.cargaIn / r.R : 0, 2)} da receita tende a ser a vantagem.`,
          `Os ${pct(r.t)} destacados viram custo para o cliente. Mantendo o preço final, a receita líquida cai para ${pct(1 / (1 + r.t))} do preço. Quanto maior essa fatia, pior o híbrido.`);
        nl('Fornecedor do regime regular ou híbrido', `O IBS/CBS destacado é custo integral. Compare preços cheios e pressione por preço final: a empresa não aproveita os ${pct(r.tStd / (1 + r.tStd))} de imposto embutidos.`,
          `Crédito integral de ${pct(r.tStd / (1 + r.tStd))} do valor pago, liberado quando o imposto for pago (no split, no ato). Compare preços sem imposto e prefira fornecedores com split para não atrasar o crédito.`);
        nl('Fornecedor do Simples por dentro', 'Sem efeito de crédito. Tende a ser o fornecedor mais barato no preço cheio.',
          `Crédito de só ${pct(cb)} do preço. Peça desconto de equivalência de ${pct(1 - 1 / ((1 + r.tStd) * (1 - cb)))} sobre o preço do concorrente regular, ou que ele avalie migrar para o híbrido.`);
        nl('Transportador autônomo de cargas (PF ou MEI)', `O frete é custo cheio: o crédito presumido do art. 169 da LC 214 não vale para optante por dentro. Escolha entre autônomo e transportadora só pelo preço final.${r.csCli > 0 ? ` O cliente do regime regular pode contratar o autônomo direto e tomar ${pct(pT)} de crédito presumido, contra os ${pct(r.csCli)} que a empresa transfere.` : ''}`,
          `Crédito presumido de ${pct(pT)} do frete${r.credTac > 0 ? ` (${brl(r.credTac)} por mês)` : ''}, contra ${pct(r.tStd / (1 + r.tStd))} numa transportadora do regime regular e ${pct(cb)} numa do Simples por dentro. O autônomo empata com a transportadora regular se cobrar até ${pct(1 - 1 / ((1 + r.tStd) * (1 - pT)))} menos. O crédito é de quem contrata e paga o frete: formalize a contratação e o pagamento em nome da empresa.`);
        nl('Produtos com substituição tributária', 'Na receita com ICMS-ST o cliente não tem o crédito do art. 23 e o ICMS já veio embutido na compra, nos dois regimes. A ST encolhe junto com o ICMS de 2029 a 2032 e acaba em 2033: preveja a revisão de preços de compra e a liberação do capital hoje preso no estoque.');
        nl('Vendas em que a empresa é substituta tributária', 'O ICMS-ST é cobrado do cliente por fora do preço e repassado ao estado: não é receita, mas alonga o contas a receber. Destaque-o à parte na proposta e negocie prazo compatível com o vencimento da guia, que depende do estado de destino e pode ser na própria saída (GNRE). O cliente não tem crédito do art. 23 nessas operações. Acaba em 2033.');
        nl('Compras interestaduais com DIFAL ou antecipação', `O diferencial é custo, pago na entrada e sem crédito, nos dois regimes. Compare fornecedores de fora do Pará pelo preço mais o diferencial${r.difal > 0 ? ` (hoje ${brl(r.difal)} por mês)` : ''} e reveja a escolha a cada ano: ele cai junto com o ICMS de 2029 a 2032 e some em 2033.`);
        nl('Produtos com Imposto Seletivo', 'O IS é pago fora do DAS, não gera crédito para ninguém e entra na base do IBS/CBS. É custo igual nos dois regimes: negocie como componente de preço, não como imposto recuperável.');
        if (r.sub) nl('Acima do sublimite', `O IBS já é apurado por fora nos dois cenários, com destaque e crédito integrais. A decisão pelo híbrido passa a envolver só a CBS, e a diferença de crédito para o cliente fica em ${pct(Math.max(tf - r.cs, 0))} do preço.`);
        nl('Contratos de longo prazo', 'Inclua cláusula de revisão de preço por mudança de regime de qualquer das partes e pela evolução das alíquotas até 2033. A opção pelo regime regular é semestral: alinhe a vigência dos preços às janelas de opção.');

        res.innerHTML = `<div class="card"><div class="card-cab"><h2>Resultado mensal</h2><div class="acoes">${Hub.relatorio.botoes()}</div></div>
            ${Hub.empresas.faixaResultado(emp.empresa())}
            ${kpis}
            ${w.length ? `<div class="aviso"><ul>${w.map((x) => `<li>${esc(x)}</li>`).join('')}</ul></div>` : ''}
          </div>
          <div class="card"><h3>1 · Por dentro do DAS ou regime híbrido</h3>
            <p class="sutil">No híbrido a empresa continua no Simples para IRPJ, CSLL e CPP, mas apura IBS e CBS pelo regime regular: destaca a alíquota cheia, transfere crédito integral ao cliente e toma crédito das próprias compras.</p>
            ${tabela('<th>Por mês</th><th class="num">IBS/CBS por dentro</th><th class="num">Regime híbrido</th>', rows.join(''))}
            <div class="memoria">${nota}</div>
          </div>
          <div class="card"><h3>2 · Desconto de equivalência</h3>
            <p class="sutil">Desconto que iguala o custo líquido do comprador (preço menos créditos de IBS/CBS e, na transição, de ICMS) entre um fornecedor do Simples por dentro e um do regime regular.</p>
            <div class="grade g2"><div>${eqVenda}</div><div>${eqCompra}</div></div>
            <div class="memoria">Desconto de equivalência = 1 − [(1 − ICMS do concorrente) ÷ (1 + alíquota IBS/CBS)] ÷ (1 − créditos transferidos). Com IBS/CBS de <strong>${pct(r.t)}</strong>,
              ICMS do concorrente de <strong>${pct(icmsEff)}</strong> e créditos da empresa de <strong>${pct(r.csCli + r.cIc)}</strong> do preço (${pct(r.csCli)} de IBS/CBS e ${pct(r.cIc)} de ICMS), o resultado é <strong>${pct(eq)}</strong>.</div>
          </div>
          <div class="card"><h3>3 · Capital de giro e fluxo de caixa</h3>
            <p class="sutil">Com o split payment o IBS/CBS é retido na liquidação financeira: o imposto deixa de ficar no caixa até o vencimento. No híbrido a nota fica maior (preço + imposto destacado), o que também aumenta as contas a receber.</p>
            ${ncgHtml}
            <h4 class="u-mt-14">Saldo de caixa acumulado em 90 dias</h4>
            <p class="sutil">Entradas menos compras e tributos, em regime de cruzeiro. Os degraus são os vencimentos no dia 20.</p>
            ${grafico(flows)}
            <div class="graf-legenda"><span><i class="graf-s1"></i>Por dentro, sem split</span><span><i class="graf-s2"></i>Por dentro, com split</span><span><i class="graf-s3"></i>Híbrido, com split</span></div>
          </div>
          <div class="card"><h3>4 · Negociação conforme o regime de cada parte</h3>
            <p class="sutil">Argumentos e limites de preço calculados com as premissas atuais.</p>
            ${tabela('<th>Contraparte</th><th>Se a empresa está por dentro</th><th>Se a empresa está no híbrido</th>', neg.join(''), 'tab-texto')}
          </div>
          <div class="info-caixa"><strong>Premissas, limites e prazos</strong><ul>
            <li><strong>Alíquotas.</strong> A CBS vem do seletor CBS do topo (em 2027 e 2028, a referência menos 0,1 ponto, com IBS de 0,1%). O IBS pleno é estimativa. De 2029 a 2032 o simulador aplica 10%, 20%, 30% e 40% do IBS pleno e reduz ICMS e ISS na mesma proporção.</li>
            <li><strong>Simples por dentro.</strong> Alíquota efetiva e partilha pelos Anexos I a V da LC 123/2006: a parcela de PIS/Cofins vira CBS e a de ICMS/ISS vira IBS na proporção da transição. Os anexos alterados pela LC 214/2025 podem trazer percentuais diferentes: informe as parcelas do PGDAS-D para precisão.</li>
            <li><strong>Sublimite.</strong> Acima de R$ 3,6 milhões, IBS, ICMS e ISS saem do DAS (LC 123, art. 13-A). O IBS é calculado pela alíquota regular com crédito das compras; o ICMS/ISS remanescente usa o percentual líquido informado.</li>
            <li><strong>Fator r.</strong> Folha de 12 meses ÷ receita de 12 meses: a partir de 28%, Anexo III; abaixo, Anexo V.</li>
            <li><strong>Substituição tributária.</strong> Empresa substituída: a receita com ST não paga a parcela de ICMS no DAS nem gera crédito do art. 23. O ICMS-ST das compras aparece no estoque. Vale só nos Anexos I e II e some em 2033.</li>
            <li><strong>Substituto tributário.</strong> ICMS-ST = receita com ST × [(1 + MVA) × alíquota interna do destino − alíquota do ICMS próprio], reduzido na transição; cobrado por fora do preço e repassado, sem efeito no resultado.</li>
            <li><strong>Imposto Seletivo.</strong> Pago fora do DAS, por dentro do preço atual, sem crédito e integrando a base do IBS/CBS; excluído da base do DAS, por premissa. Informe a alíquota do produto.</li>
            <li><strong>Crédito de ICMS do art. 23.</strong> O cliente não optante que compra para revenda ou industrialização se credita do ICMS pago no DAS (alíquota efetiva × parcela de ICMS), reduzido na transição.</li>
            <li><strong>Crédito de IBS/CBS.</strong> Quem compra de optante por dentro se credita apenas do IBS/CBS pago no DAS (LC 214/2025, art. 47, § 9º). Frete de autônomo: crédito presumido só para quem está no regime regular (art. 169).</li>
            <li><strong>Híbrido.</strong> DAS sobre a receita sem IBS/CBS, com a mesma alíquota efetiva menos as parcelas de CBS e IBS. Saldo credor tratado como ressarcido em 60 dias. Custos de conformidade do regime regular não incluídos.</li>
            <li><strong>Regimes diferenciados e específicos.</strong> Bares e restaurantes e hotelaria: redução de 40% e crédito vedado ao adquirente (LC 214/2025, arts. 275, 276, 281 e 283). Imóveis: redução de 50% na venda e 70% na locação (art. 261), depois dos redutores informados.</li>
            <li><strong>Teto do ISS.</strong> Nos Anexos III, IV e V, quando alíquota efetiva × parcela de ISS passa de 5%, o ISS fica em 5% e o excedente vai aos tributos federais; vale só para o ISS que resta no DAS.</li>
            <li><strong>DIFAL e antecipação.</strong> Compras interestaduais × diferencial, pago na entrada, fora do DAS e sem crédito, nos dois regimes; cai com o ICMS até 2032. O DIFAL nas vendas a consumidor final de outro estado não está incluído.</li>
            <li><strong>Não modelados.</strong> Serviços financeiros, planos de saúde, cooperativas, ISS fixo ou retido na fonte.</li>
            <li><strong>Opção pelo regime regular.</strong> Semestral, com prazos próprios: confira as janelas vigentes no Portal do Simples Nacional antes de decidir.</li>
          </ul></div>`;

        ultimo = { i, r, linhas, eq, be, dN, sc };
        Hub.relatorio.ligar(res, montarRelatorio);
      }

      async function montarRelatorio() {
        const { i, r, linhas, eq, be, dN } = ultimo;
        const texto = (h) => String(h).replace(/<[^>]+>/g, '');
        return {
          titulo: 'Simulador da reforma no Simples Nacional', arquivo: 'reforma-simples-dentro-hibrido',
          empresa: await emp.linhasRelatorio(),
          resumo: [
            ['Ano simulado', (ANOS.find((a) => a[0] === i.ano) || [, i.ano])[1]],
            ['Anexo e faixa', `Anexo ${r.ax} · ${r.fx + 1}ª faixa · alíquota efetiva ${pct(r.e, 2)}`],
            ['RBT12 / faturamento mensal', `${brl(i.rbt)} / ${brl(i.fat)}`],
            ['Vendas a clientes com crédito', fmt.pct(i.b2b)],
            ['CBS do ano / IBS pleno estimado', `${fmt.pct(i.cbsAno)} / ${fmt.pct(i.ibs)}`],
            ['Alíquota de IBS/CBS da operação', pct(r.t)],
            ['Regime mais vantajoso', Math.abs(r.dif) < 1 ? 'Empate' : r.dif > 0 ? 'Híbrido' : 'Por dentro do DAS'],
            ['Diferença de resultado', `${brl(Math.abs(r.dif))} por mês (${brl(Math.abs(r.dif) * 12)} ao ano)`],
            ['Ponto de virada (vendas B2B)', be],
            ['Desconto de equivalência', pct(eq)],
            ['Capital de giro adicional com split', sinal(dN)],
          ],
          colunas: [{ titulo: 'Por mês', tipo: 'texto', largura: 52 }, { titulo: 'IBS/CBS por dentro', tipo: 'texto', largura: 22 }, { titulo: 'Regime híbrido', tipo: 'texto', largura: 22 }],
          linhas: linhas.map((l) => l.map(texto)),
          observacoes: [
            'Simulação feita pelo Hub Fiscal com as premissas informadas; não usa a calculadora oficial e não substitui a apuração.',
            `CBS: ${Hub.cenarioCbs.descricao()}. IBS pleno é estimativa.`,
            r.manual ? 'Parcelas de CBS e IBS do DAS informadas pelo usuário.' : 'Parcelas de CBS e IBS do DAS estimadas pela partilha dos anexos anteriores à reforma.',
          ],
        };
      }

      function recalcular() {
        if (!res.isConnected) return; // recálculo agendado depois que o usuário saiu da tela
        const i = ler();
        mostrarConforme(i);
        desenhar(i);
        gravar();
      }

      // ---- empresa da simulação: anexo e parcelas do DAS do cadastro (as do período atual, só para 2027–2028)
      function anexoEfetivo() {
        const a = campo('anexo').value;
        if (a !== 'R') return a;
        const rbt = Math.max(numBr(campo('rbt').value) || 0, 1);
        return (numBr(campo('folha').value) || 0) / rbt >= 0.28 ? 'III' : 'V';
      }
      function aplicarParcelas() {
        const e = emp && emp.empresa();
        const pr = e && e.aliquotasSimples && e.aliquotasSimples[anexoEfetivo()];
        ['pCbs', 'pIbs'].forEach((k) => {
          const c = campo(k);
          const v = pr && (k === 'pCbs' ? pr.cbs : pr.ibs);
          if (campo('ano').value === '2027' && v !== undefined && v !== null && v !== '') Hub.empresas.definir(c, String(v).replace('.', ','));
          else if (c.dataset.daEmpresa) { c.value = ''; Hub.empresas.desmarcar(c.parentElement); }
        });
      }
      function aplicarEmpresa(e) {
        if (!e) { recalcular(); return {}; }
        const usadas = [];
        const anexos = Object.keys(e.aliquotasSimples || {});
        if (anexos.length === 1 && Hub.empresas.definir(campo('anexo'), anexos[0])) usadas.push('Anexo ' + anexos[0]);
        aplicarParcelas();
        if (campo('pCbs').dataset.daEmpresa) usadas.push('parcelas de CBS e IBS do DAS (2027–2028)');
        let aviso = '';
        if (e.regime && !Hub.empresas.ehSimples(e)) aviso = 'O simulador é para optantes do Simples Nacional; esta empresa está cadastrada como ' + esc(Hub.empresas.regimeTexto(e)) + '.';
        recalcular();
        return { usadas, aviso };
      }
      const emp = Hub.empresas.seletor(el.querySelector('[data-empresa]'), { raiz: el, aoMudar: aplicarEmpresa });

      // ---- eventos
      preencher(lerSalvo());
      const agendar = Hub.debounce(recalcular, 200);
      raiz.addEventListener('input', (ev) => {
        const n = ev.target.name;
        if (!n) return;
        if (n === 'regime') {
          const p = Motor.PRESETS[ev.target.value];
          if (p) { campo('redPct').value = p[0]; campo('basePct').value = p[1]; campo('cliCred').value = p[2]; }
        } else if (n === 'redPct' || n === 'basePct' || n === 'cliCred') campo('regime').value = 'custom';
        if (n === 'ano' || n === 'anexo' || n === 'folha' || n === 'rbt') aplicarParcelas();
        agendar();
      });
      el.querySelector('[data-restaurar]').onclick = () => {
        preencher(PADRAO);
        aplicarParcelas();
        recalcular();
      };
      Hub.cenarioCbs.aoMudar(res, recalcular);
      Hub.cenarioCbs.pronto.then(() => { if (res.isConnected) recalcular(); });
      recalcular();
    },
  });
})();
