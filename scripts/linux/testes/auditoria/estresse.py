"""Estresse, estabilidade e vazamento de memória de uma cópia de TESTE do hub (nunca o hub em uso).

Uso: python3 estresse.py <url> <usuario admin> <senha> <minutos de carga> <fases, ex.: 123>
  1 caches que crescem com o uso | 2 carga contínua mista (8 usuários) | 3 dois SPEDs de 250 MB ao mesmo tempo
  Cria os usuários carga0..carga11 (perfil administrador). Memória: contêiner HUB_CONTAINER, ver README.md."""
import json, os, random, re, statistics, subprocess, sys, threading, time, datetime as dt
from concurrent.futures import ThreadPoolExecutor
sys.path.insert(0, sys.path[0])
# contêiner da instalação de teste (memória lida com jcmd); sem ele, as colunas de memória saem -1
CONT = os.environ.get("HUB_CONTAINER", "hubaudit")
from hubcli import Hub
_argv = sys.argv
from pathlib import Path
EXEMPLOS = str(Path(__file__).resolve().parents[4] / "hub-fiscal" / "exemplos")
sys.argv = [_argv[0], _argv[1], _argv[2], _argv[3], EXEMPLOS, ""]  # lote.py sem nenhuma seção: só os geradores
import lote as L
sys.argv = _argv

URL, ADM, SEN, MIN, FASES = sys.argv[1], sys.argv[2], sys.argv[3], float(sys.argv[4]), sys.argv[5]
R = {"fases": {}}
JCMD = "/opt/hub-fiscal/tools/java-atual/bin/jcmd"


def sh(c):
    return subprocess.run(c, shell=True, capture_output=True, text=True).stdout


def pid():
    return sh(f"docker exec {CONT} systemctl show -p MainPID --value hubfiscal").strip()


def jcmd(p, cmd):
    return sh(f"docker exec {CONT} nsenter -t {p} -m -- runuser -u hubfiscal -- {JCMD} {p} {cmd}")


