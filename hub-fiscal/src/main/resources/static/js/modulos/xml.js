/* Validação de XML (grupo IBS/CBS ou nota completa) contra os XSD oficiais. */
'use strict';

(() => {
  const { esc, api, comp } = Hub;

  Hub.registrar({
    rota: 'xml-validar',
    titulo: 'Validar XML no leiaute',
    grupo: 'Documentos XML',
    icone: '✅',
    ordem: 1,
    etiquetas: ['Regime Regular', 'Simples'],
    descricao: 'Valida o grupo de tributação IBS/CBS ou a nota completa contra os schemas (XSD) das notas técnicas vigentes.',
    render(el) {
      el.innerHTML = comp.cabecalho('Validar XML no leiaute',
        'Usa os schemas oficiais embutidos na calculadora. "Grupo" valida só os grupos de tributação IBS/CBS dos itens; "Nota" valida o documento completo. ' +
        'Cole a nota inteira como baixada (nfeProc), só o grupo NFe ou só os grupos IBSCBS: na NF-e e na NFC-e o hub monta o formato que o validador oficial exige.') +
        `<div class="card"><div class="grade g4">
          ${comp.campo('Tipo de documento', '<select name="tipo"><option value="nfe">Carregando...</option></select>')}
          ${comp.campo('O que validar', '<select name="subtipo"><option value="grupo">Grupo de tributação</option><option value="nota">Nota completa</option></select>')}
        </div>
        <div class="u-mt-12" data-up></div>
        <div class="campo u-mt-12"><label>…ou cole o XML</label><textarea name="xml" rows="12" placeholder="&lt;nfeProc ...&gt; (nota inteira), &lt;NFe ...&gt; ou &lt;IBSCBS&gt;...&lt;/IBSCBS&gt;"></textarea></div>
        <div class="acoes u-mt-12"><button class="btn" data-ok>Validar</button></div></div>
        <div data-res></div>`;
      const selTipo = el.querySelector('[name=tipo]');
      (async () => {
        const r = await Hub.getCache(api.rg('/calculadora/xml/validate'));
        if (r.ok) selTipo.innerHTML = r.data.map((t) => `<option value="${esc(t.mnemonico)}">${esc(t.nome)} – NT ${esc(t.versaoNotaTecnica)}</option>`).join('');
      })();
      const txt = el.querySelector('[name=xml]');
      comp.upload(el.querySelector('[data-up]'), {
        multiplo: false, aceita: '.xml,.XML', titulo: 'Arraste o XML aqui ou clique para selecionar',
        aoMudar: async (fs) => { if (fs[0]) txt.value = await fs[0].text(); },
      });
      el.querySelector('[data-ok]').onclick = async () => {
        const res = el.querySelector('[data-res]');
        if (!txt.value.trim()) { Hub.toast('Informe o XML.', 'erro'); return; }
        Hub.carregando(res, 'Validando...');
        const q = new URLSearchParams({ tipo: selTipo.value, subtipo: el.querySelector('[name=subtipo]').value });
        const r = await api.post('/hub/xml/validar?' + q, txt.value, { contentType: 'application/xml' });
        if (!r.ok) {
          res.innerHTML = `<div class="card">${Hub.problema(r, 'Não foi possível validar')}</div>`;
          return;
        }
        const ajuste = r.data.ajuste ? `<p class="sutil u-mt-8">${esc(r.data.ajuste)}</p>` : '';
        res.innerHTML = r.data.valido
          ? `<div class="card"><div class="ok-caixa"><strong>XML válido</strong> no leiaute selecionado.</div>${ajuste}</div>`
          : `<div class="card"><div class="erro-caixa"><strong>XML inválido</strong> no leiaute selecionado.
              <p>${esc(r.data.mensagem || 'O validador oficial recusou o XML.')}</p>
              <p class="sutil">A mensagem do validador oficial indica a regra do leiaute que não foi atendida (campo obrigatório
              ausente, formato, ordem das tags) e o valor recusado.${r.data.ajuste ? ' A linha e a coluna se referem ao XML montado pelo hub, não ao texto colado: procure no seu XML o campo e o valor citados.' : ' A linha e a coluna se referem ao XML informado.'}</p></div>${ajuste}</div>`;
      };
    },
  });
})();
