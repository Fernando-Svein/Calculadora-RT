# Baterias da auditoria (Linux)

Testes usados na auditoria de 30/11/2026, guardados para repetir a rodada depois de mudanças grandes. Rodam
**sempre contra uma cópia de teste do hub** (nunca o hub em uso): criam usuários, enviam zip bombs e derrubam a
memória de propósito.

| Arquivo | O que faz |
|---|---|
| `lote.py` | Lote de XML e SPED: válidos (A), inválidos, corrompidos e ataques (B), grandes e zip bombs (C) e, opcional, notas reais comparadas com um leitor independente do cClassTrib (D) |
| `precisao.py` | Reescala do cenário de CBS comparada com a calculadora oficial (inclusive meio centavo, redução e diferimento) e entradas inválidas |
| `estresse.py` | Crescimento dos caches (1), carga contínua mista com 8 usuários (2) e dois SPEDs de 250 MB ao mesmo tempo (3) |
| `seg_vivo.sh` | Evidências de segurança: HTTPS, CORS, cookies, cabeçalhos, CSRF, logout, erros, upload, rotas públicas |
| `hubcli.py` | Cliente mínimo (sessão + CSRF) usado pelos demais |

## Instalação de teste isolada (como na auditoria)

Num servidor com Docker (o usuário precisa estar no grupo `docker`), um Ubuntu 24.04 limpo com systemd, sem portas
publicadas e com limite de memória, seguindo o README da branch `ubuntu-server`:

```bash
mkdir -p ~/auditoria/img && cd ~/auditoria/img
cat > Dockerfile <<'EOF'
FROM ubuntu:24.04
ENV DEBIAN_FRONTEND=noninteractive
RUN apt-get update -qq && apt-get install -y -qq systemd systemd-sysv sudo ca-certificates git >/dev/null
STOPSIGNAL SIGRTMIN+3
CMD ["/lib/systemd/systemd"]
EOF
docker build -q -t hubaudit-ubuntu:24.04 .
docker run -d --name hubaudit --hostname hubfiscal-teste --privileged --cgroupns=host \
  -v /sys/fs/cgroup:/sys/fs/cgroup:rw --tmpfs /run --tmpfs /run/lock --memory=6g --cpus=4 hubaudit-ubuntu:24.04
docker exec hubaudit bash -c "git clone -q -b ubuntu-server https://github.com/Fernando-Svein/Calculadora-RT.git /opt/hub-fiscal \
  && bash /opt/hub-fiscal/scripts/linux/instalar.sh"
docker exec -it hubaudit bash /opt/hub-fiscal/scripts/linux/hub.sh criar-admin
docker inspect -f '{{.NetworkSettings.IPAddress}}' hubaudit      # ex.: 172.17.0.2
```

## Rodar

Do servidor (fora do contêiner), nesta pasta:

```bash
python3 lote.py      http://172.17.0.2:8090 <admin> <senha> ../../../../hub-fiscal/exemplos ABC
python3 precisao.py  http://172.17.0.2:8090 <admin> <senha>
python3 estresse.py  http://172.17.0.2:8090 <admin> <senha> 20 123
bash    seg_vivo.sh  http://172.17.0.2:8090 <admin> <senha>
```

A memória do hub (heap depois de um GC, RSS e threads) é lida dentro do contêiner `hubaudit` com `jcmd`; outro nome:
`HUB_CONTAINER=nome`. Sem contêiner, as colunas de memória saem `-1` e o resto funciona.

Notas reais (seção D do `lote.py`): coloque um ZIP com XMLs de NF-e em `<pasta de dados>/real.zip`. São dados de
cliente: apague o arquivo do servidor ao terminar (`shred -u`). Ao final: `docker stop hubaudit` (ou `docker rm -f`).

## Resultados de referência (30/11/2026, VPS de 8 vCPU)

- lote: 37/37 casos; 886 NF-e reais sem divergência de CST/cClassTrib; SPED de 251 MB em 17,6 s com pico de heap de 910 MB
- precisão: 29/29 (63 bases, sem diferença da calculadora oficial)
- estresse: ~415 requisições/s por 20 min sem vazamento; 365 datas = +10 MB; dois SPEDs de 250 MB juntos sem queda
