"""Validação em lote de XML e SPED contra uma cópia de TESTE do hub (nunca o hub em uso).

Uso: python3 lote.py <url> <usuario admin> <senha> <pasta de dados> [seções ABCD]
  A válidos | B inválidos, corrompidos e ataques | C grandes e zip bombs | D notas reais (<dados>/real.zip, opcional)
  <pasta de dados>: hub-fiscal/exemplos. Memória do hub: contêiner HUB_CONTAINER (padrão hubaudit), ver README.md."""
import io, json, os, re, subprocess, sys, time, zipfile, random
from collections import defaultdict
from decimal import Decimal
from pathlib import Path
import xml.etree.ElementTree as ET
sys.path.insert(0, sys.path[0])
# contêiner da instalação de teste (memória lida com jcmd); sem ele, as colunas de memória saem -1
CONT = os.environ.get("HUB_CONTAINER", "hubaudit")
from hubcli import Hub

URL, USR, SEN, DADOS = sys.argv[1], sys.argv[2], sys.argv[3], Path(sys.argv[4])
SEC = sys.argv[5] if len(sys.argv) > 5 else "ABCD"
h = Hub(URL, USR, SEN)
OUT = {"casos": [], "falhas": []}
NS = "{http://www.portalfiscal.inf.br/nfe}"


def sh(cmd):
    return subprocess.run(cmd, shell=True, capture_output=True, text=True).stdout.strip()


PID = sh(f"docker exec {CONT} systemctl show -p MainPID --value hubfiscal")


