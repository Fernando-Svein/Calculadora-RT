"""Telas do hub no navegador (Chrome via Playwright) contra uma cópia de TESTE do hub (banco de usuários vazio).

Percorre login/primeiro acesso, todas as telas (sem erro de JavaScript, bloqueio de CSP ou 5xx), os fluxos de lote,
simulador, usuários e tema, o celular e, por fim, o teste de XSS: notas com HTML/JavaScript em todos os campos
mostrados (nfe-xss.xml) não podem executar nada.

Preparação (uma vez):  python -m venv venv && venv/Scripts/pip install playwright   (usa o Chrome instalado)
Uso:  python testes/navegador/telas.py <url do hub de teste> <pasta de capturas>
      ex.: python testes/navegador/telas.py http://127.0.0.1:8091 %TEMP%/capturas
Hub na VPS: abra um túnel (plink -L 8091:127.0.0.1:8091 ...) para uma cópia isolada, nunca o hub em uso."""
import json, re, sys, time
from pathlib import Path
from playwright.sync_api import sync_playwright

BASE, FOTOS = sys.argv[1].rstrip("/"), Path(sys.argv[2])
AQUI = Path(__file__).resolve().parent
RAIZ = AQUI.parent.parent
CONFERENCIA = RAIZ / "scripts" / "linux" / "testes" / "nfe-classificacao-conferencia.xml"
AUDITORIA = RAIZ / "testes" / "dados" / "nfe-auditoria-cenario.xml"
ATAQUES = [AQUI / "nfe-xss.xml", RAIZ / "testes" / "dados" / "nfe-ibscbs.xml"]
FOTOS.mkdir(parents=True, exist_ok=True)
ROTAS = ["", "ajuda", "status", "empresas", "classificar-item", "tabela-cclasstrib", "aliquotas", "atividades-simples", "nfse",
         "dados-abertos", "erros", "calc-rg", "bases", "pedagio", "calc-sn", "comparador", "reforma-simples", "precificacao",
         "lote-classificacao",
         "lote-auditoria", "xml-validar", "usuarios", "logo"]
res, problemas = [], []


def ok(nome, cond, det=""):
    res.append(bool(cond))
    print(("    OK  " if cond else "    !!  ") + nome + ("" if cond else f"\n        -> {str(det)[:500]}"))


def vigiar(page, onde):
    """Erros de JavaScript, bloqueios de CSP e respostas 5xx viram problemas do contexto atual."""
    def console(msg):
        t = msg.text
        if "kaspersky-labs.com" in t:
            return  # script que o antivírus do computador injeta nas páginas: a CSP do hub o bloqueia, como deve
        if msg.type == "error" and not re.search(r"status of (401|404|422)", t):
            problemas.append((onde[0], "console", t[:300]))
        if "Content Security Policy" in t or "Refused to" in t:
            problemas.append((onde[0], "CSP", t[:300]))
    page.on("console", console)
    page.on("pageerror", lambda e: problemas.append((onde[0], "erro JS", (str(e) + " | " + " ".join(
        l.strip() for l in (e.stack or "").splitlines()[1:3]))[:400])))
    page.on("response", lambda r: r.status >= 500 and problemas.append((onde[0], f"HTTP {r.status}", r.url)))


def sem_erro(page):
    return page.locator(".erro-caixa").count() == 0


