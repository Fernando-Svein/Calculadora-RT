/*
  Cenário da CBS: seletor no topo ("Oficial" × cenário, ex.: TCU 11,3%) – ÚNICA fonte da alíquota de CBS nas telas.
  Simulador, pedágio, comparador, alíquotas de referência, auditoria e projeção leem daqui e se recalculam sozinhos
  quando o seletor muda (aoMudar). Nenhuma tela tem seletor ou alíquota de CBS própria.
  A escolha fica no navegador (vale em todas as telas e entre visitas). A reescala é feita pelo servidor
  (/hub/cenario-cbs), sobre a resposta oficial. Configuração: hub.cenario-cbs no application.yml.
*/
'use strict';

(() => {
  const CHAVE = 'hub.cenarioCbs';
  let config = { disponivel: false, nominalOficial: 8.8 };

  const escolha = {
    ler() { try { return localStorage.getItem(CHAVE); } catch (e) { return null; } },
    gravar(v) { try { localStorage.setItem(CHAVE, v); } catch (e) { /* navegador sem armazenamento */ } },
  };

  /** O usuário escolheu o cenário (e ele está configurado no servidor)? */
  function ativo() {
    return !!config.disponivel && escolha.ler() === 'cenario';
  }

  /** Ano de uma data AAAA-MM-DD (ou dhFatoGerador); null sem data. */
  const anoDe = (data) => (data && /^\d{4}/.test(String(data)) ? Number(String(data).substring(0, 4)) : null);

  /**
   * CBS do cenário na data: a de referência (ex.: TCU 11,3%) e, em 2027 e 2028, reduzida em 0,1 ponto percentual
   * (ADCT, art. 127; a redução vem do servidor, em reducao20272028).
   */
  function aliquotaCenario(data) {
    const ano = anoDe(data);
    const ref = Number(config.aliquota);
    if (ano !== 2027 && ano !== 2028) return ref;
    // em centésimos, para não sair 11.200000000000001
    return Math.max(0, Math.round((ref - Number(config.reducao20272028 || 0)) * 100) / 100);
  }

  /**
   * CBS nominal de 2027 em diante (a calculadora exige informada): a do cenário na data, ou com "Oficial" a
   * configurada em hub.cenario-cbs.nominal-oficial (a base oficial não publica alíquota de referência para esses anos).
   */
  function aliquotaNominal(data) {
    return ativo() ? aliquotaCenario(data) : Number(config.nominalOficial || 8.8);
  }

  /** Nome curto do que está valendo, para as telas: "Cenário TCU – 11,3%" ou "Oficial". */
  function descricao() {
    return ativo() ? `${config.rotulo || 'Cenário'} – ${Hub.fmt.pct(config.aliquota)}` : 'Oficial (calculadora da Receita)';
  }

  /** Avisa as telas abertas: cada uma se recalcula (aoMudar). */
  function avisarTelas() {
    window.dispatchEvent(new CustomEvent('hub:cenario-cbs', { detail: { ativo: ativo() } }));
  }

  function montarSeletor() {
    const alvo = document.getElementById('cenarioCbs');
    if (!alvo || !config.disponivel) return;
    alvo.hidden = false;
    alvo.innerHTML = `<label title="Alíquota da CBS em todo o hub: simulador, pedágio, comparador, alíquotas, auditoria e projeção">
        <span class="cenario-rotulo">CBS</span>
        <select aria-label="Alíquota da CBS em todo o hub">
          <option value="oficial">Oficial (calculadora da Receita)</option>
          <option value="cenario">${Hub.esc(config.rotulo || 'Cenário')} – ${Hub.esc(Hub.fmt.pct(config.aliquota))}</option>
        </select></label>`;
    const sel = alvo.querySelector('select');
    // tela estreita (celular): o seletor tem 150 px e o texto inteiro ficava cortado ("Oficial (calculador…")
    const opcoes = [...sel.options].map((o) => ({ o, longo: o.textContent }));
    const curto = { oficial: 'Oficial', cenario: `${(config.rotulo || 'Cenário').replace(/^Cenário\s+/i, '')} ${Hub.fmt.pct(config.aliquota)}` };
    const estreita = window.matchMedia('(max-width: 900px)');
    const textos = () => opcoes.forEach(({ o, longo }) => { o.textContent = estreita.matches ? curto[o.value] : longo; o.title = longo; });
    textos();
    estreita.addEventListener('change', textos);
    const marcar = () => alvo.classList.toggle('ativo', ativo());
    sel.value = ativo() ? 'cenario' : 'oficial';
    marcar();
    sel.onchange = () => {
      escolha.gravar(sel.value);
      marcar();
      avisarTelas();
      Hub.toast(ativo()
        ? `CBS de ${Hub.fmt.pct(config.aliquota)} (${config.rotulo}) em todo o hub: os resultados abertos foram recalculados.`
        : 'CBS oficial em todo o hub: os resultados abertos foram recalculados.');
    };
    // outra aba do navegador trocou o cenário: acompanha (a escolha é uma só)
    window.addEventListener('storage', (e) => {
      if (e.key !== CHAVE) return;
      sel.value = ativo() ? 'cenario' : 'oficial';
      marcar();
      avisarTelas();
    });
  }

  /**
   * Chama fn quando o seletor mudar, enquanto el estiver na tela (sai sozinho depois). Uma inscrição por
   * elemento: chamar de novo com o mesmo el troca a função, sem acumular ouvintes.
   */
  function aoMudar(el, fn) {
    if (el._ouvinteCbs) window.removeEventListener('hub:cenario-cbs', el._ouvinteCbs);
    const h = () => {
      if (!el.isConnected) { window.removeEventListener('hub:cenario-cbs', h); el._ouvinteCbs = null; return; }
      fn(ativo());
    };
    el._ouvinteCbs = h;
    window.addEventListener('hub:cenario-cbs', h);
  }

  /** Promessa resolvida quando a configuração do servidor foi lida. */
  const pronto = fetch('/hub/cenario-cbs', { headers: { Accept: 'application/json' } })
    .then((r) => (r.ok ? r.json() : config))
    .then((c) => { config = c; montarSeletor(); })
    .catch(() => { /* sem cenário: o seletor fica oculto */ });

  /**
   * Reescala a CBS de uma resposta oficial. tipo: 'regime-geral' | 'pedagio'.
   * data (AAAA-MM-DD): data do fato gerador, obrigatória no regime-geral (alíquota de referência oficial).
   * Devolve a resposta da chamada ({ ok, data, ... }), como Hub.api.
   */
  function aplicar(tipo, dadosOficiais, data) {
    return Hub.api.post(`/hub/cenario-cbs/${tipo}${data ? '?data=' + encodeURIComponent(data) : ''}`, dadosOficiais);
  }

  /** Aviso a mostrar junto do resultado quando ele foi reescalado (vazio se não foi). */
  function aviso(dados) {
    const c = dados && dados.cenarioCbs;
    if (!c) return '';
    const oficial = c.aliquotaOficial !== undefined ? ` em vez da alíquota oficial de ${Hub.fmt.pct(c.aliquotaOficial)}` : '';
    const extras = (c.avisos || []).length ? `<ul>${c.avisos.map((a) => `<li>${Hub.esc(a)}</li>`).join('')}</ul>` : '';
    return `<div class="aviso"><strong>${Hub.esc(c.rotulo)}: CBS calculada a ${Hub.fmt.pct(c.aliquota)}${oficial}.</strong>
      Simulação: não use estes valores em documentos fiscais. Base, IBS, classificação e validações são os da calculadora oficial;
      o hub recalculou só a CBS (alíquota × (1 − redução) × base).${extras}</div>`;
  }

  /**
   * Campo da alíquota nominal da CBS (2027 em diante): só leitura, preenchido pelo seletor do topo e acompanhando
   * a troca. Sem alíquota de CBS editável em tela: o seletor é a única fonte.
   */
  function ligarCampoNominal(input, campoData) {
    input.readOnly = true;
    input.title = 'Definida pelo seletor CBS no topo da página';
    const ajustar = () => {
      // a tela foi trocada: o campo saiu do documento e o ouvinte deixa de existir (evita acumular um por visita)
      if (!input.isConnected) { window.removeEventListener('hub:cenario-cbs', ajustar); return; }
      const data = campoData ? campoData.value : null;
      input.value = String(aliquotaNominal(data)).replace('.', ',');
      const ajuda = input.closest('.campo') && input.closest('.campo').querySelector('.ajuda-cbs');
      const reduzida = ativo() && aliquotaCenario(data) !== Number(config.aliquota);
      const texto = ativo() ? `${config.rotulo} (seletor CBS do topo)${reduzida
        ? ` – ${Hub.fmt.pct(config.aliquota)} menos 0,1 ponto em 2027 e 2028 (ADCT, art. 127)` : ''}`
        : 'Oficial: a base não publica a CBS de 2027 em diante; valor de hub.cenario-cbs.nominal-oficial (seletor CBS do topo)';
      if (ajuda) ajuda.textContent = texto;
      else if (input.closest('.campo')) input.closest('.campo').insertAdjacentHTML('beforeend', `<span class="ajuda sutil ajuda-cbs">${Hub.esc(texto)}</span>`);
    };
    pronto.then(ajustar);
    window.addEventListener('hub:cenario-cbs', ajustar);
    // a alíquota depende do ano (2027 e 2028 têm a redução): acompanha a data da operação
    if (campoData) {
      campoData.addEventListener('change', ajustar);
      campoData.addEventListener('input', ajustar);
    }
  }

  Hub.cenarioCbs = {
    pronto, ativo, aplicar, aviso, ligarCampoNominal, aoMudar, aliquotaNominal, aliquotaCenario, descricao,
    disponivel: () => !!config.disponivel, rotulo: () => config.rotulo, aliquota: () => config.aliquota,
  };
})();
