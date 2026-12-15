#!/usr/bin/env bash
# Hub Fiscal no Linux – funções usadas por instalar.sh e hub.sh (não execute este arquivo direto).
#
# Mesma lógica da versão Windows (scripts\hub.ps1, branch main): as calculadoras da Receita são clonadas sem modificação,
# o banco oficial é gerado pelo Flyway do próprio repositório da Receita e os três serviços rodam com
# Java 25. No Linux, cada serviço é uma unidade do systemd que roda com o usuário "hubfiscal"
# (sem login e sem privilégio de administrador) e volta sozinha se cair ou se a VM reiniciar.

RAIZ="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
USUARIO_SERVICO=hubfiscal
HOME_SERVICO=/var/lib/hubfiscal
LOGS="$RAIZ/logs"
JAVA_HOME_HUB="$RAIZ/tools/java-atual"   # link para a pasta do JDK 25 baixado
ARQUIVO_RESULTADO="$LOGS/ultima-atualizacao.json"
# horário da verificação diária: o hub lê este arquivo para mostrar a próxima atualização no topo das telas
ARQUIVO_AGENDAMENTO="$LOGS/agendamento-atualizacao.json"
HORARIO_ATUALIZACAO="03:00"
# botão "Atualizar agora" do hub: o hub (sem privilégios) grava o pedido; a unidade .path do systemd inicia a verificação
ARQUIVO_PEDIDO="$LOGS/pedido-atualizacao.json"
ARQUIVO_EM_ANDAMENTO="$LOGS/atualizacao-em-andamento.json"
# memória máxima do hub: acima dela o Java encerra e o systemd religa, em vez de ficar travado sem memória (as
# calculadoras usam o padrão do Java). Ordem: variável MEMORIA_HUB; o arquivo /etc/hubfiscal/memoria-hub (uma linha,
# ex.: 12g; fica fora do repositório e vale também no atualizar-hub); senão metade da RAM da VM, no mínimo 2 GB.
# Envios de até 5 GB com centenas de milhares de NFC-e pedem 6 GB ou mais.
memoria_padrao_hub() {
  local arq=/etc/hubfiscal/memoria-hub valor kb g
  if [[ -r "$arq" ]]; then
    valor="$(tr -d '[:space:]' <"$arq")"
    if [[ "$valor" =~ ^[0-9]+[gGmM]$ ]]; then echo "$valor"; return; fi
    echo "Aviso: $arq com valor inválido ('$valor'); usando metade da RAM." >&2
  fi
  kb="$(awk '/^MemTotal:/ {print $2}' /proc/meminfo 2>/dev/null)"
  g=$(( ${kb:-0} / 1024 / 1024 / 2 ))
  (( g < 2 )) && g=2
  echo "${g}g"
}
MEMORIA_HUB="${MEMORIA_HUB:-$(memoria_padrao_hub)}"
BACKUPS="$RAIZ/backups"
COPIAS_BACKUP=14
HORARIO_BACKUP="02:30"

# Repositórios oficiais da Receita: usados sem modificação (só clone e git pull)
REPOS=(calculadora-rtc-regime-regular calculadora-rtc-simples-nacional)
declare -A URL_REPO=(
  [calculadora-rtc-regime-regular]=https://github.com/ReceitaFederal/calculadora-rtc-regime-regular.git
  [calculadora-rtc-simples-nacional]=https://github.com/ReceitaFederal/calculadora-rtc-simples-nacional.git
)

# Serviços: unidade systemd | nome | pasta | jar | endereço de verificação | arquivo de log
SERVICOS=(
  "hubfiscal-calc-rg|Calculadora Regime Geral|calculadora-rtc-regime-regular|api-regime-geral.jar|http://127.0.0.1:8080/api/calculadora/dados-abertos/versao|regime-geral"
  "hubfiscal-calc-sn|Calculadora Simples Nacional|calculadora-rtc-simples-nacional|api-simples-nacional.jar|http://127.0.0.1:8082/api/versao|simples-nacional"
  "hubfiscal|Hub Fiscal|hub-fiscal|hub-fiscal.jar|http://127.0.0.1:8090/hub/status|hub"
)
UNIDADES=(hubfiscal-calc-rg hubfiscal-calc-sn hubfiscal)

