"""Precisão e arredondamento: reescala do cenário (hub) × calculadora oficial com alíquota nominal; entradas inválidas."""
import sys, json
import hubcli
from decimal import Decimal, ROUND_HALF_EVEN, ROUND_HALF_UP
sys.path.insert(0, sys.path[0])
from hubcli import Hub

h = Hub(sys.argv[1], sys.argv[2], sys.argv[3])
_j = json.loads
json.loads = lambda b, **k: _j(b, parse_float=Decimal)
hubcli.json.loads = json.loads
res = {"ok": 0, "falhas": []}


def ok(nome, cond, det=""):
    if cond:
        res["ok"] += 1
    else:
        res["falhas"].append((nome, str(det)[:400]))
        print("  !!", nome, "->", str(det)[:300])


def calc(data, itens):
    corpo = {"id": "aud", "versao": "1.0.0", "dhFatoGerador": f"{data}T10:00:00-03:00", "municipio": 3550308, "uf": "SP",
             "tpDoc": 55, "itens": itens}
    return h.json("POST", "/proxy/rg/calculadora/regime-geral", corpo)


def cbs_itens(r):
    return [Decimal(o["tribCalc"]["IBSCBS"]["gIBSCBS"]["gCBS"]["vCBS"]) for o in r["objetos"]]


st, cfg = h.json("GET", "/hub/cenario-cbs")
ALIQ = Decimal(str(cfg["aliquota"])) if st == 200 and isinstance(cfg, dict) and cfg.get("aliquota") else Decimal("10.5")
print(f"==> 1. Reescala do cenário (hub, 2026) x calculadora oficial com CBS nominal {ALIQ}% (2027)")
bases = ["5.00", "15.00", "25.00", "0.50", "0.05", "0.01", "1.00", "3.33", "45.00", "100.00", "123.45", "999.99",
         "1500.00", "65.00", "85.00", "105.00", "2500.00", "0.99", "12345.67", "1000000.00", "99999999.99"]
diverg, desempate = [], []
for cclass, cst, ncm in (("000001", "000", "73181500"), ("200030", "200", "30049099"), ("515001", "515", "30049099")):
    itens26 = [{"numero": i + 1, "ncm": ncm, "cst": cst, "cClassTrib": cclass, "baseCalculo": float(b)} for i, b in enumerate(bases)]
    st, of26 = calc("2026-03-10", itens26)
    if st != 200:
        ok(f"calculadora 2026 {cclass}", False, (st, of26)); continue
    st, cen = h.json("POST", "/hub/cenario-cbs/regime-geral?data=2026-03-10", of26)
    ok(f"reescala {cclass} responde 200", st == 200, cen)
    if st != 200:
        continue
    itens27 = [dict(x, aliquotasNominais={"cbs": float(ALIQ), "ibsEstadual": 0.1, "ibsMunicipal": 0}) for x in itens26]
    st, of27 = calc("2027-06-01", itens27)
    ok(f"calculadora 2027 nominal {cclass}", st == 200, of27)
    if st != 200:
        continue
    a, b = cbs_itens(cen), cbs_itens(of27)
    red = Decimal(of27["objetos"][0]["tribCalc"]["IBSCBS"]["gIBSCBS"]["gCBS"].get("gRed", {}).get("pAliqEfet", str(ALIQ)))
    for base, x, y in zip(bases, a, b):
        exato = Decimal(base) * red / 100
        if x != y:
            diverg.append((cclass, base, str(exato), "hub", str(x), "oficial", str(y)))
        if exato.quantize(Decimal("0.01"), ROUND_HALF_EVEN) != exato.quantize(Decimal("0.01"), ROUND_HALF_UP):
            desempate.append((cclass, base, str(exato), "hub", str(x), "oficial", str(y)))
    tot = Decimal(cen["total"]["tribCalc"]["IBSCBSTot"]["gCBS"]["vCBS"])
    ok(f"total vCBS da reescala = soma dos itens ({cclass})", tot == sum(a), (tot, sum(a)))
print("   casos de meio centavo (HALF_EVEN != HALF_UP):")
for d in desempate:
    print("     ", d)
print("   divergências hub x oficial:", len(diverg))
for d in diverg:
    print("     ", d)
ok("reescala do hub igual à calculadora oficial em todas as bases", not diverg, diverg[:5])

print("==> 2. Entradas inválidas no cálculo (devem dar 4xx com mensagem, nunca 5xx)")
casos = {
    "base negativa": {"baseCalculo": -100},
    "base zero": {"baseCalculo": 0},
    "base texto": {"baseCalculo": "abc"},
    "base com 3 casas": {"baseCalculo": 100.005},
    "base gigante": {"baseCalculo": 1e18},
    "base nula": {"baseCalculo": None},
    "cst inexistente": {"cst": "999"},
    "cClassTrib vazio": {"cClassTrib": ""},
    "ncm com letras": {"ncm": "ABCDEFGH"},
}
for nome, mud in casos.items():
    item = {"numero": 1, "ncm": "73181500", "cst": "000", "cClassTrib": "000001", "baseCalculo": 100}
    item.update(mud)
    st, r = calc("2026-03-10", [item])
    vcbs = None
    if st == 200:
        try:
            vcbs = cbs_itens(r)[0]
        except Exception:
            pass
    print(f"     {nome:18} -> HTTP {st} {('vCBS=' + str(vcbs)) if vcbs is not None else str(r)[:110]}")
    ok(f"{nome}: sem erro 5xx", st < 500, (st, r))
for nome, corpo in {"JSON quebrado": b'{"id":', "lista vazia de itens": json.dumps({"id": "x", "versao": "1.0.0", "dhFatoGerador": "2026-03-10T10:00:00-03:00", "municipio": 3550308, "uf": "SP", "tpDoc": 55, "itens": []}).encode(),
                    "data inválida": json.dumps({"id": "x", "versao": "1.0.0", "dhFatoGerador": "2026-13-45", "municipio": 3550308, "uf": "SP", "tpDoc": 55, "itens": []}).encode(),
                    "corpo enorme (5 MB)": b'{"id":"' + b"a" * 5_000_000 + b'"}'}.items():
    st, b, _ = h.req("POST", "/proxy/rg/calculadora/regime-geral", bruto=corpo)
    print(f"     {nome:18} -> HTTP {st} {b[:110]!r}")
    ok(f"{nome}: sem erro 5xx", st < 500, (st, b[:200]))

print("==> 3. Reescala com entradas fora do esperado")
for nome, corpo in {"lista": b"[1,2]", "objeto vazio": b"{}", "texto": b"abc", "itens sem CBS": b'{"objetos":[{"nObj":1}]}',
                    "valor texto": b'{"objetos":[{"nObj":1,"tribCalc":{"IBSCBS":{"gIBSCBS":{"vBC":"x","gCBS":{"pCBS":"0.9","vCBS":"y"}}}}}]}'}.items():
    st, b, _ = h.req("POST", "/hub/cenario-cbs/regime-geral?data=2026-03-10", bruto=corpo)
    print(f"     {nome:18} -> HTTP {st} {b[:120]!r}")
    ok(f"reescala {nome}: sem 5xx", st < 500, (st, b[:200]))
st, b, _ = h.req("POST", "/hub/cenario-cbs/regime-geral?data=2026-02-30", bruto=b"{}")
ok("reescala com data impossível: 400", st == 400, (st, b[:200]))

print(f"\nRESULTADO precisao: {res['ok']} OK, {len(res['falhas'])} falha(s)")
json.dump(res, open(__import__("os").path.join(__import__("tempfile").gettempdir(), "precisao.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