with sync_playwright() as p:
    nav = p.chromium.launch(channel="chrome", headless=True)
    ctx = nav.new_context(viewport={"width": 1366, "height": 860}, accept_downloads=True, locale="pt-BR")
    page = ctx.new_page()
    onde = ["login"]
    vigiar(page, onde)

    print("\n==> Login e primeiro acesso")
    page.goto(BASE + "/")
    page.wait_for_url(re.compile(r"login\.html"))
    page.wait_for_selector("#fPrimeiro:not([hidden]), #fLogin:not([hidden])")
    if page.locator("#fPrimeiro").is_visible():
        page.fill("#pNome", "Administrador Teste"); page.fill("#pUsuario", "adm.tela")
        page.fill("#pSenha", "Teste12345"); page.fill("#pSenha2", "Teste12345")
        page.locator("#fPrimeiro button[type=submit]").click()
    else:
        page.fill("#lUsuario", "adm.tela"); page.fill("#lSenha", "Teste12345"); page.locator("#fLogin button[type=submit]").click()
    page.wait_for_selector("#menu .menu-item", timeout=30000)
    ok("login leva ao hub com o menu carregado", page.locator("#menu .menu-item").count() >= 15, page.url)
    page.screenshot(path=FOTOS / "00-inicio.png", full_page=True)

    print("\n==> Todas as telas abrem sem erro de JavaScript nem bloqueio da política de segurança")
    for i, rota in enumerate(ROTAS):
        onde[0] = rota or "inicio"
        antes = len(problemas)
        page.goto(f"{BASE}/#/{rota}")
        page.wait_for_load_state("networkidle")
        time.sleep(0.4)
        conteudo = page.locator("#conteudo").inner_text().strip()
        page.screenshot(path=FOTOS / f"{i + 1:02d}-{onde[0]}.png", full_page=True)
        novos = problemas[antes:]
        ok(f"{onde[0]:20} abre ({len(conteudo)} caracteres de conteúdo)", conteudo and sem_erro(page) and not novos,
           novos or page.locator(".erro-caixa").all_inner_texts())

    print("\n==> Fluxos principais")
    onde[0] = "classificar-item"
    page.goto(f"{BASE}/#/classificar-item"); page.wait_for_load_state("networkidle")
    page.fill("input[name=codigo]", "10063021"); page.keyboard.press("Enter")
    page.locator("#conteudo").get_by_text("200003").first.wait_for(timeout=30000)
    ok("consulta do NCM 10063021 mostra a classificação 200003 (cesta básica)", sem_erro(page))
    page.screenshot(path=FOTOS / "30-ncm-arroz.png", full_page=True)

    onde[0] = "lote-classificacao"
    page.goto(f"{BASE}/#/lote-classificacao"); page.wait_for_load_state("networkidle")
    page.set_input_files("#conteudo input[type=file]", str(CONFERENCIA))
    page.locator("[data-proc]").click()
    page.wait_for_selector("[data-erp]", timeout=120000)
    try:
        page.locator("#modal [data-agora-nao]").wait_for(timeout=8000)
        page.locator("#modal [data-agora-nao]").click()
    except Exception:
        pass  # o arquivo de teste usa CNPJ fictício (inválido): o hub não oferece cadastrar
    texto = page.locator("#conteudo").inner_text()
    ok("lote de classificação processado pela tela, com contadores e resultado", "Divergente" in texto and "Resultado" in texto)
    with page.expect_download() as d1:
        page.locator("[data-xlsx]").click()
    with page.expect_download() as d2:
        page.locator("[data-erp]").click()
    f1, f2 = d1.value, d2.value
    ok(f"botões baixam as duas planilhas ({f1.suggested_filename}, {f2.suggested_filename})",
       f1.suggested_filename.endswith(".xlsx") and "parametrizacao" in f2.suggested_filename)
    page.screenshot(path=FOTOS / "31-lote-classificacao.png", full_page=True)
    linha = page.locator("table.tab tbody tr.clicavel").first
    linha.focus(); page.keyboard.press("Enter")
    ok("linha da tabela abre o detalhe pelo teclado (Enter)", page.locator("tr.detalhe").count() == 1)
    cab = page.locator("table.tab thead th.ord").first
    cab.focus(); page.keyboard.press("Enter")
    ok("cabeçalho ordena pelo teclado (aria-sort)", cab.get_attribute("aria-sort") in ("ascending", "descending"))
    page.goto(f"{BASE}/#/"); page.wait_for_load_state("networkidle")
    page.goto(f"{BASE}/#/lote-classificacao"); page.wait_for_selector("text=Último processamento", timeout=20000)
    ok("voltar à tela reabre o último resultado", page.locator("[data-erp]").count() == 1)

    onde[0] = "lote-auditoria"
    page.goto(f"{BASE}/#/lote-auditoria"); page.wait_for_load_state("networkidle")
    page.set_input_files("#conteudo input[type=file]", str(AUDITORIA))
    page.locator("[data-proc]").click()
    page.wait_for_selector("[data-xlsx]", timeout=120000)
    if page.locator("#modal [data-agora-nao]").is_visible():
        page.locator("#modal [data-agora-nao]").click()
    ok("auditoria processada pela tela", "OK" in page.locator("#conteudo").inner_text() and sem_erro(page))
    page.screenshot(path=FOTOS / "32-lote-auditoria.png", full_page=True)

    onde[0] = "calc-rg"
    page.goto(f"{BASE}/#/calc-rg"); page.wait_for_load_state("networkidle")
    page.locator("[data-calc]").click()
    page.wait_for_load_state("networkidle"); time.sleep(1)
    texto = page.locator("#conteudo").inner_text()
    ok("simulador Regime Regular responde ao Calcular (resultado ou orientação)", sem_erro(page) or "Preencha" in texto)
    page.screenshot(path=FOTOS / "33-calc-rg.png", full_page=True)

    onde[0] = "usuarios"
    page.goto(f"{BASE}/#/usuarios"); page.wait_for_load_state("networkidle")
    page.locator("[data-novo]").click()
    page.fill("input[name=nome]", "Colaborador Tela"); page.fill("input[name=login]", "colab.tela")
    page.locator(".modal button[type=submit], .modal [data-salvar]").first.click()
    page.wait_for_selector("text=senha provisória", timeout=15000)
    ok("cadastro de usuário mostra a senha provisória", True)
    page.screenshot(path=FOTOS / "34-usuario-criado.png", full_page=True)
    page.keyboard.press("Escape")

    onde[0] = "tema"
    page.goto(f"{BASE}/#/"); page.wait_for_load_state("networkidle")
    tema0 = page.evaluate("document.documentElement.dataset.tema || ''")
    page.locator("[data-alternar-tema]").click(); time.sleep(0.3)
    tema1 = page.evaluate("document.documentElement.dataset.tema || ''")
    ok(f"botão de tema alterna claro/escuro ({tema0 or 'padrão'} → {tema1})", tema0 != tema1)
    page.screenshot(path=FOTOS / "35-tema-escuro.png", full_page=True)

    print("\n==> Celular (390 × 844): menu e telas sem rolagem horizontal")
    cel = nav.new_context(viewport={"width": 390, "height": 844}, storage_state=ctx.storage_state(), is_mobile=True)
    pc = cel.new_page(); onde2 = ["celular"]; vigiar(pc, onde2)
    for rota in ("", "lote-classificacao", "calc-rg", "tabela-cclasstrib", "comparador", "usuarios"):
        onde2[0] = "celular/" + (rota or "inicio")
        pc.goto(f"{BASE}/#/{rota}"); pc.wait_for_load_state("networkidle"); time.sleep(0.3)
        largura = pc.evaluate("[document.documentElement.scrollWidth, window.innerWidth]")
        pc.screenshot(path=FOTOS / f"40-celular-{rota or 'inicio'}.png", full_page=True)
        ok(f"celular {rota or 'inicio':20} sem rolagem horizontal ({largura[0]}px de {largura[1]}px)", largura[0] <= largura[1] + 1, largura)
    pc.locator("#btnMenu").click(); time.sleep(0.4)
    ok("menu abre no celular", pc.locator("#menu .menu-item").first.is_visible())

    print("\n==> XSS: HTML/JavaScript dentro das notas não executa em nenhuma tela")
    alertas, textos = [], []
    page.on("dialog", lambda d: (alertas.append(d.message), d.dismiss()))
    INJETADOS = ("#conteudo script, #conteudo iframe, #conteudo svg[onload], #conteudo img[onerror], "
                 "#conteudo a[href^='javascript'], #conteudo details[ontoggle], #modal img[onerror], #modal script")
    for tela, botao in (("lote-classificacao", "[data-proc]"), ("lote-auditoria", "[data-proc]"), ("xml-validar", "[data-ok]")):
        onde[0] = "xss/" + tela
        page.goto(f"{BASE}/#/{tela}"); page.wait_for_load_state("networkidle")
        entrada = page.locator("#conteudo input[type=file]").first
        varios = entrada.evaluate("e => e.multiple")
        entrada.set_input_files([str(a) for a in ATAQUES] if varios else str(ATAQUES[0]))
        page.locator(botao).first.click()
        page.wait_for_load_state("networkidle"); time.sleep(3)
        if page.locator("#modal [data-agora-nao]").is_visible():
            page.locator("#modal [data-agora-nao]").click()
        for linha in page.locator("table.tab tbody tr.clicavel").all()[:6]:
            linha.click(); time.sleep(0.2)  # abre os detalhes, onde aparecem descrição, emitente e destinatário
        texto = page.locator("#conteudo").inner_text()
        textos.append(texto)
        page.screenshot(path=FOTOS / f"50-xss-{tela}.png", full_page=True)
        injetados = page.locator(INJETADOS).count()
        xss = page.evaluate("window.__xss || null")
        ok(f"{tela:20} mostra as cargas como texto e nada executa (marca: {xss}, injetados: {injetados}, alertas: {len(alertas)})",
           xss is None and injetados == 0 and not alertas,
           {"marca": xss, "injetados": injetados, "alertas": alertas, "texto": texto[:200]})
    ok("as cargas aparecem como texto nas telas (o teste realmente exibiu o conteúdo das notas)",
       any("onerror" in t or "<script>" in t for t in textos), [t[:150] for t in textos])

    print("\n==> Sair")
    onde[0] = "sair"
    if page.locator("#modal").is_visible():
        ok("nenhuma janela aberta sozinha antes de sair", False, page.locator("#modal").inner_text()[:300])
        page.screenshot(path=FOTOS / "90-janela-aberta.png", full_page=True)
        page.keyboard.press("Escape")
    page.locator(".usuario-btn").click(); page.locator("[data-u=sair]").click()
    page.wait_for_url(re.compile(r"login\.html"), timeout=15000)
    page.goto(f"{BASE}/#/usuarios")
    ok("depois de sair, as telas voltam ao login", "login.html" in page.url or page.locator("#fLogin").count() == 1, page.url)
    nav.close()

print(f"\nProblemas de JavaScript/CSP/servidor registrados: {len(problemas)}")
for pr in problemas[:30]:
    print("   ", pr)
ok("nenhum erro de JavaScript, bloqueio de CSP ou erro 5xx em todo o percurso", not problemas, problemas[:5])
print(f"\n{sum(res)}/{len(res)} verificações OK | capturas em {FOTOS}")