BANCO_RG="$RAIZ/calculadora-rtc-regime-regular/calculadora/db/calculadora-pro.db"
BANCO_SN="$RAIZ/calculadora-rtc-simples-nacional/calculadora/db/calculadora-pro.db"

if [[ -t 1 ]]; then AZUL=$'\e[36m'; VERDE=$'\e[32m'; VERMELHO=$'\e[31m'; AMARELO=$'\e[33m'; FIM=$'\e[0m'; else AZUL=; VERDE=; VERMELHO=; AMARELO=; FIM=; fi
etapa() { echo; echo "${AZUL}==> $*${FIM}"; }
ok()    { echo "${VERDE}    OK  $*${FIM}"; }
falha() { echo "${VERMELHO}    !!  $*${FIM}" >&2; }
aviso() { echo "${AMARELO}    --  $*${FIM}"; }
morrer() { falha "$*"; exit 1; }

exigir_root() {
  [[ $EUID -eq 0 ]] || morrer "Rode com sudo: sudo bash $0 ${*:-}"
}

# Executa um comando como o usuário do serviço, com o Java 25 do hub
como_servico() {
  runuser -u "$USUARIO_SERVICO" -- env JAVA_HOME="$JAVA_HOME_HUB" PATH="$JAVA_HOME_HUB/bin:/usr/local/bin:/usr/bin:/bin" \
    HOME="$HOME_SERVICO" "$@"
}

maven() {  # maven <pasta> <argumentos...>
  local pasta=$1; shift
  ( cd "$RAIZ/$pasta" && como_servico sh ./mvnw "$@" --batch-mode -q )
}

git_servico() {  # git_servico <pasta> <argumentos...>
  local pasta=$1; shift
  como_servico git -C "$RAIZ/$pasta" "$@"
}

# Gatilho do botão "Atualizar agora": quando o hub grava logs/pedido-atualizacao.json, o systemd (root) roda a mesma
# verificação do agendamento das 03:00 (hubfiscal-atualizacao.service). O hub continua sem nenhum privilégio.
escrever_gatilho_atualizacao() {
  [[ -f /etc/systemd/system/hubfiscal-atualizacao.service ]] || return 0
  cat >/etc/systemd/system/hubfiscal-atualizacao.path <<EOF
[Unit]
Description=Hub Fiscal - atualização das calculadoras pedida pela tela Situação do sistema

[Path]
PathExists=$ARQUIVO_PEDIDO
Unit=hubfiscal-atualizacao.service

[Install]
WantedBy=multi-user.target
EOF
  systemctl daemon-reload
  systemctl enable --now hubfiscal-atualizacao.path --quiet
}

escrever_unidade() {  # nome descrição pasta argumentos-java jar log depende-de
  local nome=$1 descricao=$2 pasta=$3 args=$4 jar=$5 log=$6 depende=$7
  cat >"/etc/systemd/system/$nome.service" <<EOF
[Unit]
Description=$descricao
After=network-online.target ${depende}
Wants=network-online.target ${depende}

[Service]
User=$USUARIO_SERVICO
Group=$USUARIO_SERVICO
WorkingDirectory=$RAIZ/$pasta
ExecStart=$JAVA_HOME_HUB/bin/java $args -jar target/$jar
Restart=on-failure
RestartSec=10
# o Java encerra com 143 ao receber o pedido de parada: é um encerramento normal
SuccessExitStatus=143
StandardOutput=append:$LOGS/$log.log
StandardError=append:$LOGS/$log.err
NoNewPrivileges=true
PrivateTmp=true
ProtectSystem=full
ProtectHome=true

[Install]
WantedBy=multi-user.target
EOF
}

# Unidade do hub (também reescrita pelo atualizar-hub, para instalações antigas ganharem o limite de memória)
escrever_unidade_hub() {
  escrever_unidade hubfiscal "Hub Fiscal" hub-fiscal "-Xmx$MEMORIA_HUB -XX:+ExitOnOutOfMemoryError" hub-fiscal.jar hub \
    "hubfiscal-calc-rg.service hubfiscal-calc-sn.service"
  ok "Memória máxima do hub: $MEMORIA_HUB"
}