def mem(gc=True):
    p = pid()
    if gc:
        jcmd(p, "GC.run")
    m = re.search(r"committed (\d+)K, used (\d+)K", jcmd(p, "GC.heap_info"))
    st = sh(f"docker exec {CONT} ps -o rss=,nlwp= -p {p}").split()
    return {"heapMB": int(m.group(2)) // 1024 if m else -1, "comprometidoMB": int(m.group(1)) // 1024 if m else -1,
            "rssMB": int(st[0]) // 1024 if st else -1, "threads": int(st[1]) if len(st) > 1 else -1, "pid": p}


def histograma(n=30):
    linhas = jcmd(pid(), "GC.class_histogram").splitlines()
    out = {}
    for ln in linhas[2:2 + n]:
        c = ln.split()
        if len(c) >= 4:
            out[c[3]] = (int(c[1]), int(c[2]))
    return out


adm = Hub(URL, ADM, SEN)


def usuario(i):
    login = f"carga{i}"
    st, r = adm.json("POST", "/admin/usuarios", {"login": login, "nome": f"Carga {i}", "perfil": "ADMIN", "permissoes": []})
    if st != 200:  # já existe: redefine
        lst = adm.json("GET", "/admin/usuarios")[1]
        uid = next(u["id"] for u in lst if u["login"] == login)
        r = adm.json("POST", f"/admin/usuarios/{uid}/redefinir-senha")[1]
    h = Hub(URL, login, r["senhaProvisoria"])
    nova = f"Carga{i}senha2026"
    st, _ = h.json("POST", "/auth/senha", {"senhaAtual": r["senhaProvisoria"], "novaSenha": nova})
    assert st in (200, 204), st
    return Hub(URL, login, nova)


def calc_corpo():
    b = round(random.uniform(1, 5000), 2)
    return {"id": "c", "versao": "1.0.0", "dhFatoGerador": "2026-11-10T10:00:00-03:00", "municipio": 3550308, "uf": "SP", "tpDoc": 55,
            "itens": [{"numero": 1, "ncm": "73181500", "cst": "000", "cClassTrib": "000001", "baseCalculo": b}]}


# ------------------------------------------------------------------ fase 1: crescimento de caches
if "1" in FASES:
    print("==> Fase 1: caches que crescem com o uso")
    h = adm
    m0 = mem()
    print("   base:", m0)
    t0 = time.time()

    def q(i):
        cod = f"{random.randint(0, 99999999):08d}"
        d = dt.date(2026, 1, 1) + dt.timedelta(days=random.randint(0, 364))
        return h.req("GET", f"/hub/ncm/{cod}?data={d}")[0]

    with ThreadPoolExecutor(16) as ex:
        cods = list(ex.map(q, range(20000)))
    m1 = mem()
    print(f"   20.000 consultas de NCM (códigos/datas aleatórios) em {time.time() - t0:.0f}s, status {dict((c, cods.count(c)) for c in set(cods))}: {m1}")
    t0 = time.time()
    st = [h.req("GET", f"/hub/classificacao/000001?data={dt.date(2026, 1, 1) + dt.timedelta(days=i)}")[0] for i in range(365)]
    m2 = mem()
    print(f"   365 datas na tabela de classificação em {time.time() - t0:.0f}s, status {dict((c, st.count(c)) for c in set(st))}: {m2}")
    R["fases"]["1"] = {"base": m0, "apos20milNcm": m1, "apos365datas": m2,
                       "crescimentoNcmMB": m1["heapMB"] - m0["heapMB"], "crescimentoDatasMB": m2["heapMB"] - m1["heapMB"]}

# ------------------------------------------------------------------ fase 2: carga contínua mista
if "2" in FASES:
    print(f"==> Fase 2: carga contínua mista por {MIN:.0f} min (8 usuários)")
    hist0 = histograma(40)
    usuarios = [usuario(i) for i in range(8)]
    xml5 = L.nfe(n_itens=5)
    lat = {k: [] for k in ("calculo", "ncm", "lote", "excel", "erp", "auditoria")}
    erros = {}
    trava = threading.Lock()
    fim = time.time() + MIN * 60
    amostras = []

    def reg(op, t, st):
        with trava:
            lat[op].append(t)
            if st >= 400 or st == 0:
                erros[(op, st)] = erros.get((op, st), 0) + 1

    def chamar(op, f):
        t = time.time()
        try:
            st = f()
        except Exception:
            st = 0
        reg(op, time.time() - t, st)
        return st

    def trabalhador(k):
        h = usuarios[k]
        ultimo_lote = 0
        while time.time() < fim:
            chamar("calculo", lambda: h.req("POST", "/proxy/rg/calculadora/regime-geral", calc_corpo())[0])
            chamar("ncm", lambda: h.req("GET", f"/hub/ncm/{random.choice(['10063021', '73181500', '30049099', '22030000'])}?data=2026-11-10")[0])
            if time.time() - ultimo_lote > 12:  # ~50 lotes por 10 min por usuário (limite 60)
                ultimo_lote = time.time()
                rid = {}

                def lote():
                    st, b, _ = h.arquivos("/hub/lote/classificacao?data=2026-11-10", [("n.xml", xml5)])
                    if st == 200:
                        rid["id"] = json.loads(b)["id"]
                    return st
                if chamar("lote", lote) == 200:
                    chamar("excel", lambda: h.req("GET", f"/hub/lote/classificacao/{rid['id']}/excel")[0])
                    chamar("erp", lambda: h.req("GET", f"/hub/lote/classificacao/{rid['id']}/parametrizacao")[0])
                if k % 4 == 0:
                    chamar("auditoria", lambda: h.arquivos("/hub/lote/auditoria", [("n.xml", xml5)])[0])

    ths = [threading.Thread(target=trabalhador, args=(k,)) for k in range(8)]
    for t in ths:
        t.start()
    inicio = time.time()
    while time.time() < fim:
        time.sleep(60)
        m = mem()
        with trava:
            n = sum(len(v) for v in lat.values())
        m["minuto"] = round((time.time() - inicio) / 60, 1)
        m["requisicoes"] = n
        amostras.append(m)
        print("   ", m, flush=True)
    for t in ths:
        t.join()
    total_s = time.time() - inicio
    est = {op: {"n": len(v), "p50ms": round(statistics.median(v) * 1000), "p95ms": round(sorted(v)[int(len(v) * .95) - 1] * 1000),
                "maxms": round(max(v) * 1000)} for op, v in lat.items() if v}
    n = sum(len(v) for v in lat.values())
    print(f"   {n} requisições em {total_s:.0f}s = {n / total_s:.1f}/s; erros: {erros}")
    for op, e in est.items():
        print(f"     {op:10} {e}")
    time.sleep(30)
    final = mem()
    hist1 = histograma(40)
    cresc = sorted(((k, v[1] - hist0.get(k, (0, 0))[1], v[0] - hist0.get(k, (0, 0))[0]) for k, v in hist1.items()), key=lambda x: -x[1])[:12]
    print("   heap final após GC:", final)
    print("   classes que mais cresceram (bytes, instâncias):")
    for c in cresc:
        print(f"     {c[0]:70} {c[1]:>12} {c[2]:>9}")
    R["fases"]["2"] = {"amostras": amostras, "latencias": est, "erros": {f"{a}:{b}": c for (a, b), c in erros.items()},
                       "vazao": round(n / total_s, 1), "final": final, "classesQueCresceram": cresc}

# ------------------------------------------------------------------ fase 3: dois lotes grandes ao mesmo tempo
if "3" in FASES:
    print("==> Fase 3: dois SPEDs de 250 MB ao mesmo tempo (usuários diferentes)")
    a, b = usuario(10), usuario(11)
    grande = L.sped_grande(250)
    p0 = pid()
    res = {}

    def env(nome, h):
        t = time.time()
        try:
            st = h.arquivos("/hub/lote/classificacao?data=2026-11-10", [("g.txt", grande)], timeout=900)[0]
        except Exception as e:
            st = f"conexão: {type(e).__name__}"
        res[nome] = (st, round(time.time() - t, 1))

    ts = [threading.Thread(target=env, args=(n, h)) for n, h in (("A", a), ("B", b))]
    for t in ts:
        t.start()
    for t in ts:
        t.join()
    time.sleep(5)
    p1 = pid()
    log = sh(f"docker exec {CONT} journalctl -u hubfiscal --since '-15min' --no-pager | grep -iE 'OutOfMemory|Terminating|Started|Main process exited' | tail -5")
    volta = None
    for i in range(90):
        if adm.req("GET", "/saude")[0] == 200 if p1 == p0 else Hub(URL).req("GET", "/saude")[0] == 200:
            volta = i * 2
            break
        time.sleep(2)
    print(f"   respostas: {res}; processo {'REINICIOU' if p1 != p0 else 'o mesmo'} ({p0} → {p1}); no ar de novo em ~{volta}s")
    print("   journal:", log.strip()[:900])
    R["fases"]["3"] = {"respostas": res, "reiniciou": p1 != p0, "log": log.strip()[:1500], "voltouEmS": volta}

json.dump(R, open(__import__("os").path.join(__import__("tempfile").gettempdir(), "estresse.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1, default=str)
print("fim")
