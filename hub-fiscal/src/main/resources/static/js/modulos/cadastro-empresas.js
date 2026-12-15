/*
 * Cadastros → Empresas: lista das empresas atendidas e cadastro de cada uma com as particularidades que os
 * simuladores usam (regime, município, documento e cClassTrib usuais, alíquotas do DAS por anexo, fator r...).
 * Empresas novas entram sozinhas quando um SPED/XML é importado num processamento em lote.
 */
'use strict';

(() => {
  const { esc, fmt, api, comp } = Hub;
  const E = () => Hub.empresas;
  const ANEXOS = ['I', 'II', 'III', 'IV', 'V'];
  const COM_ISS = new Set(['III', 'IV', 'V']);

  Hub.registrar({
    rota: 'empresas',
    titulo: 'Empresas',
    grupo: 'Cadastros',
    ordem: 1,
    etiquetas: ['CNPJ', 'cliente', 'regime', 'particularidades'],
    descricao: 'Empresas atendidas e suas particularidades (regime, município, alíquotas do DAS). Usadas pelos simuladores; ao importar SPED/XML, o hub pergunta quais adicionar (com consulta do CNPJ).',
    render(el, params) {
      if (params.id || params.nova) return formulario(el, params.id ? Number(params.id) : null);
      return lista(el, params);
    },
  });

  // ------------------------------------------------------------------ lista

  async function lista(el, params) {
    el.innerHTML = comp.cabecalho('Empresas',
      'Empresas atendidas pelo escritório. Ao importar um SPED ou XML, o hub pergunta se as empresas dos arquivos que ainda não estão ' +
      'aqui devem ser adicionadas (já com a consulta do CNPJ); complete o regime e as demais particularidades usadas nos simuladores.') +
      `<div class="card"><div class="card-cab"><h3>Empresas cadastradas</h3>
        <div class="acoes"><label class="check"><input type="checkbox" data-conferir ${params.conferir ? 'checked' : ''}> Somente as que faltam conferir</label>
        <button class="btn btn-peq" type="button" data-nova>${Hub.icone('mais')} Nova empresa</button></div></div>
        <div class="barra-selecao" data-barra-sel>
          <label class="check"><input type="checkbox" data-sel-todas> Selecionar todas as exibidas</label>
          <span class="sutil" data-sel-qtd>Nenhuma selecionada</span>
          <button class="btn btn-perigo btn-peq" type="button" data-excluir-sel disabled>Excluir selecionadas</button>
        </div>
        <div data-tab></div></div>`;
    el.querySelector('[data-nova]').onclick = () => Hub.ir('empresas', { nova: 1 });
    const alvo = el.querySelector('[data-tab]');
    Hub.carregando(alvo, 'Carregando empresas...');
    const empresas = await E().listar(true);
    // seleção múltipla: guardada pelo id (vale mesmo trocando de página ou filtro)
    const selecionadas = new Set();
    const qtd = el.querySelector('[data-sel-qtd]');
    const btnExcluir = el.querySelector('[data-excluir-sel]');
    const todas = el.querySelector('[data-sel-todas]');
    const atualizarSelecao = () => {
      qtd.textContent = selecionadas.size ? `${selecionadas.size} selecionada(s)` : 'Nenhuma selecionada';
      btnExcluir.disabled = !selecionadas.size;
      const exibidas = tab ? tab.linhas() : [];
      todas.checked = exibidas.length > 0 && exibidas.every((e) => selecionadas.has(e.id));
      todas.indeterminate = !todas.checked && exibidas.some((e) => selecionadas.has(e.id));
    };
    alvo.addEventListener('change', (ev) => {
      const cb = ev.target.closest('[data-sel-id]');
      if (!cb) return;
      const id = Number(cb.dataset.selId);
      if (cb.checked) selecionadas.add(id); else selecionadas.delete(id);
      atualizarSelecao();
    });
    let tab = null;
    tab = comp.tabela(alvo, {
      placeholder: 'Filtrar por nome, CNPJ, regime ou UF...',
      vazio: 'Nenhuma empresa cadastrada. Use "Nova empresa" ou importe um SPED/XML em Processamento em lote.',
      colunas: [
        { titulo: 'Selecionar', excel: false, ordenar: false,
          render: (e) => `<input type="checkbox" data-sel-id="${esc(e.id)}" ${selecionadas.has(e.id) ? 'checked' : ''} aria-label="Selecionar ${esc(e.razaoSocial)}">` },
        { titulo: 'Razão social', campo: 'razaoSocial', render: (e) => `<strong>${esc(e.razaoSocial)}</strong>${e.nomeFantasia ? `<div class="sutil">${esc(e.nomeFantasia)}</div>` : ''}` },
        { titulo: 'CNPJ', exportar: (e) => fmt.cnpj(e.cnpj), render: (e) => `<code>${esc(fmt.cnpj(e.cnpj))}</code>` },
        { titulo: 'Regime', exportar: (e) => E().regimeTexto(e) },
        { titulo: 'UF', campo: 'uf' },
        { titulo: 'Origem', exportar: (e) => E().ORIGENS[e.origem] || e.origem },
        { titulo: 'Situação', exportar: (e) => (e.revisado ? 'Conferido' : 'A conferir'),
          render: (e) => (e.revisado ? '<span class="etq etq-verde">Conferido</span>' : '<span class="etq etq-amarelo">A conferir</span>') },
        { titulo: 'Atualizado em', exportar: (e) => fmt.data(e.atualizadoEm || e.criadoEm) },
      ],
      linhas: empresas,
      aoClicar: (e) => E().abrirCadastro(e.id),
      exportar: { arquivo: 'empresas', titulo: 'Empresas cadastradas' },
    });
    const chk = el.querySelector('[data-conferir]');
    const filtrar = () => { tab.filtrar(chk.checked ? (e) => !e.revisado : null); atualizarSelecao(); };
    chk.onchange = filtrar;
    filtrar();
    // "selecionar todas" vale para as linhas exibidas (com o filtro e a busca aplicados), inclusive de outras páginas
    todas.onchange = () => {
      tab.linhas().forEach((e) => { if (todas.checked) selecionadas.add(e.id); else selecionadas.delete(e.id); });
      alvo.querySelectorAll('[data-sel-id]').forEach((cb) => { cb.checked = selecionadas.has(Number(cb.dataset.selId)); });
      atualizarSelecao();
    };
    alvo.addEventListener('input', () => setTimeout(atualizarSelecao, 250)); // busca da tabela muda as exibidas
    btnExcluir.onclick = async () => {
      const nomes = empresas.filter((e) => selecionadas.has(e.id)).map((e) => e.razaoSocial);
      if (!confirm(`Excluir ${nomes.length} empresa(s) do cadastro?\n\n${nomes.slice(0, 15).join('\n')}${nomes.length > 15 ? `\n... e mais ${nomes.length - 15}` : ''}\n\n` +
        'As particularidades informadas serão perdidas. Isso não pode ser desfeito.')) return;
      btnExcluir.disabled = true;
      const r = await api.post('/hub/empresas/excluir', { ids: [...selecionadas] });
      if (!r.ok) { Hub.modal(Hub.problema(r, 'Não foi possível excluir')); atualizarSelecao(); return; }
      E().invalidar();
      Hub.toast(`${r.data.excluidas} empresa(s) excluída(s).`);
      lista(el, { conferir: chk.checked ? 1 : undefined });
    };
  }

  /** Cartão com o cadastro público do CNPJ (última consulta guardada na empresa). */
  function cartaoPublicos(p) {
    const end = p.endereco || {};
    const sn = p.simples || {};
    const ativa = String(p.situacaoCadastral || '').toUpperCase() === 'ATIVA';
    const linha = (t, v) => (v === null || v === undefined || v === '' ? '' : `<dt>${esc(t)}</dt><dd>${v}</dd>`);
    const endereco = [end.logradouro, end.numero, end.complemento, end.bairro, end.municipio && end.uf ? `${end.municipio}/${end.uf}` : end.municipio, end.cep && `CEP ${end.cep}`]
      .filter(Boolean).map(esc).join(', ');
    const simples = sn.mei === true ? 'MEI' : sn.optanteSimples === true ? `Optante desde ${fmt.data(sn.dataOpcaoSimples)}`
      : sn.optanteSimples === false ? `Não optante${sn.dataExclusaoSimples ? ` (excluída em ${fmt.data(sn.dataExclusaoSimples)})` : ''}` : '';
    const qsa = p.qsa || [];
    return `<div class="card"><div class="card-cab"><h3>Dados públicos do CNPJ</h3>
        <span class="etq ${ativa ? 'etq-verde' : 'etq-vermelho'}">${esc(p.situacaoCadastral || 'Situação não informada')}</span></div>
      ${!ativa && p.situacaoCadastral ? `<div class="aviso">Situação cadastral <strong>${esc(p.situacaoCadastral)}</strong>${p.motivoSituacaoCadastral ? ` (${esc(p.motivoSituacaoCadastral)})` : ''}
        ${p.dataSituacaoCadastral ? ` desde ${esc(fmt.data(p.dataSituacaoCadastral))}` : ''}: confira antes de emitir ou simular operações.</div>` : ''}
      <dl class="dl">
        ${linha('Razão social', esc(p.razaoSocial))}${linha('Nome fantasia', esc(p.nomeFantasia))}
        ${linha('Abertura', esc(fmt.data(p.dataAbertura)))}${linha('Natureza jurídica', esc(p.naturezaJuridica))}${linha('Porte', esc(p.porte))}
        ${linha('Capital social', p.capitalSocial !== null && p.capitalSocial !== undefined ? esc(fmt.moeda(p.capitalSocial)) : '')}
        ${linha('CNAE principal', p.cnaePrincipal ? `<code>${esc(p.cnaePrincipal.codigo)}</code> ${esc(p.cnaePrincipal.descricao || '')}` : '')}
        ${linha('CNAEs secundários', (p.cnaesSecundarios || []).length ? `<details><summary>${p.cnaesSecundarios.length} atividade(s)</summary><ul>${p.cnaesSecundarios.map((c) => `<li><code>${esc(c.codigo)}</code> ${esc(c.descricao || '')}</li>`).join('')}</ul></details>` : '')}
        ${linha('Endereço', endereco)}${linha('Telefone', esc(p.telefone))}${linha('E-mail', esc(p.email))}
        ${linha('Simples Nacional', esc(simples))}
        ${linha('Regime declarado', p.regimeTributario ? `${esc(p.regimeTributario.forma || '–')} <span class="sutil">(${esc(p.regimeTributario.ano)})</span>` : '')}
      </dl>
      ${qsa.length ? `<h4 class="u-m-14-0-6">Quadro societário (QSA)</h4>
        <div class="tabela-wrap u-maxh-none"><table class="tab"><thead><tr><th>Nome</th><th>Qualificação</th><th>Entrada</th><th>Faixa etária</th></tr></thead><tbody>
        ${qsa.map((s) => `<tr><td>${esc(s.nome)}${s.representanteLegal ? `<div class="sutil">Representante: ${esc(s.representanteLegal)}</div>` : ''}</td>
          <td>${esc(s.qualificacao || '–')}</td><td>${esc(fmt.data(s.dataEntrada))}</td><td>${esc(s.faixaEtaria || '–')}</td></tr>`).join('')}</tbody></table></div>`
        : '<p class="sutil">Quadro societário não informado pela base pública (comum em empresário individual e MEI).</p>'}
      <p class="sutil u-m-10-0-0">${esc(p.fonte || 'Base pública do CNPJ')} · consultado em ${esc(fmt.data(p.consultadoEm))} ${esc(String(p.consultadoEm || '').substring(11, 16))}.
        Os dados são gravados com o cadastro ao salvar.</p></div>`;
  }

  // ------------------------------------------------------------------ histórico de estudos

  const STATUS_ESTUDO = {
    CONCLUIDO: '<span class="etq etq-verde">Concluído</span>',
    SEM_CALCULO: '<span class="etq etq-amarelo">Concluído sem cálculo</span>',
  };

  /**
   * Estudos já feitos para a empresa (projeção do Simulador Regime Regular concluída): da raiz do CNPJ, então matriz e
   * filiais mostram o mesmo histórico. Cada um com o PDF guardado na conclusão; sem cálculo, não há PDF.
   */
  async function estudos(alvo, e) {
    alvo.innerHTML = `<div class="card"><div class="card-cab"><h3>Estudos</h3></div><div data-lista-estudos></div></div>`;
    const lista = alvo.querySelector('[data-lista-estudos]');
    Hub.carregando(lista, 'Carregando os estudos...');
    const r = await api.get('/hub/estudos?cnpj=' + encodeURIComponent(e.cnpj));
    if (!lista.isConnected) return;
    if (r.status === 403) {
      lista.innerHTML = '<p class="sutil">O histórico de estudos fica com quem tem o Simulador Regime Regular ou a ferramenta Empresas.</p>';
      return;
    }
    if (!r.ok) { lista.innerHTML = Hub.problema(r, 'Estudos não carregados'); return; }
    if (!r.data.length) {
      lista.innerHTML = '<p class="sutil">Nenhum estudo concluído para esta empresa. Na Projeção (Simulador Regime Regular), '
        + 'use "Concluir estudo" ao terminar: o estudo vem para cá com o PDF.</p>';
      return;
    }
    // "Cenário CBS (2027: CBS 10,4% e IBS 0,1%)" → "Cenário CBS", com o rótulo completo na dica
    const cenarioCurto = (c) => String(c || '–').replace(/\s*\(.*$/, '');
    // estudo feito a partir de outro estabelecimento da mesma raiz (matriz × filial): mostra de qual
    const deOutro = r.data.some((x) => x.cnpj !== e.cnpj);
    comp.tabela(lista, {
      busca: false,
      porPagina: 10,
      colunas: [
        { titulo: 'Concluído em', exportar: (x) => `${fmt.data(x.concluidoEm)} ${String(x.concluidoEm || '').substring(11, 16)}`,
          render: (x) => `${esc(fmt.data(x.concluidoEm))} ${esc(String(x.concluidoEm || '').substring(11, 16))}`
            + `<div class="sutil">${esc(x.usuario || '')}</div>` },
        ...(deOutro ? [{ titulo: 'Estudo de', exportar: (x) => fmt.cnpj(x.cnpj),
          render: (x) => `<code>${esc(fmt.cnpj(x.cnpj))}</code>` }] : []),
        { titulo: 'Histórico usado', exportar: (x) => x.periodo || '–' },
        { titulo: 'Cenário', exportar: (x) => x.cenario || '–',
          render: (x) => `<span title="${esc(x.cenario || '')}">${esc(cenarioCurto(x.cenario))}</span>` },
        { titulo: 'Carga atual', campo: 'cargaAtual', tipo: 'moeda' },
        { titulo: 'Carga no cenário', campo: 'cargaCenario', tipo: 'moeda' },
        { titulo: 'Situação', exportar: (x) => (x.status === 'CONCLUIDO' ? 'Concluído' : 'Concluído sem cálculo'),
          render: (x) => STATUS_ESTUDO[x.status] || esc(x.status) },
        { titulo: 'PDF', excel: false, ordenar: false,
          render: (x) => (x.temPdf
            ? `<button class="btn btn-sec btn-peq" type="button" data-pdf-estudo="${esc(x.id)}">${Hub.icone('pdf')} Baixar PDF</button>`
            : '<span class="sutil" title="O estudo foi concluído antes do cálculo">PDF não gerado</span>') },
      ],
      linhas: r.data,
    });
    lista.addEventListener('click', (ev) => {
      const b = ev.target.closest('[data-pdf-estudo]');
      if (b) Hub.baixarUrl(`/hub/estudos/${encodeURIComponent(b.dataset.pdfEstudo)}/pdf`, 'estudo.pdf');
    });
  }

  // ------------------------------------------------------------------ cadastro (abrir, incluir e editar)

  async function formulario(el, id) {
    let e = null;
    if (id) {
      Hub.carregando(el, 'Abrindo o cadastro...');
      const r = await api.get('/hub/empresas/' + id);
      if (!r.ok) { el.innerHTML = Hub.problema(r, 'Empresa não encontrada') + '<a href="#/empresas">Voltar à lista</a>'; return; }
      e = r.data;
    }
    const a = (e && e.aliquotasSimples) || {};
    const v = (x) => esc(x ?? '');
    const docs = Object.entries(E().DOCUMENTOS);
    el.innerHTML = comp.cabecalho(e ? e.razaoSocial : 'Nova empresa',
      e ? `CNPJ ${esc(fmt.cnpj(e.cnpj))} · ${esc(E().ORIGENS[e.origem] || e.origem)} em ${esc(fmt.data(e.criadoEm))}` : 'Cadastro manual de uma empresa atendida.') +
      `${e && !e.revisado ? `<div class="aviso"><strong>Cadastro adicionado a partir de uma importação</strong> de ${e.origem === 'SPED' ? 'um SPED' : 'um XML'}:
          confira o regime e preencha as particularidades. Ao salvar, o cadastro passa a constar como conferido.</div>` : ''}
      <form data-f novalidate>
      <div class="card"><h3>Identificação</h3>
        <div class="grade g3">
          ${comp.campo('CNPJ *', `<input name="cnpj" value="${v(e && fmt.cnpj(e.cnpj))}" ${e ? 'readonly' : ''} placeholder="00.000.000/0000-00" maxlength="18" autocomplete="off">`,
            e ? 'O CNPJ não muda: para outro CNPJ, cadastre outra empresa.' : 'Aceita o CNPJ numérico e o alfanumérico.')}
          ${comp.campo('Razão social *', `<input name="razaoSocial" value="${v(e && e.razaoSocial)}" maxlength="150">`)}
          ${comp.campo('Nome fantasia', `<input name="nomeFantasia" value="${v(e && e.nomeFantasia)}" maxlength="150">`)}
        </div>
        <div class="acoes u-mt-8" data-consulta-acoes hidden>
          <button class="btn btn-sec btn-peq" type="button" data-consultar>${Hub.icone('busca')} Consultar CNPJ na base pública</button>
          <span class="sutil">Busca razão social, situação cadastral, CNAE, endereço, Simples/MEI e quadro societário.</span></div>
        <div data-consulta-st></div>
        <div class="u-mt-12" data-loc></div>
        <span class="ajuda sutil">Município do estabelecimento: usado como local da operação nos simuladores do regime normal e no pedágio.</span>
      </div>
      <div data-publicos></div>
      <div class="card"><h3>Regime tributário</h3>
        <div class="grade g3">
          ${comp.campo('Regime *', `<select name="regime"><option value="">A definir</option>
            ${Object.entries(E().REGIMES).map(([k, t]) => `<option value="${k}" ${e && e.regime === k ? 'selected' : ''}>${esc(t)}${k === 'NORMAL' ? ' (CRT 3)' : k === 'SIMPLES' ? ' (CRT 1)' : k === 'SIMPLES_EXCESSO' ? ' (CRT 2)' : ' (CRT 4)'}</option>`).join('')}</select>`,
            'Define o CRT e a situação no Simples enviados às calculadoras.')}
          <div data-apuracao>${comp.campo('Forma de apuração', `<select name="regimeApuracao"><option value="">Não informada</option>
            ${Object.entries(E().APURACOES).map(([k, t]) => `<option value="${k}" ${e && e.regimeApuracao === k ? 'selected' : ''}>${esc(t)}</option>`).join('')}</select>`)}</div>
        </div>
        <div class="u-mt-12" data-simples>
          <div class="acoes u-mb-10 u-fwrap-wrap">
            <label class="check"><input type="checkbox" name="ibscbsForaSimples" ${e && e.ibscbsForaSimples ? 'checked' : ''}> Optou por recolher o IBS e a CBS pelo regime regular (fora do DAS)</label>
            <label class="check"><input type="checkbox" name="fatorR" ${e && e.fatorR ? 'checked' : ''}> Fator r igual ou maior que 28%</label>
            <label class="check"><input type="checkbox" name="sublimiteExcedido" ${e && e.sublimiteExcedido ? 'checked' : ''}> Ultrapassou o sublimite estadual</label>
          </div>
          <div class="grade g2">${comp.campo('Atividade principal no Simples', '<select name="atividadeSimples"><option value="">Carregando atividades...</option></select>',
            'Sugerida nos itens do Simulador do Simples e usada no Comparador.')}</div>
          <h4 class="u-m-14-0-6">Alíquotas efetivas do período (parcelas de CBS e IBS dentro do DAS, em %)</h4>
          <div class="tabela-wrap u-maxh-none"><table class="tab tab-aliq"><thead>
            <tr><th rowspan="2">Anexo</th><th colspan="2">Alíquota normal</th><th colspan="2">Quando o ISS não é recolhido no DAS</th></tr>
            <tr><th>CBS (%)</th><th>IBS (%)</th><th>CBS (%)</th><th>IBS (%)</th></tr></thead><tbody>
            ${ANEXOS.map((x) => {
              const p = a[x] || {};
              const inp = (campo, rot) => `<input data-anexo="${x}" data-campo="${campo}" value="${v(p[campo] && String(p[campo]).replace('.', ','))}" aria-label="Anexo ${x}: ${rot}">`;
              return `<tr><td><strong>${x}</strong></td><td>${inp('cbs', 'CBS, alíquota normal (%)')}</td><td>${inp('ibs', 'IBS, alíquota normal (%)')}</td>
                <td>${COM_ISS.has(x) ? inp('cbsSemIss', 'CBS quando o ISS não é recolhido no DAS (%)') : '<span class="sutil">–</span>'}</td>
                <td>${COM_ISS.has(x) ? inp('ibsSemIss', 'IBS quando o ISS não é recolhido no DAS (%)') : '<span class="sutil">–</span>'}</td></tr>`;
            }).join('')}
          </tbody></table></div>
          <p class="sutil u-mt-8">Valores da apuração do PGDAS-D do período, com todas as casas decimais. Os simuladores usam estes valores
            enquanto a empresa estiver selecionada; atualize-os quando mudar o período de apuração.</p>
        </div>
      </div>
      <div class="card"><h3>Operações usuais</h3>
        <div class="grade g3">
          ${comp.campo('Documento fiscal mais emitido', `<select name="documentoPadrao"><option value="">Não informar</option>
            ${docs.map(([k, t]) => `<option value="${k}" ${e && e.documentoPadrao === k ? 'selected' : ''}>${esc(t)}</option>`).join('')}</select>`)}
          ${comp.campo('Classificação tributária usual (cClassTrib)', `<input name="cClassTribPadrao" value="${v(e && e.cClassTribPadrao)}" maxlength="6" placeholder="000001" inputmode="numeric">`,
            'Sugerida nos itens novos dos simuladores.')}
        </div>
        ${comp.campo('Observações', `<textarea name="observacoes" rows="3" maxlength="2000">${v(e && e.observacoes)}</textarea>`)}
      </div>
      <div data-erro></div>
      <div class="acoes u-mb-16">
        <button class="btn" type="submit">${e ? 'Salvar alterações' : 'Cadastrar empresa'}</button>
        ${e ? '<button class="btn btn-sec" type="button" data-simular>Simular com esta empresa</button>' : ''}
        <a class="btn btn-sec" href="#/empresas">Voltar à lista</a>
        <span class="espaco"></span>
        ${e ? '<button class="btn btn-perigo" type="button" data-excluir>Excluir</button>' : ''}
      </div>
      </form>
      ${e ? '<div data-estudos></div>' : ''}`;
    if (e) estudos(el.querySelector('[data-estudos]'), e);

    const f = el.querySelector('[data-f]');
    const loc = comp.seletorMunicipio(el.querySelector('[data-loc]'), { uf: e && e.uf, municipio: e && e.municipio, obrigatorio: false });
    const selRegime = f.regime;
    const ajustar = () => {
      const simples = ['SIMPLES', 'SIMPLES_EXCESSO'].includes(selRegime.value);
      el.querySelector('[data-simples]').hidden = !simples;
      el.querySelector('[data-apuracao]').hidden = selRegime.value !== 'NORMAL';
    };
    selRegime.onchange = ajustar;
    ajustar();

    // atividades do Simples vigentes (a partir de 2027, quando o IBS/CBS entra no DAS)
    (async () => {
      const ref = Hub.hoje() < '2027-01-01' ? '2027-01-01' : Hub.hoje();
      const atividades = await Hub.atividadesSimples(ref);
      const sel = f.atividadeSimples;
      sel.innerHTML = '<option value="">Não informar</option>' + atividades.map((x) =>
        `<option value="${esc(x.codigo)}">${esc(x.codigo)} – ${esc(x.descricao.length > 90 ? x.descricao.substring(0, 89) + '…' : x.descricao)} (Anexo ${esc(x.rotuloCurtoAnexo || x.rotuloAnexo)})</option>`).join('');
      if (e && e.atividadeSimples) {
        if (!atividades.some((x) => x.codigo === e.atividadeSimples)) sel.insertAdjacentHTML('beforeend', `<option value="${esc(e.atividadeSimples)}">${esc(e.atividadeSimples)}</option>`);
        sel.value = e.atividadeSimples;
      }
    })();

    // ---------------------------------------------------------------- consulta pública de CNPJ
    let publicos = (e && e.dadosCadastrais) || null;
    const areaPub = el.querySelector('[data-publicos]');
    const stConsulta = el.querySelector('[data-consulta-st]');
    mostrarPublicos();
    const acoesConsulta = el.querySelector('[data-consulta-acoes]');
    // a resposta pode chegar depois que o usuário saiu do formulário: só atualiza se ele ainda estiver na tela
    api.get('/hub/empresas/consulta-cnpj').then((r) => { if (acoesConsulta.isConnected) acoesConsulta.hidden = !(r.ok && r.data.disponivel); });

    function mostrarPublicos() {
      areaPub.innerHTML = publicos ? cartaoPublicos(publicos) : '';
    }

    el.querySelector('[data-consultar]').onclick = async (ev) => {
      const cnpj = (f.cnpj.value || '').replace(/[^0-9A-Za-z]/g, '').toUpperCase();
      if (cnpj.length !== 14) { stConsulta.innerHTML = '<div class="erro-caixa">Digite os 14 caracteres do CNPJ antes de consultar.</div>'; return; }
      const b = ev.currentTarget;
      b.disabled = true;
      stConsulta.innerHTML = '<div class="carregando"><div class="giro"></div>Consultando o CNPJ...</div>';
      const r = await api.get('/hub/empresas/consulta-cnpj/' + encodeURIComponent(cnpj));
      b.disabled = false;
      if (!r.ok) {
        // erro de consulta não trava o cadastro: a mensagem explica e o formulário continua editável
        stConsulta.innerHTML = Hub.problema(r, 'Consulta do CNPJ não concluída');
        return;
      }
      stConsulta.innerHTML = '';
      const p = r.data;
      const end = p.endereco || {};
      const preenchidos = [];
      const substituir = !e || confirm('Atualizar razão social, nome fantasia e município com os dados públicos do CNPJ?\n(O regime e as demais particularidades só mudam se estiverem em branco.)');
      if (substituir) {
        if (p.razaoSocial) { f.razaoSocial.value = p.razaoSocial; preenchidos.push('razão social'); }
        if (p.nomeFantasia) { f.nomeFantasia.value = p.nomeFantasia; preenchidos.push('nome fantasia'); }
        if (end.uf && end.codigoMunicipioIbge) { loc.pronto.then(() => loc.definir(end.uf, end.codigoMunicipioIbge)); preenchidos.push('município'); }
      }
      if (!f.regime.value && p.regimeSugerido) {
        f.regime.value = p.regimeSugerido.regime;
        if (p.regimeSugerido.regimeApuracao) f.regimeApuracao.value = p.regimeSugerido.regimeApuracao;
        ajustar();
        preenchidos.push('regime');
      }
      publicos = p;
      mostrarPublicos();
      Hub.toast(preenchidos.length ? `Dados do CNPJ carregados (${preenchidos.join(', ')}). Confira e salve.` : 'Dados do CNPJ carregados. Confira e salve.');
    };

    function dados() {
      const c = comp.lerCampos(f);
      const l = loc.valor();
      const aliquotas = {};
      f.querySelectorAll('[data-anexo]').forEach((i) => {
        const n = Hub.numero(i.value);
        if (n === null) return;
        (aliquotas[i.dataset.anexo] = aliquotas[i.dataset.anexo] || {})[i.dataset.campo] = String(n);
      });
      return {
        cnpj: c.cnpj, razaoSocial: c.razaoSocial, nomeFantasia: c.nomeFantasia || null,
        uf: l.uf, municipio: l.municipio,
        regime: c.regime || null, regimeApuracao: c.regimeApuracao || null,
        ibscbsForaSimples: !!c.ibscbsForaSimples, fatorR: !!c.fatorR, sublimiteExcedido: !!c.sublimiteExcedido,
        atividadeSimples: c.atividadeSimples || null, aliquotasSimples: aliquotas,
        documentoPadrao: c.documentoPadrao || null, cClassTribPadrao: c.cClassTribPadrao || null, observacoes: c.observacoes || null,
        dadosCadastrais: publicos,
      };
    }

    f.onsubmit = async (ev) => {
      ev.preventDefault();
      const erro = el.querySelector('[data-erro]');
      erro.innerHTML = '';
      const d = dados();
      if (!e && !d.cnpj) { erro.innerHTML = '<div class="erro-caixa">Informe o CNPJ.</div>'; return; }
      if (!d.razaoSocial) { erro.innerHTML = '<div class="erro-caixa">Informe a razão social.</div>'; return; }
      if (d.uf && !d.municipio) { erro.innerHTML = '<div class="erro-caixa">Selecione o município da UF escolhida (ou deixe a UF em branco).</div>'; return; }
      const r = e ? await api.put('/hub/empresas/' + e.id, d) : await api.post('/hub/empresas', d);
      if (!r.ok) { erro.innerHTML = Hub.problema(r, 'Cadastro não salvo'); return; }
      E().invalidar();
      Hub.toast(e ? 'Cadastro atualizado.' : 'Empresa cadastrada.');
      if (e) formulario(el, e.id); else Hub.ir('empresas', { id: r.data.id });
    };

    const simular = el.querySelector('[data-simular]');
    if (simular) {
      simular.onclick = () => {
        try { localStorage.setItem('hub.empresaSimulacao', String(e.id)); } catch { /* sem armazenamento */ }
        const destino = E().ehSimples(e) && !e.ibscbsForaSimples ? 'calc-sn' : 'calc-rg';
        if (!Hub.modulos.some((m) => m.rota === destino)) { Hub.toast('O simulador deste regime não está liberado para o seu usuário.', 'erro'); return; }
        Hub.ir(destino);
      };
    }
    const excluir = el.querySelector('[data-excluir]');
    if (excluir) {
      excluir.onclick = async () => {
        if (!confirm(`Excluir o cadastro de ${e.razaoSocial}? As particularidades informadas serão perdidas. ` +
          'Se um SPED/XML desta empresa for importado de novo, o hub volta a perguntar se ela deve ser adicionada.')) return;
        const r = await api.del('/hub/empresas/' + e.id);
        if (!r.ok) { Hub.modal(Hub.problema(r, 'Não foi possível excluir')); return; }
        E().invalidar();
        Hub.toast('Cadastro excluído.');
        Hub.ir('empresas');
      };
    }
  }
})();