# Rotação dos logs (diária, 30 dias, compactados) e backup diário de dados/ (usuários, empresas e logo)
configurar_logs_e_backup() {
  cat >/etc/logrotate.d/hubfiscal <<EOF
$LOGS/*.log $LOGS/*.err {
    daily
    rotate 30
    compress
    delaycompress
    missingok
    notifempty
    # os serviços escrevem com append: copia e esvazia sem precisar reiniciá-los
    copytruncate
    su $USUARIO_SERVICO $USUARIO_SERVICO
}
EOF
  cat >/etc/systemd/system/hubfiscal-backup.service <<EOF
[Unit]
Description=Hub Fiscal - backup de dados/ (usuários, empresas e logo)

[Service]
Type=oneshot
ExecStart=/bin/bash $RAIZ/scripts/linux/hub.sh backup
EOF
  cat >/etc/systemd/system/hubfiscal-backup.timer <<EOF
[Unit]
Description=Hub Fiscal - backup diário de dados/ ($HORARIO_BACKUP)

[Timer]
OnCalendar=*-*-* $HORARIO_BACKUP:00
Persistent=true

[Install]
WantedBy=timers.target
EOF
  systemctl daemon-reload
  systemctl enable --now hubfiscal-backup.timer --quiet
  ok "Logs com rotação diária (30 dias) e backup diário de dados/ às $HORARIO_BACKUP em $BACKUPS ($COPIAS_BACKUP cópias)"
}

# Ajustes deste servidor, fora do repositório (o git pull do atualizar-hub não mexe):
#   hub.yml       configurações do hub (ex.: hub.alertas-url), lido pelo hub (spring.config.import)
#   backup.senha  frase da criptografia dos backups (só root lê); sem ela os backups saem sem criptografia
#   backup.conf   BACKUP_DESTINO="usuario@servidor:/pasta" (ou uma pasta montada): cópia de cada backup fora da VM
CONF_DIR=/etc/hubfiscal
SENHA_BACKUP=$CONF_DIR/backup.senha
CONF_BACKUP=$CONF_DIR/backup.conf

# Aviso de segurança/falha pelos scripts: mesmo destino do hub (hub.alertas-url em /etc/hubfiscal/hub.yml) e o log
avisar_script() {  # avisar_script <assunto> <mensagem>
  local url texto="Hub Fiscal – $1: $2"
  echo "[ALERTA] $1: $2" >>"$LOGS/atualizacao.log"
  url=$(grep -E '^\s*alertas-url:' "$CONF_DIR/hub.yml" 2>/dev/null | head -1 | sed -E 's/^\s*alertas-url:\s*//; s/^["'"'"']//; s/["'"'"']\s*$//')
  [[ -z "$url" || "$url" == desativada ]] && return 0
  if [[ "$url" == *discord.com/api/webhooks* ]]; then
    curl -fsS -m 10 -H 'Content-Type: application/json' -d "$(jq -n --arg t "$texto" '{content: $t}')" "$url" >/dev/null || true
  elif [[ "$url" == *hooks.slack.com* ]]; then
    curl -fsS -m 10 -H 'Content-Type: application/json' -d "$(jq -n --arg t "$texto" '{text: $t}')" "$url" >/dev/null || true
  else
    curl -fsS -m 10 -H 'Content-Type: text/plain; charset=utf-8' --data-binary "$texto" "$url" >/dev/null || true
  fi
}

