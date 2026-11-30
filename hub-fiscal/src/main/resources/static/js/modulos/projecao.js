/*
 * Simulador Regime Regular → Projeção e estudo comparativo.
 * 1) Arquivos: SPED (EFD ICMS/IPI e Contribuições), XMLs/ZIP de entradas e saídas, ECD, ECF e balancetes/DRE em PDF.
 * 2) Revisão: apurações do período, contas do balancete que geram crédito, estoque (art. 381), ajustes e cenários.
 * 3) Resultado: IBS/CBS de cada cenário calculados pela calculadora oficial, mês a mês, com o estudo em PDF e a planilha.
 * Sem estilos inline (a CSP só aceita os arquivos .css do hub).
 */
'use strict';

(() => {
  const { esc, fmt, comp } = Hub;
  const DOCUMENTOS = [['91', 'NFS-e (91)'], ['55', 'NF-e (55)'], ['57', 'CT-e (57)'], ['62', 'NFCom (62)'], ['66', 'NF3e (66)']];
  const MESES = ['janeiro', 'fevereiro', 'março', 'abril', 'maio', 'junho', 'julho', 'agosto', 'setembro', 'outubro', 'novembro', 'dezembro'];
  const INCIDENCIA = {
    1: 'PIS/Cofins não cumulativo (Lucro Real)',
    2: 'PIS/Cofins cumulativo (em regra, Lucro Presumido)',
    3: 'PIS/Cofins cumulativo e não cumulativo',
  };
  const CHAVE_IMPORTACAO = 'hub.projecao.importacao';
  const CHAVE_RESULTADO = 'hub.projecao.resultado';
  const lerSessao = (k) => { try { return sessionStorage.getItem(k); } catch { return null; } };
  const gravarSessao = (k, v) => { try { if (v) sessionStorage.setItem(k, v); else sessionStorage.removeItem(k); } catch { /* sem armazenamento */ } };
  const novaTarefa = () => (window.crypto && crypto.randomUUID ? crypto.randomUUID()
    : Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 12));
  const nomeMes = (aaaaMm) => { const m = Number(String(aaaaMm).substring(5, 7)); return m ? `${MESES[m - 1]}/${String(aaaaMm).substring(0, 4)}` : aaaaMm; };
  const valorCampo = (v) => (v === null || v === undefined ? '' : fmt.valor(v));
  /**
   * Linha embaixo do mês com a composição do ICMS lido do SPED (próprio, ST, DIFAL/FCP) e, com saldo credor, a apuração
   * do E110 que explica o ICMS próprio zerado. Linha própria (colspan) para não alargar a coluna do campo.
   */
  function detalheIcms(m) {
    const linha = (t) => `<tr class="linha-nota"><td colspan="8"><div class="proj-nota">ICMS de ${esc(nomeMes(m.mes))}: ${esc(t)}</div></td></tr>`;
    if (m.icms === null || m.icms === undefined) return linha('sem a EFD ICMS/IPI do mês – digite o valor se houver.');
    const partes = [['próprio', m.icmsProprio], ['ST', m.icmsSt], ['DIFAL/FCP', m.icmsDifal]]
      .filter(([, v]) => Number(v || 0) !== 0).map(([t, v]) => `${t} ${fmt.valor(v)}`);
    const textos = [];
    if (Number(m.icmsSaldoCredor || 0) > 0) {
      // ICMS próprio zerado: a apuração do E110 mostra que o zero não é erro de leitura
      textos.push(`apuração própria: débitos ${fmt.valor(m.icmsDebitos)} − créditos e ajustes ${fmt.valor(m.icmsCreditos)}`
        + (Number(m.icmsSaldoAnterior || 0) > 0 ? ` − saldo credor anterior ${fmt.valor(m.icmsSaldoAnterior)}` : '')
        + ` = saldo credor de ${fmt.valor(m.icmsSaldoCredor)} (nada a recolher)`);
    }
    if (partes.length > 1 || (partes.length === 1 && textos.length)) textos.push(`a recolher: ${partes.join(' + ')}`);
    return textos.length ? linha(textos.join(' · ')) : '';
  }

  /** Acompanha o andamento no servidor enquanto a requisição não responde; devolve a função que para. */
  function acompanhar(tarefa, st, barra) {
    let ativo = true;
    const consultar = async () => {
      if (!ativo) return;
      const r = await Hub.api.get(`/hub/lote/andamento/${encodeURIComponent(tarefa)}`);
      if (!ativo) return;
      if (r.ok && r.data && r.data.etapa) {
        st.textContent = r.data.total ? `${r.data.etapa}: ${fmt.num(r.data.feitos)} de ${fmt.num(r.data.total)}` : `${r.data.etapa}...`;
        if (r.data.total) barra.firstElementChild.style.width = Math.round((r.data.feitos / r.data.total) * 100) + '%';
      }
      setTimeout(consultar, 1000);
    };
    setTimeout(consultar, 500);
    return () => { ativo = false; };
  }

  // ------------------------------------------------------------------ tela

  function render(el) {
    el.innerHTML = `<div class="info-caixa">Projete quanto a empresa pagaria de IBS e CBS a partir do movimento real: envie as escriturações
        e as notas, revise as apurações, as despesas que geram crédito e o estoque, e calcule os cenários.
        <strong>Todo IBS e CBS é calculado pela calculadora oficial da Receita</strong>; o hub só lê os arquivos e soma os resultados.</div>
      <div class="card"><div class="card-cab"><h3>1. Arquivos da empresa</h3></div>
        <div data-up></div>
        <div class="linha u-mt-14"><button class="btn" type="button" data-ler disabled>Ler arquivos</button>
          <span class="sutil" data-st role="status" aria-live="polite"></span></div>
        <div class="progresso" hidden><div></div></div>
      </div>
      <div data-revisao></div><div data-resultado></div>`;
    const up = comp.upload(el.querySelector('[data-up]'), {
      aceita: '.txt,.xml,.zip,.pdf,.TXT,.XML,.ZIP,.PDF',
      titulo: 'Arraste os arquivos aqui ou clique para selecionar',
      dica: 'EFD ICMS/IPI e EFD Contribuições (.txt) de cada mês, XMLs de entrada e saída (soltos ou em ZIP), ECD, ECF e balancete/DRE em PDF do sistema contábil.',
      aoMudar: (fs) => { el.querySelector('[data-ler]').disabled = !fs.length; },
    });
    const st = el.querySelector('[data-st]');
    const barra = el.querySelector('.progresso');
    const revisao = el.querySelector('[data-revisao]');
    const resultado = el.querySelector('[data-resultado]');

    el.querySelector('[data-ler]').onclick = async (e) => {
      const btn = e.currentTarget;
      const fd = new FormData();
      up.arquivos().forEach((f) => fd.append('arquivos', f, f.name));
      btn.disabled = true;
      barra.hidden = false;
      barra.firstElementChild.style.width = '0';
      st.textContent = 'Enviando arquivos...';
      revisao.innerHTML = '';
      resultado.innerHTML = '';
      const tarefa = novaTarefa();
      let parar = () => {};
      const r = await comp.enviarComProgresso(`/hub/projecao/importar?tarefa=${encodeURIComponent(tarefa)}`, fd, (p) => {
        barra.firstElementChild.style.width = Math.round(p * 100) + '%';
        if (p >= 1) { st.textContent = 'Lendo e agregando o movimento...'; barra.firstElementChild.style.width = '0'; parar = acompanhar(tarefa, st, barra); }
      });
      parar();
      btn.disabled = !up.arquivos().length;
      barra.hidden = true;
      st.textContent = '';
      if (!r.ok) { revisao.innerHTML = Hub.problema(r, 'Não foi possível ler os arquivos'); return; }
      gravarSessao(CHAVE_IMPORTACAO, r.data.id);
      gravarSessao(CHAVE_RESULTADO, null);
      mostrarRevisao(revisao, resultado, r.data);
    };

    // reabre a última projeção desta aba do navegador (resultados ficam algumas horas no servidor)
    const idImp = lerSessao(CHAVE_IMPORTACAO);
    if (idImp) {
      (async () => {
        const r = await Hub.api.get('/hub/projecao/' + encodeURIComponent(idImp));
        if (!r.ok) { gravarSessao(CHAVE_IMPORTACAO, null); return; }
        if (revisao.innerHTML) return; // um envio novo já começou
        mostrarRevisao(revisao, resultado, r.data, true);
        const idRes = lerSessao(CHAVE_RESULTADO);
        if (idRes) {
          const rr = await Hub.api.get('/hub/projecao/resultado/' + encodeURIComponent(idRes));
          if (rr.ok) mostrarResultado(resultado, rr.data); else gravarSessao(CHAVE_RESULTADO, null);
        }
      })();
    }
  }

  // ------------------------------------------------------------------ revisão

  async function mostrarRevisao(alvo, resultado, d, reaberta) {
    const contasDespesa = d.contas.filter((c) => c.tipo === 'DESPESA');
    const estoqueInicial = d.estoques.length ? d.estoques[0].valor : null;
    const pctPadrao = d.incidencia === '2' ? '3,65' : '9,25';
    alvo.innerHTML = `<div class="card"><div class="card-cab"><h3>2. Revisão antes de calcular</h3>
        ${reaberta ? `<span class="sutil">Leitura anterior desta aba (${esc(d.geradoEm || '')}). Envie os arquivos de novo para atualizar.</span>` : ''}</div>
      <p><strong>${esc(d.empresa.nome || 'Empresa')}</strong> · CNPJ ${esc(fmt.cnpj(d.empresa.cnpj))}
        ${d.incidencia ? ` · ${esc(INCIDENCIA[d.incidencia] || d.incidencia)}` : ''}
        <span class="sutil"> · ${fmt.num(d.documentosXml)} XML(s), ${fmt.num(d.lancamentosSped)} lançamento(s) do SPED, ${fmt.num(d.grupos)} grupo(s) para a calculadora</span></p>
      ${(d.avisos || []).length ? `<div class="aviso"><ul>${d.avisos.map((a) => `<li>${esc(a)}</li>`).join('')}</ul></div>` : ''}
      ${!d.temMovimento ? '<div class="erro-caixa">Nenhuma venda foi lida: envie a EFD ICMS/IPI ou os XMLs de saída para projetar o débito.</div>' : ''}
      <h4 class="u-m-14-0-6">Município da empresa (local das operações)</h4><div data-loc></div>

      <h4 class="u-m-14-0-6">Movimento e tributos atuais por mês</h4>
      <p class="sutil u-m-0-0-12">Valores das operações lidos das notas (com ICMS). PIS e Cofins vêm da EFD Contribuições (M200/M600); o ICMS a recolher
        vem da EFD ICMS/IPI: próprio com débitos especiais (E110), ST (E210) e DIFAL/FCP (E310). Confira e corrija se precisar – é a carga atual da comparação.</p>
      ${d.meses.some((m) => Number(m.icmsSaldoCredor || 0) > 0) ? `<div class="aviso">Há mês com ICMS próprio zerado por saldo credor (apuração embaixo do valor).
        Se a empresa paga ICMS por guia fora da apuração – antecipação na entrada, por exemplo – digite no campo o valor pago no mês.
        O ICMS entra igual na carga atual e na do cenário: muda o total do estudo, não a diferença.</div>` : ''}
      <div class="tabela-wrap u-maxh-none"><table class="tab tab-proj"><thead><tr><th>Mês</th><th class="num">Vendas</th><th class="num">Devoluções</th>
        <th class="num">Compras</th><th class="num">Compras do Simples</th><th class="col-campo">PIS</th><th class="col-campo">Cofins</th><th class="col-campo">ICMS</th></tr></thead><tbody>
        ${d.meses.map((m) => `<tr data-mes="${esc(m.mes)}"><td>${esc(nomeMes(m.mes))}</td>
          <td class="num">${fmt.valor(m.vendas)}</td><td class="num">${fmt.valor(m.devolucoesVenda)}</td><td class="num">${fmt.valor(m.compras)}</td>
          <td class="num">${fmt.valor(m.comprasSimples)}</td>
          <td class="col-campo"><input class="inp-valor" data-ap="pis" value="${valorCampo(m.pis)}" aria-label="PIS de ${esc(nomeMes(m.mes))}"></td>
          <td class="col-campo"><input class="inp-valor" data-ap="cofins" value="${valorCampo(m.cofins)}" aria-label="Cofins de ${esc(nomeMes(m.mes))}"></td>
          <td class="col-campo"><input class="inp-valor" data-ap="icms" value="${valorCampo(m.icms)}" aria-label="ICMS de ${esc(nomeMes(m.mes))}"></td></tr>
          ${detalheIcms(m)}`).join('')}
      </tbody></table></div>

      <h4 class="u-m-14-0-6">Despesas do balancete que geram crédito</h4>
      ${contasDespesa.length ? `<p class="sutil u-m-0-0-12">Marque só as despesas cujas notas <strong>não</strong> foram enviadas (aluguel, serviços, energia sem a conta no SPED...).
          A sugestão vem do nome da conta; folha, tributos, despesas financeiras e depreciação não geram crédito.</p>
        <div class="tabela-wrap u-maxh-60vh"><table class="tab tab-proj"><thead><tr><th>Crédito</th><th>Conta</th><th>Descrição</th><th class="num">Valor no período</th>
          <th>Categoria sugerida</th><th>cClassTrib</th><th>Documento</th></tr></thead><tbody>
          ${contasDespesa.map((c) => `<tr data-conta="${c.indice}"${c.sintetica ? ' class="linha-sintetica"' : ''}>
            <td><input type="checkbox" data-cred ${c.geraCredito ? 'checked' : ''} aria-label="Gera crédito: ${esc(c.descricao)}"></td>
            <td><code>${esc(c.codigo || '')}</code></td>
            <td>${esc(c.descricao)}<div class="proj-nota">${esc(c.origem || '')}</div>${c.nota ? `<div class="proj-nota">${esc(c.nota)}</div>` : ''}</td>
            <td class="num">${fmt.valor(c.total)}<div class="proj-nota">${esc(c.criterio || '')}</div></td>
            <td>${esc(c.categoria || '–')}</td>
            <td><input class="inp-cct" data-cct value="000001" maxlength="6" inputmode="numeric" aria-label="cClassTrib de ${esc(c.descricao)}"></td>
            <td><select class="sel-peq" data-mod aria-label="Documento de ${esc(c.descricao)}">${DOCUMENTOS.map(([v, t]) => `<option value="${v}" ${String(c.modelo) === v ? 'selected' : ''}>${t}</option>`).join('')}</select></td></tr>`).join('')}
        </tbody></table></div>`
        : '<p class="sutil">Nenhuma conta de despesa foi lida. Envie a ECD, a ECF ou o balancete/DRE em PDF para incluir aluguel, serviços e outras despesas no crédito.</p>'}

      <h4 class="u-m-14-0-6">Crédito presumido do estoque (LC 214/2025, art. 381)</h4>
      <div class="grade g4">
        ${comp.campo('Estoque na abertura de 2027 (R$)', `<input data-est-valor value="${valorCampo(estoqueInicial)}" placeholder="0,00">`,
          d.estoques.length ? 'Sugerido do inventário/contabilidade: escolha abaixo ou digite o valor esperado em 31/12/2026.' : 'Informe o valor do estoque (inventário).')}
        ${comp.campo('Percentual do crédito (%)', `<input data-est-pct value="${pctPadrao}">`,
          'Confirme na lei o percentual do regime da empresa. Sugestão: 9,25% (não cumulativo) ou 3,65% (cumulativo).')}
        ${comp.campo('Parcelas', '<input data-est-parc value="12" inputmode="numeric">')}
        ${comp.campo('Primeira parcela em', `<select data-est-mes>${MESES.map((m, i) => `<option value="${i + 1}" ${i === 1 ? 'selected' : ''}>${m}</option>`).join('')}</select>`)}
      </div>
      ${d.estoques.length ? `<div class="acoes u-mt-8">${d.estoques.map((x, i) => `<button class="btn btn-sec btn-peq" type="button" data-est-sug="${i}">${esc(x.origem)}: ${fmt.moeda(x.valor)}</button>`).join('')}</div>` : ''}
      <div class="aviso">O percentual do crédito presumido do estoque depende do regime da empresa e deve ser confirmado na LC 214/2025 (art. 381)
        ${d.incidencia === '2' ? ' – a EFD Contribuições indica regime cumulativo; o estudo de referência usou 9,25% (alíquotas do não cumulativo)' : ''}.
        O crédito só se aplica aos cenários de 2027 em diante.</div>

      <h4 class="u-m-14-0-6">Ajustes e cenários</h4>
      <div class="grade g4">
        ${comp.campo('Crescimento das vendas (%)', '<input data-aj-vendas placeholder="0">', 'Vazio = repetir o histórico.')}
        ${comp.campo('Crescimento das compras e despesas (%)', '<input data-aj-compras placeholder="0">')}
      </div>
      <div data-cenarios class="u-mt-12"><div class="carregando"><div class="giro"></div>Carregando os cenários...</div></div>
      <div class="linha u-mt-14"><button class="btn" type="button" data-calc>Calcular na calculadora oficial</button>
        <span class="sutil" data-st-calc role="status" aria-live="polite"></span></div>
      <div class="progresso" data-barra-calc hidden><div></div></div>
      <details class="u-mt-12"><summary>Arquivos lidos (${Object.keys(d.arquivos || {}).length})</summary><ul>
        ${Object.entries(d.arquivos || {}).map(([k, v]) => `<li><code>${esc(k)}</code> – ${esc(v)}</li>`).join('')}</ul></details>
      ${Object.keys(d.foraPorCfop || {}).length ? `<details><summary>Fora da projeção (remessas, transferências, bonificações...)</summary><ul>
        ${Object.entries(d.foraPorCfop).map(([k, v]) => `<li>CFOP ${esc(k)}: ${fmt.moeda(v)}</li>`).join('')}</ul></details>` : ''}
    </div>`;

    const loc = comp.seletorMunicipio(alvo.querySelector('[data-loc]'), { uf: d.empresa.uf || 'SP', municipio: d.empresa.municipio });
    alvo.querySelectorAll('[data-est-sug]').forEach((b) => {
      b.onclick = () => { alvo.querySelector('[data-est-valor]').value = fmt.valor(d.estoques[Number(b.dataset.estSug)].valor); };
    });

    // cenários: alíquota de teste (2026) e o do servidor (TCU 11,3% em 2027), com alíquotas editáveis
    const rc = await Hub.api.get('/hub/projecao/cenarios');
    const caixaCen = alvo.querySelector('[data-cenarios]');
    const cenarios = rc.ok ? rc.data : [];
    caixaCen.innerHTML = cenarios.map((c, i) => `<div class="proj-cenario" data-cen="${i}">
        <label class="check"><input type="checkbox" data-cen-usar checked> <strong>${esc(c.rotulo)}</strong></label>
        ${c.ano >= 2027 ? `<div class="grade g4 u-mt-8">
          ${comp.campo('CBS (%)', `<input data-cen-cbs value="${valorCampo(c.cbs)}">`)}
          ${comp.campo('IBS estadual (%)', `<input data-cen-ibsuf value="${valorCampo(c.ibsUf)}">`)}
          ${comp.campo('IBS municipal (%)', `<input data-cen-ibsmun value="${valorCampo(c.ibsMun)}">`)}
          ${comp.campo('Ano', `<input data-cen-ano value="${c.ano}" inputmode="numeric">`)}</div>`
          : '<p class="sutil u-m-6-0">Data de 2026: a calculadora aplica as alíquotas de teste da base oficial. Valores informativos (não aumentam a carga em 2026).</p>'}
      </div>`).join('') || Hub.problema(rc, 'Cenários indisponíveis');

    // o botão diz o que será calculado: o cenário marcado, ou quantos (desabilitado sem nenhum)
    const btnCalc = alvo.querySelector('[data-calc]');
    const nomeCurto = (c) => (c.id === 'TCU' ? 'o cenário TCU' : c.ano < 2027 ? 'a alíquota de teste' : `o cenário ${c.rotulo}`);
    const rotularBotao = () => {
      const marcados = [...caixaCen.querySelectorAll('[data-cen]')].filter((b) => b.querySelector('[data-cen-usar]').checked)
        .map((b) => cenarios[Number(b.dataset.cen)]);
      btnCalc.disabled = !marcados.length;
      btnCalc.textContent = !marcados.length ? 'Marque um cenário para calcular'
        : marcados.length === 1 ? `Calcular ${nomeCurto(marcados[0])} na calculadora oficial`
          : `Calcular os ${marcados.length} cenários na calculadora oficial`;
    };
    caixaCen.querySelectorAll('[data-cen-usar]').forEach((c) => c.addEventListener('change', rotularBotao));
    if (cenarios.length) rotularBotao();

    alvo.querySelector('[data-calc]').onclick = async (e) => {
      const btn = e.currentTarget;
      const p = parametros(alvo, d, cenarios, loc);
      if (!p) return;
      const st = alvo.querySelector('[data-st-calc]');
      const barra = alvo.querySelector('[data-barra-calc]');
      btn.disabled = true;
      barra.hidden = false;
      barra.firstElementChild.style.width = '0';
      st.textContent = 'Enviando à calculadora oficial...';
      resultado.innerHTML = '';
      const tarefa = novaTarefa();
      const parar = acompanhar(tarefa, st, barra);
      const r = await Hub.api.post(`/hub/projecao/${encodeURIComponent(d.id)}/calcular?tarefa=${encodeURIComponent(tarefa)}`, p);
      parar();
      btn.disabled = false;
      barra.hidden = true;
      st.textContent = '';
      if (!r.ok) { resultado.innerHTML = Hub.problema(r, 'A projeção não foi calculada'); return; }
      gravarSessao(CHAVE_RESULTADO, r.data.id);
      mostrarResultado(resultado, r.data);
      resultado.scrollIntoView({ behavior: 'smooth', block: 'start' });
    };
  }

  /** Lê a revisão; null (com aviso) se algo estiver inválido. */
  function parametros(alvo, d, cenarios, loc) {
    const num = (sel) => { const i = alvo.querySelector(sel); return i ? Hub.numero(i.value) : null; };
    const l = loc.valor();
    if (!l.municipio) { Hub.toast('Selecione o município da empresa.', 'erro'); return null; }
    const apuracoes = {};
    alvo.querySelectorAll('tr[data-mes]').forEach((tr) => {
      const v = (k) => Hub.numero(tr.querySelector(`[data-ap="${k}"]`).value);
      apuracoes[tr.dataset.mes] = { pis: v('pis') ?? 0, cofins: v('cofins') ?? 0, icms: v('icms') ?? 0 };
    });
    const despesas = [];
    let invalida = null;
    alvo.querySelectorAll('tr[data-conta]').forEach((tr) => {
      if (!tr.querySelector('[data-cred]').checked) return;
      const cct = tr.querySelector('[data-cct]').value.trim();
      if (!/^\d{6}$/.test(cct)) invalida = cct || '(vazio)';
      despesas.push({ conta: Number(tr.dataset.conta), cClassTrib: cct, modelo: Number(tr.querySelector('[data-mod]').value) });
    });
    if (invalida) { Hub.toast(`cClassTrib inválido numa despesa marcada: ${invalida} (use 6 dígitos).`, 'erro'); return null; }
    const escolhidos = [];
    alvo.querySelectorAll('[data-cen]').forEach((box) => {
      if (!box.querySelector('[data-cen-usar]').checked) return;
      const c = Object.assign({}, cenarios[Number(box.dataset.cen)]);
      if (c.ano >= 2027) {
        const v = (s) => Hub.numero(box.querySelector(s).value);
        c.cbs = v('[data-cen-cbs]');
        c.ibsUf = v('[data-cen-ibsuf]');
        c.ibsMun = v('[data-cen-ibsmun]');
        c.ano = Number(box.querySelector('[data-cen-ano]').value) || 2027;
        c.rotulo = c.rotulo.replace(/\(\d{4}: CBS [\d,]+% e IBS [\d,]+%\)/, `(${c.ano}: CBS ${fmt.num(c.cbs)}% e IBS ${fmt.num((c.ibsUf || 0) + (c.ibsMun || 0))}%)`);
      }
      escolhidos.push(c);
    });
    if (!escolhidos.length) { Hub.toast('Escolha ao menos um cenário.', 'erro'); return null; }
    const valorEst = num('[data-est-valor]');
    return {
      cenarios: escolhidos,
      ajusteVendas: num('[data-aj-vendas]'),
      ajusteCompras: num('[data-aj-compras]'),
      despesas,
      estoque: valorEst ? { valor: valorEst, percentual: num('[data-est-pct]'), parcelas: Number(alvo.querySelector('[data-est-parc]').value) || 12,
        mesPrimeiraParcela: Number(alvo.querySelector('[data-est-mes]').value) } : null,
      apuracoes,
      municipio: l.municipio,
      uf: l.uf,
    };
  }

  // ------------------------------------------------------------------ resultado

  function variacao(t) {
    const a = Number(t.cargaAtual || 0);
    return a ? `${Number(t.diferenca) > 0 ? '+' : ''}${fmt.num(Math.round((Number(t.diferenca) / a) * 10000) / 100)}%` : '–';
  }

  /** Cada cenário na sua aba: só os valores do cenário aberto aparecem, e o PDF e a planilha saem só com ele. */
  function mostrarResultado(alvo, r) {
    const principal = r.cenarios.find((c) => c.substituiPisCofins) || r.cenarios[0];
    let ativo = principal;
    alvo.innerHTML = `<div class="card"><div class="card-cab"><h2>3. Resultado da projeção</h2>
        <div class="acoes">
          <button class="btn btn-peq" type="button" data-pdf>${Hub.icone('pdf')} Estudo em PDF</button>
          <button class="btn btn-sec btn-peq" type="button" data-xlsx>${Hub.icone('planilha')} Planilha Excel</button></div></div>
        <p class="sutil">${esc(r.empresa.nome || '')} · histórico ${esc(r.periodoOrigem)} · gerado em ${esc(r.geradoEm)}.
          IBS e CBS calculados pela calculadora oficial da Receita.
          ${r.cenarios.length > 1 ? 'Escolha o cenário na aba: o PDF e a planilha saem com o cenário aberto.' : ''}</p>
        <div data-abas-res></div>
        <details class="u-mt-12"><summary>Premissas e limitações</summary><ul>${r.premissas.map((p) => `<li>${esc(p)}</li>`).join('')}</ul></details>
      </div>`;
    const doCenario = () => `?cenario=${encodeURIComponent(ativo.id)}`;
    alvo.querySelector('[data-pdf]').onclick = () => Hub.baixarUrl(`/hub/projecao/resultado/${encodeURIComponent(r.id)}/pdf${doCenario()}`, 'estudo.pdf');
    alvo.querySelector('[data-xlsx]').onclick = () => Hub.baixarUrl(`/hub/projecao/resultado/${encodeURIComponent(r.id)}/excel${doCenario()}`, 'projecao.xlsx');
    const caixa = alvo.querySelector('[data-abas-res]');
    comp.abas(caixa, r.cenarios.map((c, i) => ({ id: 'c' + i, titulo: c.rotulo, render: (d) => cenario(d, c) })),
      'c' + r.cenarios.indexOf(principal));
    caixa.querySelectorAll('.aba').forEach((b) => b.addEventListener('click', () => { ativo = r.cenarios[Number(b.dataset.id.substring(1))]; }));
    if (r.cenarios.length === 1) caixa.querySelector('.abas').hidden = true;
  }

  function cenario(d, c) {
    const t = c.total;
    d.innerHTML = `${(c.avisos || []).length ? `<div class="aviso"><ul>${c.avisos.map((a) => `<li>${esc(a)}</li>`).join('')}</ul></div>` : ''}
      <div class="kpis">
        <div class="kpi"><small>CBS bruta (vendas − devoluções)</small><strong>${fmt.moeda(t.cbsBruta)}</strong></div>
        <div class="kpi"><small>Créditos de CBS</small><strong>${fmt.moeda(t.creditosCbs)}</strong><small>compras, despesas e estoque</small></div>
        <div class="kpi"><small>CBS a recolher</small><strong>${fmt.moeda(t.cbsRecolher)}</strong></div>
        <div class="kpi"><small>IBS a recolher</small><strong>${fmt.moeda(t.ibsRecolher)}</strong></div>
        <div class="kpi"><small>${c.substituiPisCofins ? 'Carga no cenário' : 'Carga (PIS, Cofins e ICMS mantidos)'}</small><strong>${fmt.moeda(t.cargaCenario)}</strong>
          <small>atual ${fmt.moeda(t.cargaAtual)} (${variacao(t)})</small></div>
      </div>
      <h4 class="u-m-10-0-6">Mês a mês</h4><div data-mensal></div>
      <h4 class="u-m-14-0-6">Base e tributos por categoria</h4><div data-cat></div>
      ${c.despesas.length ? '<h4 class="u-m-14-0-6">Despesas do balancete usadas no crédito</h4><div data-desp></div>' : ''}
      ${c.rejeitados.length ? '<h4 class="u-m-14-0-6">Itens recusados pela calculadora oficial (fora dos totais)</h4><div data-rej></div>' : ''}
      <p class="sutil u-mt-8">${fmt.num(c.itensCalculados)} item(ns) calculados em ${fmt.num(c.chamadas)} chamada(s) à calculadora oficial.</p>`;
    const linhas = c.meses.concat([Object.assign({}, t, { mes: 'Total', mesOrigem: '' })]);
    comp.tabela(d.querySelector('[data-mensal]'), {
      busca: false, porPagina: 20,
      colunas: [
        { titulo: 'Mês', campo: 'mes', render: (l) => (l.mes === 'Total' ? '<strong>Total</strong>' : esc(nomeMes(l.mes))), ordenar: false },
        { titulo: 'Carga atual', campo: 'cargaAtual', tipo: 'moeda' },
        { titulo: 'Base das vendas', campo: 'baseVendas', tipo: 'moeda' },
        { titulo: 'CBS bruta', campo: 'cbsBruta', tipo: 'moeda' },
        { titulo: 'Crédito compras', exportar: (l) => Number(l.creditoComprasCbs) - Number(l.devolucaoCompraCbs), tipo: 'moeda' },
        { titulo: 'Crédito despesas', campo: 'creditoDespesasCbs', tipo: 'moeda' },
        { titulo: 'Crédito estoque', campo: 'creditoEstoque', tipo: 'moeda' },
        { titulo: 'CBS a recolher', campo: 'cbsRecolher', tipo: 'moeda' },
        { titulo: 'IBS a recolher', campo: 'ibsRecolher', tipo: 'moeda' },
        { titulo: 'ICMS', campo: 'icms', tipo: 'moeda' },
        { titulo: 'Carga no cenário', campo: 'cargaCenario', tipo: 'moeda' },
        { titulo: 'Diferença', campo: 'diferenca', tipo: 'moeda' },
      ],
      linhas,
    });
    comp.tabela(d.querySelector('[data-cat]'), {
      busca: false,
      colunas: [{ titulo: 'Natureza', campo: 'natureza' }, { titulo: 'Categoria', campo: 'categoria' }, { titulo: 'Itens', campo: 'itens', tipo: 'num' },
        { titulo: 'Base', campo: 'base', tipo: 'moeda' }, { titulo: 'CBS', campo: 'cbs', tipo: 'moeda' }, { titulo: 'IBS', campo: 'ibs', tipo: 'moeda' }],
      linhas: c.porCategoria,
    });
    if (c.despesas.length) {
      comp.tabela(d.querySelector('[data-desp]'), {
        busca: false,
        colunas: [{ titulo: 'Conta', campo: 'conta' }, { titulo: 'Descrição', campo: 'descricao' }, { titulo: 'cClassTrib', campo: 'cClassTrib' },
          { titulo: 'Base', campo: 'valor', tipo: 'moeda' }, { titulo: 'Crédito CBS', campo: 'cbs', tipo: 'moeda' }, { titulo: 'Crédito IBS', campo: 'ibs', tipo: 'moeda' }],
        linhas: c.despesas,
      });
    }
    if (c.rejeitados.length) {
      comp.tabela(d.querySelector('[data-rej]'), {
        porPagina: 50,
        colunas: [{ titulo: 'Mês', campo: 'mes' }, { titulo: 'Natureza', campo: 'natureza' }, { titulo: 'NCM/NBS', campo: 'nomenclatura' },
          { titulo: 'cClassTrib', campo: 'cClassTrib' }, { titulo: 'Base estimada', campo: 'baseEstimada', tipo: 'moeda' }, { titulo: 'Motivo', campo: 'mensagem' }],
        linhas: c.rejeitados,
      });
    }
  }

  Hub.projecao = { render };
})();
