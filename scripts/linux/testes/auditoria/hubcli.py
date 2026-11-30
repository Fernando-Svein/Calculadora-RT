"""Cliente mínimo do hub (sessão + CSRF) para os testes da auditoria."""
import http.cookiejar, json, urllib.request, urllib.error, uuid


class Hub:
    def __init__(self, base, usuario=None, senha=None):
        self.base = base.rstrip("/")
        self.jar = http.cookiejar.CookieJar()
        self.op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(self.jar))
        self.req("GET", "/auth/csrf")
        if usuario:
            st, corpo, _ = self.req("POST", "/auth/login", {"usuario": usuario, "senha": senha})
            assert st == 200, (st, corpo[:200])

    def token(self):
        return next((c.value for c in self.jar if c.name == "XSRF-TOKEN"), "")

    def req(self, metodo, caminho, corpo=None, bruto=None, tipo="application/json", cab=None, timeout=600):
        dados = bruto if bruto is not None else (json.dumps(corpo).encode() if corpo is not None else None)
        r = urllib.request.Request(self.base + caminho, data=dados, method=metodo)
        r.add_header("X-XSRF-TOKEN", self.token())
        r.add_header("Accept", "application/json")
        if dados is not None:
            r.add_header("Content-Type", tipo)
        for k, v in (cab or {}).items():
            r.add_header(k, v)
        try:
            with self.op.open(r, timeout=timeout) as resp:
                return resp.status, resp.read(), dict(resp.headers)
        except urllib.error.HTTPError as e:
            return e.code, e.read(), dict(e.headers)

    def json(self, metodo, caminho, corpo=None, **kw):
        st, b, h = self.req(metodo, caminho, corpo, **kw)
        try:
            return st, json.loads(b)
        except Exception:
            return st, b.decode("utf-8", "replace")

    def arquivos(self, caminho, arquivos, campo="arquivos", timeout=1800):
        """multipart/form-data: arquivos = [(nome, bytes)]"""
        fr = uuid.uuid4().hex
        partes = []
        for nome, conteudo in arquivos:
            partes.append(f'--{fr}\r\nContent-Disposition: form-data; name="{campo}"; filename="{nome}"\r\n'
                          f'Content-Type: application/octet-stream\r\n\r\n'.encode() + conteudo + b"\r\n")
        corpo = b"".join(partes) + f"--{fr}--\r\n".encode()
        return self.req("POST", caminho, bruto=corpo, tipo=f"multipart/form-data; boundary={fr}", timeout=timeout)