# Cópia de dados/ em backups/: bancos SQLite copiados com o .backup do sqlite3 (consistentes mesmo com o hub
# gravando), tar.gz criptografado com AES-256 (gpg) quando existe /etc/hubfiscal/backup.senha, restauração conferida
# logo em seguida (descompacta, integridade dos bancos e quantidade de usuários), cópia para fora da VM quando
# /etc/hubfiscal/backup.conf define BACKUP_DESTINO, e só as últimas $COPIAS_BACKUP cópias mantidas aqui
fazer_backup() {
  local tmp base final destino=""
  [[ -d "$RAIZ/dados" ]] || { aviso "Nada a copiar: $RAIZ/dados não existe"; return 0; }
  mkdir -p "$BACKUPS" && chmod 750 "$BACKUPS"
  tmp=$(mktemp -d)
  cp -a "$RAIZ/dados" "$tmp/dados"
  if command -v sqlite3 >/dev/null; then
    local db
    for db in "$RAIZ"/dados/*.db; do
      [[ -f "$db" ]] && sqlite3 "$db" ".backup '$tmp/dados/$(basename "$db")'"
    done
  fi
  base="$BACKUPS/dados-$(date +%Y%m%d-%H%M%S).tar.gz"
  tar -czf "$base" -C "$tmp" dados
  rm -rf "$tmp"
  if [[ -s "$SENHA_BACKUP" ]]; then
    gpg --batch --yes --quiet --pinentry-mode loopback --passphrase-file "$SENHA_BACKUP" --symmetric --cipher-algo AES256 \
      -o "$base.gpg" "$base" && rm -f "$base" && final="$base.gpg" || { falha "Criptografia do backup falhou"; final="$base"; }
  else
    final="$base"
    aviso "Backup sem criptografia (crie a chave com: sudo bash $RAIZ/scripts/linux/hub.sh backup-chave)"
  fi
  chmod 640 "$final"
  ls -1t "$BACKUPS"/dados-*.tar.gz* 2>/dev/null | tail -n +$((COPIAS_BACKUP + 1)) | xargs -r rm -f
  ok "Backup gravado: $final"
  verificar_backup "$final" || avisar_script "Backup com problema" "a restauração de teste de $(basename "$final") falhou. Veja logs/ultimo-backup.json."
  if [[ -f "$CONF_BACKUP" ]]; then
    # shellcheck disable=SC1090
    destino=$(. "$CONF_BACKUP"; echo "${BACKUP_DESTINO:-}")
  fi
  if [[ -n "$destino" ]]; then
    if rsync -a -e "ssh -o BatchMode=yes -o ConnectTimeout=20" "$final" "$destino/" 2>>"$LOGS/atualizacao.log"; then
      ok "Cópia enviada para fora da VM: $destino"
    else
      falha "Cópia para $destino falhou"
      avisar_script "Backup fora da VM falhou" "não foi possível enviar $(basename "$final") para $destino."
    fi
  else
    aviso "Backup só nesta VM (configure BACKUP_DESTINO em $CONF_BACKUP para mandar uma cópia para fora)"
  fi
}

# Restaura um backup numa pasta temporária e confere: descriptografa, descompacta, roda PRAGMA integrity_check em
# cada banco e compara a quantidade de usuários com a do banco em uso. Resultado em logs/ultimo-backup.json.
verificar_backup() {  # verificar_backup [arquivo] (padrão: o mais recente)
  local arq=${1:-$(ls -1t "$BACKUPS"/dados-*.tar.gz* 2>/dev/null | head -1)} tmp ok_=1 detalhes=() usuarios="" atual=""
  [[ -n "$arq" && -f "$arq" ]] || { falha "Nenhum backup encontrado em $BACKUPS"; return 1; }
  tmp=$(mktemp -d)
  if [[ "$arq" == *.gpg ]]; then
    gpg --batch --quiet --pinentry-mode loopback --passphrase-file "$SENHA_BACKUP" -d "$arq" 2>/dev/null | tar -xz -C "$tmp" 2>/dev/null \
      || { ok_=0; detalhes+=("não foi possível descriptografar/descompactar"); }
  else
    tar -xzf "$arq" -C "$tmp" 2>/dev/null || { ok_=0; detalhes+=("não foi possível descompactar"); }
  fi
  if [[ $ok_ == 1 ]] && command -v sqlite3 >/dev/null; then
    local db r
    for db in "$tmp"/dados/*.db; do
      [[ -f "$db" ]] || continue
      r=$(sqlite3 "$db" "PRAGMA integrity_check;" 2>&1)
      [[ "$r" == ok ]] && detalhes+=("$(basename "$db"): íntegro") || { ok_=0; detalhes+=("$(basename "$db"): $r"); }
    done
    usuarios=$(sqlite3 "$tmp/dados/hub-usuarios.db" "SELECT COUNT(*) FROM usuario;" 2>/dev/null)
    atual=$(sqlite3 "$RAIZ/dados/hub-usuarios.db" "SELECT COUNT(*) FROM usuario;" 2>/dev/null)
    [[ -n "$atual" && "$usuarios" != "$atual" ]] && { ok_=0; detalhes+=("usuários no backup: ${usuarios:-?}, em uso: $atual"); }
  fi
  rm -rf "$tmp"
  jq -n --arg a "$(basename "$arq")" --arg d "$(date +%Y-%m-%dT%H:%M:%S)" --argjson ok "$([[ $ok_ == 1 ]] && echo true || echo false)" \
    --arg u "${usuarios:-}" --argjson det "$(printf '%s\n' "${detalhes[@]}" | jq -R . | jq -s .)" \
    '{arquivo: $a, verificadoEm: $d, restauracaoOk: $ok, usuarios: $u, detalhes: $det}' >"$LOGS/ultimo-backup.json"
  if [[ $ok_ == 1 ]]; then ok "Restauração de teste OK: $(basename "$arq") (${detalhes[*]})"; else falha "Restauração de teste FALHOU: ${detalhes[*]}"; return 1; fi
}

# Chave da criptografia dos backups: frase aleatória em /etc/hubfiscal/backup.senha (só root). Guarde uma cópia fora
# da VM (gerenciador de senhas): sem ela, os backups criptografados não podem ser abertos.
gerar_chave_backup() {
  mkdir -p "$CONF_DIR"
  if [[ -s "$SENHA_BACKUP" ]]; then aviso "A chave já existe em $SENHA_BACKUP (não foi trocada)"; return 0; fi
  ( umask 077; head -c 48 /dev/urandom | base64 | tr -d '\n' >"$SENHA_BACKUP" )
  chmod 600 "$SENHA_BACKUP"
  ok "Chave criada em $SENHA_BACKUP. Copie o conteúdo para um lugar seguro FORA da VM:"
  echo "   sudo cat $SENHA_BACKUP"
}

# Pasta de configuração do servidor e vigilância das tentativas de login pelo fail2ban (se estiver instalado)
configurar_seguranca() {
  mkdir -p "$CONF_DIR"
  chown root:"$USUARIO_SERVICO" "$CONF_DIR" && chmod 750 "$CONF_DIR"
  if [[ ! -f "$CONF_DIR/hub.yml" ]]; then
    cat >"$CONF_DIR/hub.yml" <<'EOF'
# Ajustes deste servidor (o "hub.sh atualizar-hub" não mexe neste arquivo). Depois de alterar: hub.sh reiniciar
hub:
  # Avisos de segurança no celular: ntfy (ex.: https://ntfy.sh/um-topico-dificil-de-adivinhar), Discord ou Slack
  alertas-url: desativada
EOF
  fi
  chown root:"$USUARIO_SERVICO" "$CONF_DIR/hub.yml" && chmod 640 "$CONF_DIR/hub.yml"
  if command -v fail2ban-client >/dev/null && [[ -d /etc/fail2ban ]]; then
    cat >/etc/fail2ban/filter.d/hubfiscal.conf <<'EOF'
# Hub Fiscal: senhas erradas e logins bloqueados registrados pelo hub (logs/hub.log)
[Definition]
failregex = Login recusado: \S+ de <HOST> \(tentativa
            Login bloqueado \(tentativas excedidas\): \S+ de <HOST>\s*$
ignoreregex =
EOF
    cat >/etc/fail2ban/jail.d/hubfiscal.conf <<EOF
# Hub Fiscal: 10 erros de login em 10 minutos bloqueiam o endereço por 1 hora no firewall (além do bloqueio do hub)
[hubfiscal]
enabled  = true
port     = 8090,80,443
filter   = hubfiscal
logpath  = $LOGS/hub.log
maxretry = 10
findtime = 10m
bantime  = 1h
EOF
    systemctl reload fail2ban 2>/dev/null || systemctl restart fail2ban 2>/dev/null || true
    ok "fail2ban vigiando os logins do hub (10 erros em 10 min → 1 h de bloqueio)"
  else
    aviso "fail2ban não instalado: o bloqueio por tentativas fica só no hub (instale com: sudo apt install -y fail2ban)"
  fi
}

# Firewall (ufw), só quando pedido: mostra o que está aberto, avisa o que será fechado e pede confirmação.
# Não roda sozinho no instalar/atualizar porque a VM pode ter outros sistemas que precisam de portas abertas.
configurar_firewall() {
  command -v ufw >/dev/null || morrer "ufw não instalado (sudo apt install -y ufw)"
  local ssh_porta abertas liberadas resp so_rede=""
  ssh_porta=$(sshd -T 2>/dev/null | awk '/^port /{print $2; exit}'); ssh_porta=${ssh_porta:-22}
  etapa "Portas abertas para fora desta VM hoje"
  abertas=$(ss -ltnH | awk '{print $4}' | grep -vE '^(127\.|\[::1\]|\[::ffff:127\.)' | sed -E 's/.*:([0-9]+)$/\1/' | sort -nu)
  echo "   $abertas" | tr '\n' ' '; echo
  read -rp "A porta 8090 (hub) deve ficar aberta para a INTERNET? [s/N] " resp
  [[ "$resp" =~ ^[sS]$ ]] || so_rede=1
  liberadas="$ssh_porta 80 443 8090"
  echo "Serão liberadas: $ssh_porta (SSH), 80 e 443 (web), 8090 (hub$([[ -n $so_rede ]] && echo ', só redes internas'))."
  local p fechar=()
  for p in $abertas; do [[ " $liberadas " == *" $p "* ]] || fechar+=("$p"); done
  [[ ${#fechar[@]} -gt 0 ]] && aviso "Ficarão FECHADAS para fora: ${fechar[*]} (confira se nenhum outro sistema precisa delas)"
  read -rp "Digite ATIVAR para ligar o firewall: " resp
  [[ "$resp" == ATIVAR ]] || { aviso "Nada foi alterado."; return 0; }
  ufw default deny incoming >/dev/null; ufw default allow outgoing >/dev/null
  ufw allow "$ssh_porta"/tcp comment 'SSH' >/dev/null
  ufw allow 80/tcp comment 'web' >/dev/null; ufw allow 443/tcp comment 'web' >/dev/null
  if [[ -n $so_rede ]]; then
    for p in 10.0.0.0/8 172.16.0.0/12 192.168.0.0/16; do ufw allow from "$p" to any port 8090 proto tcp comment 'Hub Fiscal' >/dev/null; done
  else
    ufw allow 8090/tcp comment 'Hub Fiscal' >/dev/null
  fi
  ufw --force enable >/dev/null
  ok "Firewall ativo"; ufw status verbose
}

# Registra o horário do timer de atualização para o hub (só se o timer estiver habilitado)
gravar_agendamento() {
  if ! systemctl is-enabled --quiet hubfiscal-atualizacao.timer 2>/dev/null; then
    rm -f "$ARQUIVO_AGENDAMENTO"
    return 0
  fi
  mkdir -p "$LOGS"
  local tmp="$ARQUIVO_AGENDAMENTO.tmp"
  printf '{"horario": "%s", "sistema": "linux", "tarefa": "hubfiscal-atualizacao.timer", "gravadoEm": "%s"}\n' \
    "$HORARIO_ATUALIZACAO" "$(date +%Y-%m-%dT%H:%M:%S)" >"$tmp" && chmod 644 "$tmp" && mv -f "$tmp" "$ARQUIVO_AGENDAMENTO"
}

# ---------------------------------------------------------------- leitura de RAR
# O Java não lê RAR: o hub usa o 7-Zip oficial (7zz, de 7-zip.org) em /usr/local/bin. O pacote "7zip" do
# Ubuntu/Debian vem SEM o módulo de RAR (licença): lista os nomes, mas descompacta arquivos vazios, e o hub
# acusava "Formato não reconhecido" em cada XML (03/12/2026, RARs do WinRAR 7). Versão e SHA-256 fixos: só instala
# o arquivo conferido. Falha aqui não impede o resto: sem o 7zz, o hub avisa que não abriu o RAR.
SETE_ZIP_VERSAO=2501
declare -A SETE_ZIP_SHA256=(
  [x64]=4ca3b7c6f2f67866b92622818b58233dc70367be2f36b498eb0bdeaaa44b53f4
  [arm64]=39c5140f02ce4436599303c59a149f654cb1bbc47cdc105a942120d747ae040d
)
instalar_leitor_rar() {
  local destino=/usr/local/bin/7zz
  if [[ -x "$destino" ]] && "$destino" i 2>/dev/null | grep -q "7-Zip (z) 25"; then return 0; fi
  local arq
  case "$(uname -m)" in x86_64) arq=x64 ;; aarch64) arq=arm64 ;; *) aviso "Processador $(uname -m): sem 7-Zip, arquivos RAR não serão lidos"; return 0 ;; esac
  etapa "Instalando o leitor de RAR (7-Zip ${SETE_ZIP_VERSAO} oficial)"
  local tmp; tmp=$(mktemp -d)
  local nome="7z${SETE_ZIP_VERSAO}-linux-${arq}.tar.xz"
  if ! curl -fsSL "https://www.7-zip.org/a/$nome" -o "$tmp/$nome" \
     && ! curl -fsSL "https://github.com/ip7z/7zip/releases/download/${SETE_ZIP_VERSAO:0:2}.${SETE_ZIP_VERSAO:2}/$nome" -o "$tmp/$nome"; then
    rm -rf "$tmp"; aviso "Download do 7-Zip falhou: arquivos RAR não serão lidos (ZIP continua normal)"; return 0
  fi
  if ! echo "${SETE_ZIP_SHA256[$arq]}  $tmp/$nome" | sha256sum -c --status; then
    rm -rf "$tmp"; aviso "7-Zip baixado não confere com o SHA-256 esperado: não instalado"; return 0
  fi
  if tar -xJf "$tmp/$nome" -C "$tmp" 7zz && install -m 755 "$tmp/7zz" "$destino"; then
    ok "Leitor de RAR instalado ($destino)"
  else
    aviso "Não foi possível extrair o 7-Zip: arquivos RAR não serão lidos (ZIP continua normal)"
  fi
  rm -rf "$tmp"
}

# ---------------------------------------------------------------- Java 25 (Eclipse Temurin, portátil)
instalar_java() {
  if [[ -x "$JAVA_HOME_HUB/bin/java" ]]; then ok "Java 25 já instalado ($(readlink "$JAVA_HOME_HUB"))"; return 0; fi
  local arq
  case "$(uname -m)" in x86_64) arq=x64 ;; aarch64) arq=aarch64 ;; *) falha "Processador $(uname -m) não suportado"; return 1 ;; esac
  etapa "Baixando o Java 25 (Eclipse Temurin, ~200 MB)"
  mkdir -p "$RAIZ/tools"
  curl -fsSL "https://api.adoptium.net/v3/binary/latest/25/ga/linux/$arq/jdk/hotspot/normal/eclipse" -o "$RAIZ/tools/jdk25.tar.gz" || { falha "Download do Java falhou"; return 1; }
  tar -xzf "$RAIZ/tools/jdk25.tar.gz" -C "$RAIZ/tools" || { falha "Não foi possível extrair o Java"; return 1; }
  rm -f "$RAIZ/tools/jdk25.tar.gz"
  local pasta
  pasta=$(find "$RAIZ/tools" -maxdepth 1 -type d -name 'jdk-25*' | sort | tail -n 1)
  [[ -n "$pasta" ]] || { falha "Pasta do JDK 25 não encontrada após extrair"; return 1; }
  ln -sfn "$(basename "$pasta")" "$JAVA_HOME_HUB"
  ok "Java instalado em $pasta"
}

# ---------------------------------------------------------------- calculadoras, banco oficial e compilação
baixar_calculadoras() {
  local r
  for r in "${REPOS[@]}"; do
    [[ -f "$RAIZ/$r/pom.xml" ]] && continue
    etapa "Baixando a calculadora oficial $r (GitHub da Receita Federal)"
    como_servico git clone --depth 50 "${URL_REPO[$r]}" "$RAIZ/$r" || { falha "git clone falhou para $r"; return 1; }
    ok "$r baixada"
  done
}

gerar_banco() {
  etapa "Gerando o banco de dados oficial (Flyway)"
  como_servico mkdir -p "$(dirname "$BANCO_RG")" || return 1
  rm -f "$BANCO_RG"
  maven calculadora-rtc-regime-regular flyway:migrate -Dflyway.configFiles=flyway/flyway-pro.conf || { falha "Flyway falhou"; return 1; }
  ok "Banco gerado: $BANCO_RG"
}

copiar_banco_simples() {
  como_servico mkdir -p "$(dirname "$BANCO_SN")" || return 1
  como_servico cp -f "$BANCO_RG" "$BANCO_SN" || return 1
  ok "Banco copiado para a calculadora do Simples Nacional"
}

compilar() {  # compilar <pasta> <nome>
  etapa "Compilando $2"
  maven "$1" clean package -DskipTests || { falha "Compilação falhou: $2"; return 1; }
  ok "$2 compilado"
}

compilar_todos() {
  local s unidade nome pasta jar url log
  for s in "${SERVICOS[@]}"; do
    IFS='|' read -r unidade nome pasta jar url log <<<"$s"
    compilar "$pasta" "$nome" || return 1
  done
}

# ---------------------------------------------------------------- serviços
url_ok() {
  local codigo
  codigo=$(curl -s -o /dev/null -m 3 -w '%{http_code}' "$1" 2>/dev/null) || true
  # 401/403: o serviço está no ar, só exige login (o hub protege /hub/status)
  [[ "$codigo" == 200 || "$codigo" == 401 || "$codigo" == 403 ]]
}

aguardar_servicos() {
  local s unidade nome pasta jar url log i todos=0
  for s in "${SERVICOS[@]}"; do
    IFS='|' read -r unidade nome pasta jar url log <<<"$s"
    for ((i = 0; i < 90; i++)); do url_ok "$url" && break; sleep 2; done
    if url_ok "$url"; then ok "$nome respondendo"; else falha "$nome não respondeu. Veja: sudo bash $RAIZ/scripts/linux/hub.sh logs $log"; todos=1; fi
  done
  return $todos
}

iniciar_servicos() {
  local s unidade nome pasta jar url log
  [[ -f "$BANCO_RG" ]] || gerar_banco || return 1
  [[ -f "$BANCO_SN" ]] || copiar_banco_simples || return 1
  for s in "${SERVICOS[@]}"; do
    IFS='|' read -r unidade nome pasta jar url log <<<"$s"
    [[ -f "$RAIZ/$pasta/target/$jar" ]] || compilar "$pasta" "$nome" || return 1
  done
  etapa "Iniciando os serviços"
  systemctl start "${UNIDADES[@]}" || { falha "systemctl start falhou"; return 1; }
  aguardar_servicos
}

parar_servicos() {
  systemctl stop hubfiscal hubfiscal-calc-sn hubfiscal-calc-rg && ok "Serviços parados"
}

# Depois de baixar uma versão nova das calculadoras: banco, compilação dos três serviços e início
reconstruir() {
  gerar_banco && copiar_banco_simples && compilar_todos && iniciar_servicos
}

mostrar_enderecos() {
  local ip
  echo
  echo "${AMARELO}Hub Fiscal disponível em:${FIM}"
  for ip in $(hostname -I 2>/dev/null); do
    [[ "$ip" == *:* ]] && continue
    echo "   http://$ip:8090"
  done
  echo "   http://$(hostname).mshome.net:8090   (computador do Hyper-V, quando a VM usa o Default Switch)"
}