def memoria(gc=False):
    """heap usado (MB) e RSS (MB) do hub no contêiner"""
    if gc:
        sh(f"docker exec {CONT} nsenter -t {PID} -m -- runuser -u hubfiscal -- /opt/hub-fiscal/tools/java-atual/bin/jcmd {PID} GC.run")
    info = sh(f"docker exec {CONT} nsenter -t {PID} -m -- runuser -u hubfiscal -- /opt/hub-fiscal/tools/java-atual/bin/jcmd {PID} GC.heap_info")
    m = re.search(r"committed (\d+)K, used (\d+)K", info)
    rss = sh(f"docker exec {CONT} ps -o rss= -p {PID}")
    return (int(m.group(2)) // 1024 if m else -1), (int(rss) // 1024 if rss.isdigit() else -1)


def vivo():
    st, _, _ = h.req("GET", "/saude")
    return st == 200


def caso(nome, arquivos, esperado, rota="/hub/lote/classificacao?data=2026-11-10", conferir=None):
    global PID
    antes = memoria(gc=True)
    t0 = time.time()
    try:
        st, corpo, cab = h.arquivos(rota, arquivos)
    except Exception as e:  # conexão caiu
        st, corpo, cab = 0, str(e).encode(), {}
    dt = time.time() - t0
    pico = memoria()
    alive = vivo()
    novo_pid = sh(f"docker exec {CONT} systemctl show -p MainPID --value hubfiscal")
    reiniciou = novo_pid != PID
    if reiniciou:
        PID = novo_pid
    try:
        j = json.loads(corpo)
    except Exception:
        j = None
    detalhe = (j.get("detail") if isinstance(j, dict) and "detail" in j else
               (f"{j.get('totalItens')} itens, status {j.get('contagemStatus')}" if isinstance(j, dict) else corpo[:150]))
    passou = (st in esperado) and alive and not reiniciou
    extra = ""
    if passou and conferir and isinstance(j, dict):
        r = conferir(j)
        if r is not True:
            passou, extra = False, str(r)
    tam = sum(len(c) for _, c in arquivos)
    linha = {"caso": nome, "http": st, "esperado": esperado, "seg": round(dt, 2), "enviadoMB": round(tam / 1e6, 2),
             "heapAntesMB": antes[0], "heapDepoisMB": pico[0], "rssMB": pico[1], "hubVivo": alive, "reiniciou": reiniciou,
             "detalhe": str(detalhe)[:220], "ok": passou, "obs": extra}
    OUT["casos"].append(linha)
    if not passou:
        OUT["falhas"].append(linha)
    print(f"  {'OK' if passou else '!!'} {nome:46} HTTP {st} {dt:7.2f}s heap {antes[0]}→{pico[0]}MB rss {pico[1]}MB"
          f"{' REINICIOU' if reiniciou else ''} | {str(detalhe)[:110]} {extra[:150]}")
    return j


# ------------------------------------------------------------------ geradores
BASE_NFE = (DADOS / "nfe-correta-exemplo.xml").read_bytes()


def nfe(n_itens=3, mod=55, cst="000", cclass="000001", ncm="73181500", chave_seq=1, cstat="100", extra_det=b"",
        sem_ibscbs=False, emit="12345678000195"):
    chave = f"3526111234567800019555001{chave_seq:09d}1{chave_seq:08d}"[:44].ljust(44, "0")
    dets = []
    for i in range(1, n_itens + 1):
        ib = b"" if sem_ibscbs else (f"<IBSCBS><CST>{cst}</CST><cClassTrib>{cclass}</cClassTrib><gIBSCBS><vBC>100.00</vBC>"
                                       f"<gIBSUF><pIBSUF>0.10</pIBSUF><vIBSUF>0.10</vIBSUF></gIBSUF><gIBSMun><pIBSMun>0</pIBSMun>"
                                       f"<vIBSMun>0</vIBSMun></gIBSMun><vIBS>0.10</vIBS><gCBS><pCBS>0.90</pCBS><vCBS>0.90</vCBS>"
                                       f"</gCBS></gIBSCBS></IBSCBS>").encode()
        dets.append(f'<det nItem="{i}"><prod><cProd>P{i}</cProd><xProd>Produto {i}</xProd><NCM>{ncm}</NCM><CFOP>5102</CFOP>'
                    f'<uCom>UN</uCom><qCom>1</qCom><vProd>100.00</vProd></prod><imposto>'.encode() + ib + b"</imposto></det>")
    return (f'<?xml version="1.0" encoding="UTF-8"?><nfeProc xmlns="http://www.portalfiscal.inf.br/nfe" versao="4.00"><NFe>'
            f'<infNFe Id="NFe{chave}" versao="4.00"><ide><cUF>35</cUF><mod>{mod}</mod><serie>1</serie><nNF>{chave_seq}</nNF>'
            f'<dhEmi>2026-11-10T10:00:00-03:00</dhEmi><tpNF>1</tpNF><cMunFG>3550308</cMunFG></ide><emit><CNPJ>{emit}</CNPJ>'
            f'<xNome>Emitente Teste</xNome><enderEmit><cMun>3550308</cMun><UF>SP</UF></enderEmit><CRT>3</CRT></emit>'
            f'<dest><CNPJ>11222333000181</CNPJ><xNome>Destino</xNome></dest>').encode() + b"".join(dets) + extra_det + \
        (f'</infNFe></NFe><protNFe><infProt><chNFe>{chave}</chNFe><cStat>{cstat}</cStat><xMotivo>Autorizado</xMotivo>'
         f'</infProt></protNFe></nfeProc>').encode()


def zipar(arquivos, nivel=zipfile.ZIP_DEFLATED):
    b = io.BytesIO()
    with zipfile.ZipFile(b, "w", nivel) as z:
        for n, c in arquivos:
            z.writestr(n, c)
    return b.getvalue()


def zip_zeros(nome, mb):
    b = io.BytesIO()
    with zipfile.ZipFile(b, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        with z.open(nome, "w", force_zip64=True) as f:
            bloco = b"\0" * (1 << 20)
            for _ in range(mb):
                f.write(bloco)
    return b.getvalue()


def sped(n0200=50, nc170=200, decimal_ponto=False, codificacao="latin-1", bom=False, fim_linha="\r\n", truncar=False,
         layout="EFD"):
    v = "100.50" if decimal_ponto else "100,50"
    l = [f"|0000|020|0|01102026|31102026|EMPRESA AÇÚCAR LTDA|12345678000195||SP|123456789||3550308|||A|1|"]
    if layout == "ECD":
        l = ["|0000|LECD|01012026|31122026|EMPRESA|12345678000195|SP||3550308||||0|1|0||0|0||N|N|0|0|"]
    l.append("|0001|0|")
    for i in range(n0200):
        l.append(f"|0200|P{i}|PRODUTO {i} AÇÚCAR||||00|73181500||||0||")
    l.append("|C001|0|")
    l.append("|C100|1|0|11222333000181|55|00|1|1|35261112345678000195550010000000011000000011|10112026|10112026|"
             + v + "|0|0|0|" + v + "|0|0|0|0|" + v + "|0|0|0|0|0|0|0|0|0|")
    for i in range(nc170):
        l.append(f"|C170|{i + 1}|P{i % max(n0200, 1)}||1|UN|{v}|0|0|000|5102||0|0|0|0|0|0|0||||||||||||||||||||")
    l.append("|9999|%d|" % (len(l) + 1))
    texto = fim_linha.join(l) + fim_linha
    dados = texto.encode(codificacao)
    if bom:
        dados = b"\xef\xbb\xbf" + dados
    if truncar:
        dados = dados[: len(dados) // 2]
    return dados


def sped_grande(mb):
    """SPED válido com ~mb megabytes (cadastro e movimentos repetidos)"""
    cab = sped(n0200=2000, nc170=0).split(b"|C001|")[0]
    linhas = []
    bloco = []
    for i in range(20000):
        bloco.append(f"|C170|{i + 1}|P{i % 2000}||1|UN|100,50|0|0|000|5102||0|0|0|0|0|0|0||||||||||||||||||||\r\n")
    bloco = "".join(bloco).encode("latin-1")
    c100 = (b"|C100|1|0|11222333000181|55|00|1|1|35261112345678000195550010000000011000000011|10112026|10112026|"
            b"100,50|0|0|0|100,50|0|0|0|0|100,50|0|0|0|0|0|0|0|0|0|\r\n")
    corpo = io.BytesIO()
    corpo.write(cab + b"|C001|0|\r\n")
    while corpo.tell() < mb * 1_000_000:
        corpo.write(c100)
        corpo.write(bloco)
    corpo.write(b"|9999|1|\r\n")
    return corpo.getvalue()


def com(campo, valor):
    return lambda j: True if j.get(campo) == valor else f"{campo}={j.get(campo)!r} (esperado {valor!r})"


if "A" in SEC:
  print("==> A. Arquivos válidos")
  caso("NF-e exemplo do repositório", [("nfe.xml", BASE_NFE)], [200])
  caso("NF-e com 3 itens (gerada)", [("a.xml", nfe())], [200], conferir=lambda j: True if j["totalItens"] == 3 else j["totalItens"])
  caso("NFC-e (modelo 65)", [("nfce.xml", nfe(mod=65))], [200])
  caso("NFS-e nacional exemplo", [("nfse.xml", (DADOS / "nfse-exemplo.xml").read_bytes())], [200])
  caso("SPED EFD ICMS/IPI exemplo", [("sped.txt", (DADOS / "sped-efd-icms-ipi-exemplo.txt").read_bytes())], [200])
  caso("SPED ISO-8859-1 com acentos, CRLF", [("s.txt", sped())], [200])
  caso("SPED UTF-8 com BOM, LF", [("s.txt", sped(codificacao="utf-8", bom=True, fim_linha="\n"))], [200])
  caso("ZIP com 500 NF-e", [("lote.zip", zipar([(f"n{i}.xml", nfe(chave_seq=i)) for i in range(500)]))], [200])
  caso("auditoria: NF-e exemplo", [("nfe.xml", BASE_NFE)], [200], rota="/hub/lote/auditoria")

if "B" in SEC:
  print("==> B. Inválidos, corrompidos e vazios (devem ser recusados com mensagem, sem 5xx)")
  caso("arquivo vazio", [("vazio.xml", b"")], [422])
  caso("XML malformado", [("q.xml", b"<?xml version='1.0'?><nfeProc><NFe>")], [422])
  caso("XML não fiscal", [("x.xml", b"<?xml version='1.0'?><pedido><item>1</item></pedido>")], [422])
  caso("XXE (entidade externa)", [("xxe.xml", b'<?xml version="1.0"?><!DOCTYPE a [<!ENTITY x SYSTEM "file:///etc/passwd">]><nfeProc><x>&x;</x></nfeProc>')], [422],
       conferir=lambda j: True)
  caso("billion laughs", [("bl.xml", b'<?xml version="1.0"?><!DOCTYPE l [<!ENTITY a "aaaaaaaaaa"><!ENTITY b "&a;&a;&a;&a;&a;&a;&a;&a;&a;&a;"><!ENTITY c "&b;&b;&b;&b;&b;&b;&b;&b;&b;&b;">]><l>&c;</l>')], [422])
  caso("binário aleatório .xml", [("lixo.xml", bytes(random.getrandbits(8) for _ in range(200000)))], [422])
  caso("PDF renomeado para .xml", [("doc.xml", b"%PDF-1.7\n" + b"0" * 5000)], [422])
  caso("SPED cortado ao meio", [("s.txt", sped(truncar=True))], [200, 422],
       conferir=lambda j: True if any("9999" in a for a in j.get("avisos", [])) else f"sem aviso de arquivo incompleto: {j.get('avisos')}")
  caso("SPED com ponto decimal (fora do leiaute)", [("s.txt", sped(decimal_ponto=True))], [200, 422],
       conferir=lambda j: True if any("ponto decimal" in a for a in j.get("avisos", []))
       and str(j["vendasPorNcm"]["valorLiquido"]) in ("0", "0.00", "0.0") else
       f"valor lido no SPED com ponto: {j['vendasPorNcm']['valorLiquido']}; avisos: {j.get('avisos')}")
  caso("SPED de outro leiaute (ECD)", [("ecd.txt", sped(layout="ECD"))], [200, 422])
  caso("CT-e (não suportado)", [("cte.xml", b'<?xml version="1.0"?><cteProc xmlns="http://www.portalfiscal.inf.br/cte"><CTe><infCte Id="CTe1"/></CTe></cteProc>')], [422])
  caso("evento de cancelamento", [("ev.xml", b'<?xml version="1.0"?><procEventoNFe xmlns="http://www.portalfiscal.inf.br/nfe"><evento/></procEventoNFe>')], [422])
  caso("NF-e cancelada (cStat 101)", [("c.xml", nfe(cstat="101"))], [200])
  caso("NF-e sem grupo IBSCBS", [("s.xml", nfe(sem_ibscbs=True))], [200])
  caso("NF-e com cClassTrib/CST/NCM inválidos", [("i.xml", nfe(cst="99", cclass="ABCDEF", ncm="12"))], [200])
  caso("mesma NF-e enviada duas vezes", [("a.xml", nfe(chave_seq=7)), ("b.xml", nfe(chave_seq=7))], [200],
       conferir=lambda j: True if j["vendasPorNcm"]["itens"] == 3 and j["totalItens"] <= 3 else
       f"mesma nota contada {j['vendasPorNcm']['itens']} itens em vendas (esperado 3); valor {j['vendasPorNcm']['valorLiquido']} (esperado 300.00)")
  caso("ZIP corrompido (cortado)", [("c.zip", zipar([("a.xml", nfe())])[:-40])], [200, 422])
  zz = zipar([(f"n{i}.xml", nfe(chave_seq=i)) for i in range(3)])
  caso("ZIP cortado no meio de um arquivo", [("c.zip", zz[:len(zz) * 2 // 3])], [200],
       conferir=lambda j: True if any("ZIP incompleto" in a for a in j.get("avisos", [])) else f"sem aviso: {j.get('avisos')}")
  canc = (b'<?xml version="1.0"?><procEventoNFe xmlns="http://www.portalfiscal.inf.br/nfe" versao="1.00"><evento versao="1.00">'
          b'<infEvento Id="ID1101113526111234567800019555001000000008100000008"><chNFe>CHAVE</chNFe><tpEvento>110111</tpEvento>'
          b'</infEvento></evento><retEvento versao="1.00"><infEvento><cStat>135</cStat><chNFe>CHAVE</chNFe></infEvento>'
          b'</retEvento></procEventoNFe>')
  chave8 = re.search(rb'Id="NFe(\d{44})"', nfe(chave_seq=8)).group(1)
  caso("nota + evento de cancelamento (fora das vendas)", [("n.xml", nfe(chave_seq=8)), ("n9.xml", nfe(chave_seq=9)),
       ("canc.xml", canc.replace(b"CHAVE", chave8))], [200],
       conferir=lambda j: True if j["vendasPorNcm"]["itens"] == 3 else f"itens em vendas: {j['vendasPorNcm']['itens']} (esperado 3)")
  caso("auditoria: nota cancelada não é auditada", [("n.xml", nfe(chave_seq=8)), ("canc.xml", canc.replace(b"CHAVE", chave8))],
       [200], rota="/hub/lote/auditoria",
       conferir=lambda j: True if j["contagemStatus"].get("NAO_AUDITADO") == 3 else f"status {j['contagemStatus']}")
  caso("ZIP com caminho ../../ no nome", [("t.zip", zipar([("../../etc/passwd.xml", nfe())]))], [200])
  z = nfe()
  for i in range(6):
      z = zipar([(f"n{i}.zip" if i else "n.xml", z)])
  caso("ZIP aninhado 6 níveis", [("n.zip", z)], [422])

if "C" in SEC:
  print("==> C. Grandes e zip bombs")
  caso("ZIP com 20.000 NF-e (5 itens)", [("g.zip", zipar([(f"n{i}.xml", nfe(n_itens=5, chave_seq=i)) for i in range(20000)]))], [200])
  grande = sped_grande(250)
  caso(f"SPED de {len(grande)//1_000_000} MB", [("grande.txt", grande)], [200])
  del grande
  caso("zip bomb: 1 arquivo de 600 MB de zeros", [("b.zip", zip_zeros("a.xml", 600))], [422])
  caso("zip bomb: 1 arquivo de 480 MB (abaixo do limite)", [("b.zip", zip_zeros("a.xml", 480))], [200, 422])
  # entradas abaixo do limite por arquivo (300 MB), para o que barra ser o total descompactado (15 GB)
  zeros = b"\0" * (290 << 20)  # o mesmo bloco nas 54 entradas: 290 MB na memória do teste, não 15 GB
  caso("zip bomb: 54 × 290 MB (passa de 15 GB no total)", [("b.zip", zipar([(f"z{i}.xml", zeros) for i in range(54)]))], [422])
  del zeros


def conferir_real(j):
    dif = []
    vistos = set()
    for ln in j["linhas"]:
        k = (ln["donoCnpj"], ln["codigo"])
        vistos.add(k)
        hub = {(o["cfop"], o["cst"], o["cClassTrib"]): [o["itens"], Decimal(str(o["valor"]))] for o in ln["operacoes"]}
        ind = {op: v for op, v in esperado.get(k, {}).items()}
        if hub != ind:
            dif.append((k, "hub", {str(a): b for a, b in hub.items()}, "independente", {str(a): b for a, b in ind.items()}))
    faltando = set(esperado) - vistos
    OUT["real"] = {"produtosHub": len(j["linhas"]), "produtosIndependente": len(esperado), "divergencias": len(dif),
                   "faltando": len(faltando), "exemplos": [str(d)[:400] for d in dif[:5]],
                   "contagemStatus": j["contagemStatus"], "conferencia": j.get("conferenciaOficial"),
                   "paresDistintos": sorted({(o["cst"], o["cClassTrib"]) for ln in j["linhas"] for o in ln["operacoes"]}, key=str)}
    return True if not dif and not faltando else f"{len(dif)} produto(s) divergente(s), {len(faltando)} faltando: {str(dif[:2])[:300]}"


if "D" in SEC and not (DADOS / "real.zip").exists():
    print("==> D. (pulado: coloque um ZIP de NF-e reais em <dados>/real.zip para comparar o cClassTrib com um leitor independente)")
elif "D" in SEC:
    print("==> D. Exemplos reais: NF-e de um cliente – cClassTrib extraído pelo hub x leitor independente")
    real = (DADOS / "real.zip").read_bytes()
    esperado = defaultdict(lambda: defaultdict(lambda: [0, Decimal(0)]))
    com_ibscbs = sem_ibscbs = notas = eventos = 0
    # notas canceladas por evento homologado (110111/110112 com cStat 135/136/155) e não autorizadas não contam:
    # a classificação só considera operações que existiram
    with zipfile.ZipFile(io.BytesIO(real)) as zf:
        xmls = [ET.fromstring(zf.read(n)) for n in zf.namelist()]
    canceladas = set()
    for raiz in xmls:
        ev = raiz.find(f".//{NS}infEvento")
        ret = raiz.find(f".//{NS}retEvento/{NS}infEvento")
        if (raiz.find(f".//{NS}infNFe") is None and ev is not None and ev.findtext(f"{NS}tpEvento") in ("110111", "110112")
                and ret is not None and ret.findtext(f"{NS}cStat") in ("135", "136", "155")):
            canceladas.add(ev.findtext(f"{NS}chNFe"))
    ignoradas = 0
    if True:
        for raiz in xmls:
            inf = raiz.find(f".//{NS}infNFe")
            if inf is None:
                eventos += 1
                continue
            cstat = raiz.findtext(f".//{NS}protNFe/{NS}infProt/{NS}cStat")
            if inf.get("Id", "")[3:] in canceladas or (cstat is not None and cstat not in ("100", "150")):
                ignoradas += 1
                continue
            notas += 1
            emit = inf.find(f"{NS}emit/{NS}CNPJ").text
            for det in inf.findall(f"{NS}det"):
                prod = det.find(f"{NS}prod")
                g = det.find(f"{NS}imposto/{NS}IBSCBS")
                cst = g.findtext(f"{NS}CST") if g is not None else None
                cc = g.findtext(f"{NS}cClassTrib") if g is not None else None
                com_ibscbs += g is not None
                sem_ibscbs += g is None
                e = esperado[(emit, prod.findtext(f"{NS}cProd"))][(prod.findtext(f"{NS}CFOP"), cst, cc)]
                e[0] += 1
                e[1] += Decimal(prod.findtext(f"{NS}vProd"))
    print(f"   leitor independente: {notas} NF-e válidas, {ignoradas} canceladas/não autorizadas, {eventos} eventos, "
          f"{len(esperado)} produtos, itens com IBSCBS {com_ibscbs}, sem {sem_ibscbs}")
    caso("NF-e reais: pares CFOP/CST/cClassTrib e valores por produto", [("real.zip", real)], [200], conferir=conferir_real)
    print("   ", json.dumps(OUT.get("real", {}), ensure_ascii=False, default=str)[:1500])

print()
print(f"RESULTADO lote: {len(OUT['casos']) - len(OUT['falhas'])}/{len(OUT['casos'])} casos OK")
import tempfile
json.dump(OUT, open(os.path.join(tempfile.gettempdir(), f"lote-{SEC}.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1,
          default=str)
