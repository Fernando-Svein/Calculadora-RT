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

  /**
   * Linha embaixo do mês quando o PIS e a Cofins não vêm da EFD Contribuições: no regime cumulativo, o valor do campo
   * é o destacado nas notas; no não cumulativo, o destacado aparece só como referência (falta descontar os créditos).
   */
  function detalhePisCofins(m) {
    const linha = (t) => `<tr class="linha-nota"><td colspan="8"><div class="proj-nota">PIS e Cofins de ${esc(nomeMes(m.mes))}: ${esc(t)}</div></td></tr>`;
    if (m.pisCofinsOrigem === 'notas') {
      return linha(`destacados nas notas emitidas (regime cumulativo), menos o estorno das devoluções – confira com a guia (DARF).`);
    }
    if (m.pisNotas !== null && m.pisNotas !== undefined) {
      return linha(`sem a EFD Contribuições do mês. Destacado nas vendas, só como referência (sem os créditos): `
        + `PIS ${fmt.valor(m.pisNotas)}, Cofins ${fmt.valor(m.cofinsNotas)} – digite o valor da guia.`);
    }
    return '';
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

  // ------------------------------------------------------------------ conclusão do estudo

  /**
   * Tela de trabalho aberta (uma por vez): arquivos escolhidos, áreas da revisão e do resultado, o cenário aberto e se
   * há cálculo em andamento. Usada para concluir o estudo e limpar a tela.
   */
  let tela = null;

  /** Limpa a tela para o próximo estudo: arquivos, revisão, resultado e o que a aba guardava para reabrir. */
  function limparTela(manterEmpresas) {
    if (!tela) return;
    tela.up.limpar();
    tela.revisao.innerHTML = '';
    tela.resultado.innerHTML = '';
    tela.st.textContent = '';
    if (!manterEmpresas) tela.empresas.innerHTML = '';
    tela.cenario = null;
    gravarSessao(CHAVE_IMPORTACAO, null);
    gravarSessao(CHAVE_RESULTADO, null);
  }

  /**
   * Conclui o estudo da empresa aberta: vai para o histórico (Cadastros → Empresas → Estudos), com o PDF quando já foi
   * calculado, e a tela fica limpa. Com várias empresas no mesmo envio, a lista continua para estudar a próxima.
   */
  async function concluirEstudo(btn) {
    const idImp = lerSessao(CHAVE_IMPORTACAO);
    if (!tela || !idImp) { limparTela(); return; }
    if (tela.calculando) { Hub.toast('Aguarde o cálculo terminar para concluir o estudo.', 'erro'); return; }
    const idRes = tela.resultado.innerHTML ? lerSessao(CHAVE_RESULTADO) : null;
    const texto = idRes
      ? 'Concluir o estudo?\n\nEle vai para o histórico da empresa (Cadastros → Empresas → Estudos) com o PDF do cenário aberto, '
        + 'e a tela fica limpa para o próximo estudo.'
      : 'Concluir o estudo sem calcular?\n\nEle vai para o histórico da empresa (Cadastros → Empresas → Estudos) sem PDF, '
        + 'porque o cálculo não foi feito. A tela fica limpa para o próximo estudo.';
    if (!confirm(texto)) return;
    if (btn) btn.disabled = true;
    const r = await Hub.api.post(`/hub/projecao/${encodeURIComponent(idImp)}/concluir`, { resultado: idRes, cenario: tela.cenario });
    if (btn) btn.disabled = false;
    if (!r.ok) {
      const msg = (r.data && (r.data.detail || r.data.title)) || 'erro desconhecido';
      if (confirm(`O estudo não foi para o histórico: ${msg}\n\nLimpar a tela mesmo assim?`)) limparTela();
      return;
    }
    const multiplo = tela.empresaAtual && tela.empresaAtual.isConnected;
    if (multiplo) {
      tela.empresaAtual.disabled = true;
      tela.empresaAtual.dataset.concluida = '1';
      tela.empresaAtual.textContent = 'Concluído';
      tela.empresaAtual = null;
    }
    limparTela(multiplo);
    Hub.toast(r.data.status === 'CONCLUIDO'
      ? 'Estudo concluído e guardado com o PDF no histórico da empresa (Cadastros → Empresas).'
      : 'Estudo concluído sem cálculo e guardado no histórico da empresa (sem PDF).');
    if (multiplo) tela.empresas.scrollIntoView({ behavior: 'smooth', block: 'start' });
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
      <div data-empresas></div><div data-revisao></div><div data-resultado></div>`;
    const up = comp.upload(el.querySelector('[data-up]'), {
      aceita: '.txt,.xml,.zip,.rar,.pdf,.TXT,.XML,.ZIP,.RAR,.PDF',
      titulo: 'Arraste os arquivos aqui ou clique para selecionar',
      dica: 'EFD ICMS/IPI e EFD Contribuições (.txt) de cada mês, XMLs de entrada e saída (soltos ou em ZIP/RAR), ECD, ECF e balancete/DRE em PDF do sistema contábil.',
      aoMudar: (fs) => { el.querySelector('[data-ler]').disabled = !fs.length; },
    });
    const st = el.querySelector('[data-st]');
    const barra = el.querySelector('.progresso');
    const revisao = el.querySelector('[data-revisao]');
    const empresas = el.querySelector('[data-empresas]');
    const resultado = el.querySelector('[data-resultado]');
    tela = { up, st, revisao, resultado, empresas, cenario: null, calculando: false, empresaAtual: null };

    el.querySelector('[data-ler]').onclick = async (e) => {
      const btn = e.currentTarget;
      const excesso = up.excesso();
      if (excesso) { Hub.toast(excesso, 'erro'); return; }
      const fd = new FormData();
      up.arquivos().forEach((f) => fd.append('arquivos', f, f.name));
      btn.disabled = true;
      barra.hidden = false;
      barra.firstElementChild.style.width = '0';
      st.textContent = 'Enviando arquivos...';
      revisao.innerHTML = '';
      resultado.innerHTML = '';
      empresas.innerHTML = '';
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
      gravarSessao(CHAVE_IMPORTACAO, null);
      gravarSessao(CHAVE_RESULTADO, null);
      if (r.data.empresas) { mostrarEmpresas(empresas, revisao, resultado, r.data); return; }
      gravarSessao(CHAVE_IMPORTACAO, r.data.id);
      await mostrarRevisao(revisao, resultado, r.data);
      // estabelecimentos fora do cadastro: a mesma pergunta da classificação e da auditoria (não trava o estudo)
      Hub.empresas.perguntarCadastro(r.data.empresasEncontradas);
    };

    // reabre a última projeção desta aba do navegador (resultados ficam algumas horas no servidor)
    const idImp = lerSessao(CHAVE_IMPORTACAO);
    if (idImp) {
      (async () => {
        const r = await Hub.api.get('/hub/projecao/' + encodeURIComponent(idImp));
        if (!r.ok) { gravarSessao(CHAVE_IMPORTACAO, null); return; }
        if (revisao.innerHTML) return; // um envio novo já começou
        await mostrarRevisao(revisao, resultado, r.data, true);
        const idRes = lerSessao(CHAVE_RESULTADO);
        if (idRes) {
          const rr = await Hub.api.get('/hub/projecao/resultado/' + encodeURIComponent(idRes));
          if (!rr.ok) { gravarSessao(CHAVE_RESULTADO, null); return; }
          // só o cenário do seletor CBS do topo; se a projeção guardada era de outro, recalcula com o atual
          const esperado = Hub.cenarioCbs.ativo() ? 'TCU' : 'TESTE';
          rr.data.cenarios = (rr.data.cenarios || []).filter((c) => c.id === esperado);
          const btn = revisao.querySelector('[data-calc]');
          if (rr.data.cenarios.length) mostrarResultado(resultado, rr.data);
          else if (btn && !btn.disabled) btn.click();
        }
      })();
    }
  }

  // ------------------------------------------------------------------ várias empresas no envio

  /**
   * Envio com arquivos de várias empresas: o hub leu tudo uma vez e separou por empresa (raiz do CNPJ). O escritório
   * escolhe qual estudar; para estudar outra, escolhe de novo, sem reenviar os arquivos.
   */
  function mostrarEmpresas(alvo, revisao, resultado, dados) {
    const linhas = dados.empresas.map((e) => `<tr>
        <td><code>${esc(fmt.cnpj(e.cnpj))}</code></td><td>${esc(e.nome || '–')}</td><td>${esc(e.uf || '–')}</td>
        <td class="num">${fmt.num(e.estabelecimentos)}</td><td class="num">${fmt.num(e.notasSaida)}</td>
        <td class="num">${fmt.num(e.notasEntrada)}</td><td>${escrituracoes(e)}</td>
        <td><button class="btn btn-peq" type="button" data-empresa="${e.indice}">Estudar esta empresa</button></td></tr>`).join('');
    alvo.innerHTML = `<div class="card"><div class="card-cab"><h3>Empresas nos arquivos</h3>
        <div class="acoes"><button class="btn btn-sec btn-peq" type="button" data-limpar-envio>Limpar a tela</button></div></div>
        <p class="sutil u-m-0-0-12">O envio tem arquivos de ${dados.empresas.length} empresas. A projeção é de uma empresa por vez
          (matriz e filiais juntas): escolha qual estudar. Para estudar outra, é só escolher aqui de novo, sem reenviar os arquivos.</p>
        <div class="tabela-wrap"><table class="tab"><thead><tr><th>CNPJ</th><th>Nome</th><th>UF</th><th class="num">Estabelecimentos</th>
          <th class="num">Notas emitidas</th><th class="num">Notas recebidas</th><th title="Arquivos de escrituração enviados, por tipo">Escriturações</th><th></th></tr></thead>
          <tbody>${linhas}</tbody></table></div></div>`;
    alvo.querySelector('[data-limpar-envio]').onclick = () => {
      if (lerSessao(CHAVE_IMPORTACAO) && !confirm('Limpar a tela? A empresa aberta não vai para o histórico (use "Concluir estudo" para guardá-la).')) return;
      limparTela();
    };
    // empresa já concluída continua travada; as demais voltam a ficar disponíveis
    const liberar = () => alvo.querySelectorAll('[data-empresa]').forEach((x) => { x.disabled = !!x.dataset.concluida; });
    alvo.querySelectorAll('[data-empresa]').forEach((b) => {
      b.addEventListener('click', async () => {
        alvo.querySelectorAll('[data-empresa]').forEach((x) => { x.disabled = true; if (!x.dataset.concluida) x.classList.toggle('btn-sec', x !== b); });
        revisao.innerHTML = '';
        resultado.innerHTML = '';
        gravarSessao(CHAVE_IMPORTACAO, null);
        gravarSessao(CHAVE_RESULTADO, null);
        const r = await Hub.api.post(`/hub/projecao/${encodeURIComponent(dados.envio)}/empresa/${b.dataset.empresa}`);
        liberar();
        if (!r.ok) { revisao.innerHTML = Hub.problema(r, 'Não foi possível abrir a empresa'); return; }
        if (tela) tela.empresaAtual = b;
        gravarSessao(CHAVE_IMPORTACAO, r.data.id);
        await mostrarRevisao(revisao, resultado, r.data);
        Hub.empresas.perguntarCadastro(r.data.empresasEncontradas);
      });
    });
  }

  // ------------------------------------------------------------------ revisão

  /**
   * Matriz e filiais lidas (mesma raiz de CNPJ): todas entram na projeção. Com mais de um estabelecimento, a tabela
   * mostra o que veio de cada um, e o botão leva o município dele para o cálculo (o padrão é o da matriz).
   */
  function tabelaEstabelecimentos(lista) {
    if (lista.length < 2) return '';
    const linhas = lista.map((e) => `<tr>
        <td>${e.matriz ? 'Matriz' : 'Filial'}${e.semMovimento
          ? '<br><span class="sutil" title="Aparece só no cabeçalho da escrituração (quem transmite), sem notas nem lançamentos próprios: não soma nada no estudo.">só transmite a escrituração</span>' : ''}</td><td><code>${esc(fmt.cnpj(e.cnpj))}</code></td><td>${esc(e.nome || '–')}</td>
        <td>${esc(e.uf || '–')}</td>
        <td>${e.nomeMunicipio ? esc(e.nomeMunicipio) : e.municipio
          ? `<span data-mun-nome="${esc(String(e.municipio))}" data-mun-uf="${esc(e.uf || '')}">${esc(String(e.municipio))}</span>` : '–'}</td>
        <td class="num">${fmt.num(e.notasEmitidas)}</td><td class="num">${fmt.num(e.notasRecebidas)}</td>
        <td>${escrituracoes(e)}</td>
        <td>${e.municipio && e.uf ? `<button class="btn btn-sec btn-peq" type="button" data-estab-usar="${esc(e.cnpj)}"
          data-uf="${esc(e.uf)}" data-mun="${esc(String(e.municipio))}">Usar este município</button>` : ''}</td></tr>`).join('');
    return `<h4 class="u-m-14-0-6">Estabelecimentos nos arquivos (somados na projeção)</h4>
      <div class="tabela-wrap"><table class="tab"><thead><tr><th>Tipo</th><th>CNPJ</th><th>Nome</th><th>UF</th><th>Município</th>
        <th class="num">Notas emitidas</th><th class="num">Notas recebidas</th><th title="Arquivos de escrituração enviados, por tipo">Escriturações</th><th></th></tr></thead>
        <tbody>${linhas}</tbody></table></div>`;
  }

  /** Escriturações pelo tipo de verdade ("EFD Contribuições (12)"), não "SPED/ECD/ECF" genérico. */
  function escrituracoes(e) {
    const tipos = Object.entries(e.tiposEscrituracao || {});
    if (!tipos.length) return e.escrituracoes ? fmt.num(e.escrituracoes) : '–';
    return tipos.map(([t, n]) => `${esc(t)} (${fmt.num(n)})`).join('<br>');
  }

  /** Troca o código IBGE pelo nome do município (lista da calculadora oficial, já em cache no navegador). */
  async function preencherNomesMunicipios(alvo) {
    const porUf = {};
    for (const s of alvo.querySelectorAll('[data-mun-nome]')) {
      const uf = s.dataset.munUf;
      if (!uf) continue;
      if (!porUf[uf]) porUf[uf] = Hub.getCache(Hub.api.rg('/calculadora/dados-abertos/ufs/municipios?siglaUf=' + encodeURIComponent(uf)));
      const r = await porUf[uf];
      const m = r.ok ? (r.data || []).find((x) => String(x.codigo) === s.dataset.munNome) : null;
      if (m) s.textContent = m.nome;
    }
  }

  async function mostrarRevisao(alvo, resultado, d, reaberta) {
    const contasDespesa = d.contas.filter((c) => c.tipo === 'DESPESA');
    const estoqueInicial = d.estoques.length ? d.estoques[0].valor : null;
    const pctPadrao = (d.incidencia || d.incidenciaNotas) === '2' ? '3,65' : '9,25';
    alvo.innerHTML = `<div class="card"><div class="card-cab"><h3>2. Revisão antes de calcular</h3>
        ${reaberta ? `<span class="sutil">Leitura anterior desta aba (${esc(d.geradoEm || '')}). Envie os arquivos de novo para atualizar.</span>` : ''}
        <div class="acoes"><button class="btn btn-sec btn-peq" type="button" data-concluir
          title="Guarda o estudo no histórico da empresa e limpa a tela para o próximo">Concluir estudo</button></div></div>
      <p><strong>${esc(d.empresa.nome || 'Empresa')}</strong> · CNPJ ${esc(fmt.cnpj(d.empresa.cnpj))}
        ${d.incidencia ? ` · ${esc(INCIDENCIA[d.incidencia] || d.incidencia)}`
          : d.incidenciaNotas ? ` · ${esc(INCIDENCIA[d.incidenciaNotas])}, pelas alíquotas das notas` : ''}
        <span class="sutil"> · ${fmt.num(d.documentosXml)} XML(s)${d.documentosXml ? ` (${fmt.num(d.notasSaida || 0)} de saída, ${fmt.num(d.notasEntrada || 0)} de entrada)` : ''},${fmt.num(d.lancamentosSped)} lançamento(s) do SPED, ${fmt.num(d.grupos)} grupo(s) para a calculadora</span></p>
      ${(d.avisos || []).length ? `<div class="aviso"><ul>${d.avisos.map((a) => `<li>${esc(a)}</li>`).join('')}</ul></div>` : ''}
      ${tabelaEstabelecimentos(d.estabelecimentos || [])}
      ${!d.temMovimento ?'<div class="erro-caixa">Nenhuma venda foi lida: envie a EFD ICMS/IPI ou os XMLs de saída para projetar o débito.</div>' : ''}
      <h4 class="u-m-14-0-6">Município da empresa (local das operações)</h4><div data-loc></div>

      <h4 class="u-m-14-0-6">Movimento e tributos atuais por mês</h4>
      <p class="sutil u-m-0-0-12">Valores das operações lidos das notas (com ICMS). PIS e Cofins vêm da EFD Contribuições (M200/M600) ou, sem ela e no regime cumulativo,
        do destacado nas notas emitidas; o ICMS a recolher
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
          ${detalhePisCofins(m)}${detalheIcms(m)}`).join('')}
      </tbody></table></div>

      <h4 class="u-m-14-0-6">Despesas do balancete que geram crédito</h4>
      ${contasDespesa.length ? `<p class="sutil u-m-0-0-12">Marque só as despesas cujas notas <strong>não</strong> foram enviadas (aluguel, serviços, energia sem a conta no SPED...).
          A sugestão vem do nome da conta; folha, tributos, despesas financeiras e depreciação não geram crédito.</p>
        <label class="linha u-m-0-0-12"><input type="checkbox" data-sem-apoio>
          <span><strong>Apoio administrativo é folha</strong>: não puxar os serviços de apoio administrativo para o crédito
          <span class="sutil" data-sem-apoio-info>${(() => {
            const n = contasDespesa.filter((c) => c.apoioAdministrativo).length;
            return n ? `(${n} conta${n > 1 ? 's' : ''} de apoio administrativo no balancete)` : '(nenhuma conta de apoio administrativo no balancete)';
          })()}</span></span></label>
        <div class="tabela-wrap u-maxh-60vh"><table class="tab tab-proj"><thead><tr><th>Crédito</th><th>Conta</th><th>Descrição</th><th class="num">Valor no período</th>
          <th>Categoria sugerida</th><th>cClassTrib</th><th>Documento</th></tr></thead><tbody>
          ${contasDespesa.map((c) => `<tr data-conta="${c.indice}"${c.apoioAdministrativo ? ' data-apoio' : ''}${c.sintetica ? ' class="linha-sintetica"' : ''}>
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
      <details class="u-mt-12"><summary>Arquivos lidos (${fmt.num(d.arquivosTotal || Object.keys(d.arquivos || {}).length)})</summary>
        ${d.arquivosTotal > Object.keys(d.arquivos || {}).length ? `<p class="sutil">Mostrando ${fmt.num(Object.keys(d.arquivos).length)} de
          ${fmt.num(d.arquivosTotal)}: primeiro os que pedem atenção (ignorados, cancelados, de outra empresa), depois as notas lidas.</p>` : ''}<ul>
        ${Object.entries(d.arquivos || {}).map(([k, v]) => `<li><code>${esc(k)}</code> – ${esc(v)}</li>`).join('')}</ul></details>
      ${Object.keys(d.foraPorCfop || {}).length ? `<details><summary>Fora da projeção (remessas, transferências, bonificações...)</summary><ul>
        ${Object.entries(d.foraPorCfop).map(([k, v]) => `<li>CFOP ${esc(k)}: ${fmt.moeda(v)}</li>`).join('')}</ul></details>` : ''}
    </div>`;

    const loc = comp.seletorMunicipio(alvo.querySelector('[data-loc]'), { uf: d.empresa.uf || 'SP', municipio: d.empresa.municipio });
    alvo.querySelectorAll('[data-estab-usar]').forEach((b) => {
      b.onclick = async () => {
        await loc.definir(b.dataset.uf, b.dataset.mun);
        Hub.toast('Município do cálculo trocado para o do estabelecimento ' + fmt.cnpj(b.dataset.estabUsar) + '.');
      };
    });
    preencherNomesMunicipios(alvo);
    // folha camuflada como "serviços de apoio administrativo": desmarca e trava essas contas (o servidor também as tira)
    const semApoio = alvo.querySelector('[data-sem-apoio]');
    if (semApoio) {
      semApoio.onchange = () => {
        alvo.querySelectorAll('tr[data-apoio] [data-cred]').forEach((cb) => {
          if (semApoio.checked) { cb.dataset.antes = cb.checked ? '1' : ''; cb.checked = false; }
          else if (cb.dataset.antes !== undefined) { cb.checked = cb.dataset.antes === '1'; delete cb.dataset.antes; }
          cb.disabled = semApoio.checked;
          cb.title = semApoio.checked ? 'Apoio administrativo tratado como folha (sem crédito)' : '';
        });
      };
    }
    alvo.querySelectorAll('[data-est-sug]').forEach((b) => {
      b.onclick = () => { alvo.querySelector('[data-est-valor]').value = fmt.valor(d.estoques[Number(b.dataset.estSug)].valor); };
    });

    // cenário: o do seletor CBS do topo (única fonte) – Oficial = alíquotas de teste de 2026 da calculadora;
    // cenário (ex.: TCU) = CBS dele em 2027. As alíquotas vêm do servidor e não são editáveis aqui.
    const rc = await Hub.api.get('/hub/projecao/cenarios');
    await Hub.cenarioCbs.pronto;
    const caixaCen = alvo.querySelector('[data-cenarios]');
    const cenarios = rc.ok ? rc.data : [];
    const btnCalc = alvo.querySelector('[data-calc]');
    const doSeletor = () => (Hub.cenarioCbs.ativo() && cenarios.find((c) => c.id === 'TCU')) || cenarios.find((c) => c.id === 'TESTE') || null;
    const desenharCenario = () => {
      const c = doSeletor();
      if (!c) { caixaCen.innerHTML = Hub.problema(rc, 'Cenários indisponíveis'); btnCalc.disabled = true; return; }
      caixaCen.innerHTML = `<div class="proj-cenario" data-cen-id="${esc(c.id)}"><strong>${esc(c.rotulo)}</strong>
        ${c.ano >= 2027
          ? `<p class="sutil u-m-6-0">Ano ${c.ano} · CBS ${fmt.pct(c.cbs)} · IBS estadual ${fmt.pct(c.ibsUf)} · IBS municipal ${fmt.pct(c.ibsMun)}
              (IBS de 2027 da LC 214/2025). PIS e Cofins deixam de existir; a carga compara CBS + IBS + ICMS com a atual.</p>`
          : '<p class="sutil u-m-6-0">Data de 2026: a calculadora aplica as alíquotas de teste da base oficial. Valores informativos (não aumentam a carga em 2026).</p>'}
        <p class="sutil u-m-6-0">Para trocar, use o seletor <strong>CBS</strong> no topo da página: ele vale para todo o hub.</p></div>`;
      btnCalc.disabled = false;
      btnCalc.textContent = c.id === 'TCU' ? `Calcular o ${c.rotulo.replace(/\s*\(.*$/, '')} na calculadora oficial` : 'Calcular com a alíquota oficial';
    };
    desenharCenario();
    // trocou o seletor do topo: mostra o novo cenário e, com um resultado na tela, recalcula
    Hub.cenarioCbs.aoMudar(caixaCen, () => {
      desenharCenario();
      if (resultado.innerHTML && !btnCalc.disabled) btnCalc.click();
    });

    alvo.querySelector('[data-concluir]').onclick = (e) => concluirEstudo(e.currentTarget);
    alvo.querySelector('[data-calc]').onclick = async (e) => {
      const btn = e.currentTarget;
      const p = parametros(alvo, d, doSeletor(), loc);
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
      if (tela) tela.calculando = true;
      const r = await Hub.api.post(`/hub/projecao/${encodeURIComponent(d.id)}/calcular?tarefa=${encodeURIComponent(tarefa)}`, p);
      if (tela) tela.calculando = false;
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
  function parametros(alvo, d, cenario, loc) {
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
    // um cenário só, o do seletor CBS do topo (o servidor usa as alíquotas configuradas para esse id)
    if (!cenario) { Hub.toast('Cenário de CBS indisponível.', 'erro'); return null; }
    const valorEst = num('[data-est-valor]');
    return {
      cenarios: [cenario],
      ajusteVendas: num('[data-aj-vendas]'),
      ajusteCompras: num('[data-aj-compras]'),
      despesas,
      estoque: valorEst ? { valor: valorEst, percentual: num('[data-est-pct]'), parcelas: Number(alvo.querySelector('[data-est-parc]').value) || 12,
        mesPrimeiraParcela: Number(alvo.querySelector('[data-est-mes]').value) } : null,
      apuracoes,
      municipio: l.municipio,
      uf: l.uf,
      semApoioAdministrativo: !!alvo.querySelector('[data-sem-apoio]')?.checked,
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
          <button class="btn btn-sec btn-peq" type="button" data-xlsx>${Hub.icone('planilha')} Planilha Excel</button>
          <button class="btn btn-sec btn-peq" type="button" data-concluir-res
            title="Guarda o estudo com o PDF no histórico da empresa e limpa a tela para o próximo">Concluir estudo</button></div></div>
        <p class="sutil">${esc(r.empresa.nome || '')} · histórico ${esc(r.periodoOrigem)} · gerado em ${esc(r.geradoEm)}.
          IBS e CBS calculados pela calculadora oficial da Receita.
          ${r.cenarios.length > 1 ? 'Escolha o cenário na aba: o PDF e a planilha saem com o cenário aberto.' : ''}</p>
        <div data-abas-res></div>
        <details class="u-mt-12"><summary>Premissas e limitações</summary><ul>${r.premissas.map((p) => `<li>${esc(p)}</li>`).join('')}</ul></details>
      </div>`;
    const doCenario = () => `?cenario=${encodeURIComponent(ativo.id)}`;
    if (tela) tela.cenario = ativo.id;
    alvo.querySelector('[data-concluir-res]').onclick = (e) => concluirEstudo(e.currentTarget);
    alvo.querySelector('[data-pdf]').onclick = () => Hub.baixarUrl(`/hub/projecao/resultado/${encodeURIComponent(r.id)}/pdf${doCenario()}`, 'estudo.pdf');
    alvo.querySelector('[data-xlsx]').onclick = () => Hub.baixarUrl(`/hub/projecao/resultado/${encodeURIComponent(r.id)}/excel${doCenario()}`, 'projecao.xlsx');
    const caixa = alvo.querySelector('[data-abas-res]');
    comp.abas(caixa, r.cenarios.map((c, i) => ({ id: 'c' + i, titulo: c.rotulo, render: (d) => cenario(d, c) })),
      'c' + r.cenarios.indexOf(principal));
    caixa.querySelectorAll('.aba').forEach((b) => b.addEventListener('click', () => {
      ativo = r.cenarios[Number(b.dataset.id.substring(1))];
      if (tela) tela.cenario = ativo.id;
    }));
    if (r.cenarios.length === 1) caixa.querySelector('.abas').hidden = true;
  }

  /** "Matriz 06.160.236/0001-71 (Macapá/AP)", montado no servidor (o mesmo rótulo do PDF e da planilha). */
  function rotuloEstab(e) {
    return e.rotulo || `${e.matriz ? 'Matriz' : 'Filial'} ${fmt.cnpj(e.cnpj)}`;
  }

  /**
   * Vendas separadas em mercadorias e serviços, como no PDF: só quando há serviço prestado (NFS-e ou serviço do SPED).
   * As devoluções entram negativas, e o total fecha com a CBS bruta.
   */
  function vendasPorTipo(c) {
    const cat = c.porCategoria || [];
    const ehServico = (l) => l.natureza.startsWith('Vendas') && l.categoria === 'Serviços';
    if (!cat.some(ehServico)) return null;
    const linhas = [];
    const total = { tipo: 'Total', base: 0, cbs: 0, ibs: 0, total: true };
    let servicos = 0;
    let cbsServicos = 0;
    let mercadorias = 0;
    // ordem: mercadorias (e demais vendas), serviços, devoluções
    const peso = (l) => (l.natureza.startsWith('Devoluções de vendas') ? 2 : ehServico(l) ? 1 : 0);
    cat.slice().sort((a, b) => peso(a) - peso(b)).forEach((l) => {
      const dev = l.natureza.startsWith('Devoluções de vendas');
      if (!dev && !l.natureza.startsWith('Vendas')) return;
      const s = dev ? -1 : 1;
      const x = { tipo: dev ? 'Devoluções de vendas' : (l.categoria || 'Vendas'), base: s * Number(l.base), cbs: s * Number(l.cbs), ibs: s * Number(l.ibs) };
      linhas.push(x);
      total.base += x.base; total.cbs += x.cbs; total.ibs += x.ibs;
      if (ehServico(l)) { servicos += Number(l.base); cbsServicos += Number(l.cbs); } else if (!dev) mercadorias += Number(l.base);
    });
    linhas.push(total);
    const soma = servicos + mercadorias;
    return { linhas, servicos, cbsServicos, parte: soma ? `${fmt.num(Math.round((servicos / soma) * 1000) / 10)}%` : null };
  }

  function cenario(d, c) {
    const t = c.total;
    const vendas = vendasPorTipo(c);
    d.innerHTML = `${(c.avisos || []).length ? `<div class="aviso"><ul>${c.avisos.map((a) => `<li>${esc(a)}</li>`).join('')}</ul></div>` : ''}
      <div class="kpis">
        <div class="kpi"><small>CBS bruta (vendas − devoluções)</small><strong>${fmt.moeda(t.cbsBruta)}</strong></div>
        <div class="kpi"><small>Créditos de CBS</small><strong>${fmt.moeda(t.creditosCbs)}</strong><small>compras, despesas e estoque</small></div>
        <div class="kpi"><small>CBS a recolher</small><strong>${fmt.moeda(t.cbsRecolher)}</strong></div>
        <div class="kpi"><small>IBS a recolher</small><strong>${fmt.moeda(t.ibsRecolher)}</strong></div>
        <div class="kpi"><small>${c.substituiPisCofins ? 'Carga no cenário' : 'Carga (PIS, Cofins e ICMS mantidos)'}</small><strong>${fmt.moeda(t.cargaCenario)}</strong>
          <small>atual ${fmt.moeda(t.cargaAtual)} (${variacao(t)})</small></div>
      </div>
      ${vendas ? `<h4 class="u-m-10-0-6">Vendas: mercadorias e serviços</h4>
        <p class="sutil u-m-0-0-12">Serviços: ${fmt.moeda(vendas.servicos)} de base${vendas.parte ? ` (${vendas.parte} das vendas)` : ''}, com
          ${fmt.moeda(vendas.cbsServicos)} de CBS. Base do serviço = valor − desconto − ISS (até 2032 o ISS sai da base do IBS e da CBS);
          NFS-e canceladas ou substituídas não entram. A redução de cada serviço está em "Vendas por classificação aplicada".</p>
        <div data-vendas-tipo></div>` : ''}
      ${(c.estabelecimentos || []).length ? `<h4 class="u-m-10-0-6">Resultado por estabelecimento e consolidado</h4>
        <p class="sutil u-m-0-0-12">Cada estabelecimento com o próprio movimento (vendas, compras e devoluções), calculado com o
          município dele, e a carga atual das apurações dele (ICMS da EFD ICMS/IPI de cada um; PIS e Cofins da EFD Contribuições,
          centralizada na matriz). O consolidado é a apuração da empresa: inclui as despesas do balancete e o crédito do estoque.</p>
        <div data-estab></div>` : ''}
      <h4 class="u-m-10-0-6">Mês a mês${(c.estabelecimentos || []).length ? ' (consolidado)' : ''}</h4><div data-mensal></div>
      ${(c.estabelecimentos || []).map((e, i) => `<details class="u-mt-8"><summary>Mês a mês – ${esc(rotuloEstab(e))}</summary>
        <div data-mensal-estab="${i}"></div></details>`).join('')}
      ${(c.classificacoesVendas || []).length ? `<h4 class="u-m-14-0-6">Vendas por classificação aplicada</h4>
        <p class="sutil u-m-0-0-12">De onde vem cada redução: a classificação da própria nota; sem ela, a que a empresa usa nas
          demais notas do mesmo NCM/NBS; sem nenhuma, a sugestão pelo NCM/NBS, sem alíquota zero e só com benefício de anexo que combina
          com a atividade da empresa${c.atividadeEmpresa ? ` (${esc(c.atividadeEmpresa)})` : ''}.</p>
        <div data-classes></div>` : ''}
      ${(c.beneficiosNaoAplicados || []).length ? `<h4 class="u-m-14-0-6">Benefícios a confirmar (fora do cálculo)</h4>
        <p class="sutil u-m-0-0-12">NCMs/NBS com redução ou alíquota zero na tabela oficial que a projeção não aplicou sozinha.
          Se o benefício valer para o produto, a carga projetada fica menor.</p>
        <div data-beneficios></div>` : ''}
      <h4 class="u-m-14-0-6">Base e tributos por categoria</h4><div data-cat></div>
      ${c.despesas.length ? '<h4 class="u-m-14-0-6">Despesas do balancete usadas no crédito</h4><div data-desp></div>' : ''}
      ${c.rejeitados.length ? '<h4 class="u-m-14-0-6">Itens recusados pela calculadora oficial (fora dos totais)</h4><div data-rej></div>' : ''}
      <p class="sutil u-mt-8">${fmt.num(c.itensCalculados)} item(ns) calculados em ${fmt.num(c.chamadas)} chamada(s) à calculadora oficial.</p>`;
    const colunasMes = [
      { titulo: 'Mês', campo: 'mes', render: (l) => (l.mes === 'Total' ? '<strong>Total</strong>' : esc(nomeMes(l.mes))), ordenar: false },
      { titulo: 'Carga atual', campo: 'cargaAtual', tipo: 'moeda' },
      { titulo: 'Base das vendas', campo: 'baseVendas', tipo: 'moeda' },
      { titulo: 'CBS bruta', campo: 'cbsBruta', tipo: 'moeda' },
      { titulo: 'Crédito compras', campo: 'creditoComprasCbs', tipo: 'moeda',
        render: (l) => (c.semNotasDeCompra ? '<span class="sutil" title="Nenhuma nota de compra enviada">não estimado</span>' : fmt.valor(l.creditoComprasCbs)) },
      { titulo: 'Estorno (devolução de compras)', exportar: (l) => -Number(l.devolucaoCompraCbs), tipo: 'moeda' },
      { titulo: 'Crédito despesas', campo: 'creditoDespesasCbs', tipo: 'moeda' },
      { titulo: 'Crédito estoque', campo: 'creditoEstoque', tipo: 'moeda' },
      { titulo: 'CBS a recolher', campo: 'cbsRecolher', tipo: 'moeda' },
      { titulo: 'IBS a recolher', campo: 'ibsRecolher', tipo: 'moeda' },
      { titulo: 'ICMS', campo: 'icms', tipo: 'moeda' },
      { titulo: 'Carga no cenário', campo: 'cargaCenario', tipo: 'moeda' },
      { titulo: 'Diferença', campo: 'diferenca', tipo: 'moeda' },
    ];
    if (vendas) {
      comp.tabela(d.querySelector('[data-vendas-tipo]'), {
        busca: false,
        colunas: [{ titulo: 'Tipo de venda', campo: 'tipo', render: (l) => (l.total ? '<strong>Total</strong>' : esc(l.tipo)), ordenar: false },
          { titulo: 'Base', campo: 'base', tipo: 'moeda', ordenar: false }, { titulo: 'CBS', campo: 'cbs', tipo: 'moeda', ordenar: false },
          { titulo: 'IBS', campo: 'ibs', tipo: 'moeda', ordenar: false }],
        linhas: vendas.linhas,
      });
    }
    const comTotal = (meses, total) => meses.concat([Object.assign({}, total, { mes: 'Total', mesOrigem: '' })]);
    comp.tabela(d.querySelector('[data-mensal]'), { busca: false, porPagina: 20, colunas: colunasMes, linhas: comTotal(c.meses, t) });
    (c.estabelecimentos || []).forEach((e, i) => {
      comp.tabela(d.querySelector(`[data-mensal-estab="${i}"]`), { busca: false, porPagina: 20, colunas: colunasMes, linhas: comTotal(e.meses, e.total) });
    });
    if ((c.estabelecimentos || []).length) {
      // uma linha por estabelecimento e o consolidado no fim
      const linhasEstab = c.estabelecimentos.map((e) => Object.assign({ estab: rotuloEstab(e) }, e.total))
        .concat([Object.assign({ estab: 'Consolidado (empresa)', consolidado: true }, t)]);
      comp.tabela(d.querySelector('[data-estab]'), {
        busca: false,
        colunas: [
          { titulo: 'Estabelecimento', campo: 'estab', render: (l) => (l.consolidado ? `<strong>${esc(l.estab)}</strong>` : esc(l.estab)), ordenar: false },
          { titulo: 'Carga atual', campo: 'cargaAtual', tipo: 'moeda' },
          { titulo: 'Base das vendas', campo: 'baseVendas', tipo: 'moeda' },
          { titulo: 'CBS bruta', campo: 'cbsBruta', tipo: 'moeda' },
          { titulo: 'Créditos de CBS', campo: 'creditosCbs', tipo: 'moeda' },
          { titulo: 'CBS a recolher', campo: 'cbsRecolher', tipo: 'moeda' },
          { titulo: 'IBS a recolher', campo: 'ibsRecolher', tipo: 'moeda' },
          { titulo: 'ICMS', campo: 'icms', tipo: 'moeda' },
          { titulo: 'Carga no cenário', campo: 'cargaCenario', tipo: 'moeda' },
          { titulo: 'Diferença', campo: 'diferenca', tipo: 'moeda' },
        ],
        linhas: linhasEstab,
      });
    }
    if ((c.classificacoesVendas || []).length) {
      comp.tabela(d.querySelector('[data-classes]'), {
        busca: false,
        colunas: [{ titulo: 'cClassTrib', campo: 'cClassTrib' }, { titulo: 'Descrição', campo: 'descricao' },
          { titulo: 'Tratamento', campo: 'tratamento' }, { titulo: 'Origem da classificação', campo: 'origem' },
          { titulo: 'NCMs/NBS', campo: 'ncms', tipo: 'num' }, { titulo: 'Base de vendas', campo: 'base', tipo: 'moeda' }],
        linhas: c.classificacoesVendas,
      });
    }
    if ((c.beneficiosNaoAplicados || []).length) {
      comp.tabela(d.querySelector('[data-beneficios]'), {
        porPagina: 20,
        colunas: [{ titulo: 'NCM/NBS', campo: 'ncm' }, { titulo: 'Benefício na tabela', campo: 'cClassTrib',
          render: (l) => `${esc(l.cClassTrib)} – ${esc(l.tratamento)}` },
        { titulo: 'Aplicada', campo: 'aplicada' }, { titulo: 'Por que ficou fora', campo: 'motivo' },
        { titulo: 'Base de vendas', campo: 'base', tipo: 'moeda' }],
        linhas: c.beneficiosNaoAplicados,
      });
    }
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
