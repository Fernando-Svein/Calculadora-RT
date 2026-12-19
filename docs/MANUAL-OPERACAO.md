# Hub Fiscal – Manual de instalação, operação e histórico

Documento de consulta para quem administra o Hub Fiscal: como a VM de produção foi montada, como instalar do zero,
os comandos do dia a dia, **como atualizar a ferramenta e a base da Receita**, problemas já enfrentados (e a solução de
cada um) e os bugs corrigidos ao longo do projeto.

> Atalho para o que mais se usa:
>
> | Preciso de… | Comando (no SSH da VM) |
> |---|---|
> | Atualizar o **Hub Fiscal** (versão nova publicada no GitHub) | `sudo bash /opt/hub-fiscal/scripts/linux/hub.sh atualizar-hub` |
> | Atualizar a **base das calculadoras da Receita** agora | Tela **Sistema → Situação do sistema → Atualizar agora**, ou `sudo bash /opt/hub-fiscal/scripts/linux/hub.sh verificar` |
> | Ver se está tudo no ar | `sudo bash /opt/hub-fiscal/scripts/linux/hub.sh status` |
> | Ver o log do hub | `sudo bash /opt/hub-fiscal/scripts/linux/hub.sh logs hub` (Ctrl+C sai) |
> | Reiniciar tudo | `sudo bash /opt/hub-fiscal/scripts/linux/hub.sh reiniciar` |
> | Testar a classificação de cClassTrib (cópia isolada, ~15 s) | `bash /opt/hub-fiscal/scripts/linux/hub.sh testar` |
> | Endereço para os usuários | `http://hubfiscal:8090` |

---

## 1. Visão geral

O Hub Fiscal é uma aplicação web interna do departamento fiscal, construída **sobre as calculadoras oficiais da Receita
Federal/Serpro** (CBS, IBS e Imposto Seletivo – LC 214/2025). São três serviços Java na mesma máquina:

| Serviço | Porta | Acesso | O que é |
|---|---|---|---|
| Calculadora Regime Geral (regime normal) | 8080 | só a própria VM (127.0.0.1) | repositório oficial `calculadora-rtc-regime-regular`, sem modificação |
| Calculadora Simples Nacional | 8082 | só a própria VM (127.0.0.1) | repositório oficial `calculadora-rtc-simples-nacional`, sem modificação |
| **Hub Fiscal** | **8090** | rede interna | aplicação do escritório (login, telas, lotes, relatórios) |

Regras que não mudam:

- Os repositórios da Receita **nunca são alterados**: são clonados do GitHub oficial e atualizados com `git pull`.
- As calculadoras rodam no modo **offline** definido pela própria Receita: base de dados local (SQLite), cálculo idêntico
  ao da versão online, sem enviar dados para fora. A "Situação do sistema" mostra "Ambiente: offline" – é o esperado.
- Só o hub fica acessível na rede; ele exige login e aplica as permissões de cada usuário.

Repositório: `https://github.com/Fernando-Svein/Calculadora-RT` (público), com duas branches:

| Branch | Uso |
|---|---|
| `main` | desenvolvimento (Windows), com os testes automatizados (`testes\`) e os scripts `.bat`/`hub.ps1` |
| `ubuntu-server` | **produção (VM Linux)**: a `main` sem os arquivos do Windows e sem `testes\`, com o README de Linux |

---

## 2. A VM de produção (como foi montada)

### 2.1 Hyper-V (servidor Windows)

| Item | Valor usado |
|---|---|
| Nome | `HubFiscal` |
| Geração | **2** |
| Memória | **24 GB fixos** (memória dinâmica desligada: são três serviços Java; o hub usa metade) |
| Processadores | 8 virtuais |
| Disco | 60 GB |
| Rede | **switch Externo** (a VM recebe IP da rede do escritório) |
| Inicialização segura | modelo **Autoridade de Certificação UEFI da Microsoft** (sem isso o Ubuntu não dá boot) |
| Ação de início automático | **Sempre iniciar** – ver abaixo |

A VM precisa ligar sozinha quando o servidor físico reinicia. No PowerShell do servidor Hyper-V (como administrador):

```powershell
Get-VM HubFiscal | Select-Object Name, State, AutomaticStartAction
Set-VM -Name HubFiscal -AutomaticStartAction Start -AutomaticStartDelay 30
```

> O padrão do Hyper-V é "iniciar só se estava ligada quando o servidor desligou": se alguém desligar a VM antes de
> reiniciar o servidor, ela fica desligada. Com `Start`, sempre liga.

### 2.2 Instalação do Ubuntu Server 24.04 LTS

Telas do instalador:

1. Idioma Português; teclado **Portuguese (Brazil)**.
2. Tipo: **Ubuntu Server** (não o "minimized").
3. Rede: deixar por DHCP (o IP fixo é feito por reserva no roteador – item 2.4) ou fixar em **Edit IPv4 → Manual**.
4. Proxy em branco; mirror padrão.
5. Armazenamento: **Use an entire disk**.
6. Perfil:
   - Seu nome: `HubFiscal`
   - **Nome do servidor: `hubfiscal`** (é o nome pelo qual a rede encontra a VM)
   - **Usuário: `hub`** + senha forte (é pedida também no `sudo`)
7. Ubuntu Pro: **Skip for now**.
8. **Marcar "Install OpenSSH server"** (acesso pelo SSH).
9. Snaps: nenhum. Ao final, **Reboot Now** (e ejetar a ISO em Mídia → DVD).

### 2.3 Acesso pelo SSH

Do computador do escritório (PowerShell):

```powershell
ssh hub@hubfiscal
```

(ou `ssh hub@192.168.1.126`). Na primeira vez, responda `yes` para aceitar a chave do servidor.

### 2.4 Nome na rede (`http://hubfiscal:8090`)

- O nome da VM foi definido na instalação (`hubfiscal`). Quando a VM pega IP por DHCP, ela informa esse nome e o
  **roteador** passa a responder por ele (`ping hubfiscal` responde como `hubfiscal.localdomain [192.168.1.126]`).
  Por isso `http://hubfiscal:8090` funciona em todos os computadores que usam esse roteador.
- **Pendência recomendada:** reservar o IP **192.168.1.126** para a VM no DHCP do roteador ("Reserva de DHCP"/"Address
  Reservation", pelo MAC da VM – `ip -br link`). Sem a reserva, o IP pode mudar num reinício.
- Alternativa em redes com domínio (Active Directory): registro **A** `hubfiscal` → IP da VM no DNS do controlador:
  `Add-DnsServerResourceRecordA -ZoneName "suaempresa.local" -Name "hubfiscal" -IPv4Address "192.168.1.126"`.
- Para conferir num computador: `ipconfig /flushdns`, depois `nslookup hubfiscal` e `ping hubfiscal`.

### 2.5 Firewall e segurança

- O instalador mostra "Firewall (ufw) inativo: nada a fazer": é só informativo. As calculadoras atendem apenas a
  própria VM; da rede só responde o hub (8090, com login) e o SSH (22).
- Firewall pelo próprio hub: `sudo bash /opt/hub-fiscal/scripts/linux/hub.sh firewall`. Mostra as portas abertas
  para fora hoje, pergunta se a 8090 fica aberta para a internet ou só para redes internas, avisa quais portas serão
  **fechadas** e só liga o ufw se você digitar `ATIVAR`. Libera sempre o SSH (a porta configurada no sshd), 80 e 443.
  Não roda sozinho no instalar/atualizar, porque a VM pode ter outros sistemas usando portas. Confira antes o que são
  portas desconhecidas (ex.: `sudo ss -ltnp | grep 9101`).
- **fail2ban** (se instalado: `sudo apt install -y fail2ban`): o instalador e o `atualizar-hub` criam o filtro
  `/etc/fail2ban/filter.d/hubfiscal.conf` e a regra `jail.d/hubfiscal.conf`. 10 erros de login em 10 minutos
  bloqueiam o endereço no firewall por 1 hora, além do bloqueio do próprio hub. Ver bloqueados:
  `sudo fail2ban-client status hubfiscal`; desbloquear: `sudo fail2ban-client set hubfiscal unbanip <ip>`.
- **Bloqueio no hub:** 5 senhas erradas bloqueiam aquele usuário **naquele computador** por 15 minutos (a dona da
  conta continua entrando do computador dela); 30 erros do mesmo usuário vindos de vários computadores bloqueiam a
  conta; 20 erros de um computador em vários usuários bloqueiam o computador. Reativar o usuário ou redefinir a
  senha (tela Usuários) desbloqueia na hora.
- **Limites de uso por usuário** (`hub.limites`): lotes, planilhas/PDFs e consultas de CNPJ a cada 10 minutos e
  cálculos (inclusive a validação de XML) por minuto.
  Ao passar: HTTP 429 com "tente novamente em…" e um alerta. Protege contra abuso ou sessão roubada.
- **Sessão:** expira após 8 h sem uso e, mesmo em uso contínuo, após 12 h (`hub.sessao-maxima-horas`).
- **Alertas de segurança:** computador/conta bloqueados, limite de uso atingido, erro interno e backup com problema
  vão para o log com `[ALERTA]` (`grep ALERTA /opt/hub-fiscal/logs/hub.log`). Para receber no celular, informe
  `hub.alertas-url` em `/etc/hubfiscal/hub.yml` (ver seção 7): ntfy (app gratuito; use um tópico difícil de
  adivinhar, ex.: `https://ntfy.sh/hubfiscal-8f3k2q9x`), webhook do Discord ou do Slack. Mesmo assunto no máximo a
  cada 10 minutos.
- **Monitor de disponibilidade:** `http://<servidor>:8090/saude` responde `{"status":"ok"}` sem login (para
  UptimeRobot, Uptime Kuma etc.). Não mostra mais nada; a situação detalhada fica em Sistema → Situação do sistema.
- Uso **somente interno**: nunca redirecionar a porta 8090 para a internet. O acesso é HTTP (sem criptografia);
  HTTPS com certificado interno é o próximo passo recomendado se houver Wi-Fi de visitantes na mesma rede.

---

## 3. Instalação do Hub Fiscal na VM (do zero)

No SSH da VM:

```bash
sudo apt update && sudo apt upgrade -y
sudo apt install -y git
sudo git clone -b ubuntu-server https://github.com/Fernando-Svein/Calculadora-RT.git /opt/hub-fiscal
sudo bash /opt/hub-fiscal/scripts/linux/instalar.sh
```

O `instalar.sh` (10 a 20 minutos) faz tudo e pode ser rodado de novo sem problema:

1. instala git, curl, jq;
2. cria o usuário de sistema `hubfiscal` (sem login; dono dos arquivos e dos processos);
3. baixa o Java 25 (Eclipse Temurin) para `/opt/hub-fiscal/tools/`;
4. baixa as calculadoras do GitHub da Receita, gera a base oficial (Flyway) e compila os três serviços;
5. registra no systemd `hubfiscal-calc-rg`, `hubfiscal-calc-sn` e `hubfiscal` (ligam com a VM e voltam se caírem);
6. agenda a verificação diária de atualização da Receita (timer `hubfiscal-atualizacao.timer`, **03:00**) e o gatilho
   do botão "Atualizar agora" (`hubfiscal-atualizacao.path`);
7. libera a porta 8090 no ufw **só se** ele estiver ativo.

Depois, criar o administrador do hub e conferir:

```bash
sudo bash /opt/hub-fiscal/scripts/linux/hub.sh criar-admin
sudo bash /opt/hub-fiscal/scripts/linux/hub.sh status
```

Primeiros passos na tela (`http://hubfiscal:8090`): **Sistema → Usuários** (cadastrar a equipe e as ferramentas de
cada um), **Sistema → Logo do escritório**, **Cadastros → Empresas**.

Arquivos importantes na VM:

| Caminho | Conteúdo |
|---|---|
| `/opt/hub-fiscal/` | projeto (branch `ubuntu-server`) |
| `/opt/hub-fiscal/dados/` | **usuários (`hub-usuarios.db`), empresas (`hub-empresas.db`) e logo – fazer backup** |
| `/opt/hub-fiscal/logs/` | logs dos três serviços, `atualizacao.log`, `ultima-atualizacao.json` |
| `/opt/hub-fiscal/hub-fiscal/src/main/resources/application.yml` | configurações (seção 7) |
| `/etc/systemd/system/hubfiscal*.service/.timer/.path` | serviços, agendamento e gatilho |

---

## 4. Operação do dia a dia (`hub.sh`)

Todos com `sudo bash /opt/hub-fiscal/scripts/linux/hub.sh <comando>`:

| Comando | O que faz |
|---|---|
| `status` | situação dos três serviços, versões, última verificação e próxima atualização |
| `iniciar` / `parar` / `reiniciar` | liga, desliga, reinicia os três serviços |
| `logs [hub\|regime-geral\|simples-nacional]` | acompanha o log (Ctrl+C para sair) |
| `criar-admin` | cria o administrador inicial (só funciona enquanto não há usuários) |
| `verificar` | atualiza as calculadoras **só se** a Receita publicou versão nova; se falhar, volta à anterior |
| `atualizar` | força a atualização das calculadoras (git pull, base nova, compilação, reinício) |
| `atualizar-hub` | baixa a versão nova do **Hub Fiscal** (branch `ubuntu-server`), recompila e reinicia só o hub |
| `backup` | copia `dados/` para `backups/` agora, criptografado se houver chave, confere a restauração e envia cópia para fora se configurado (o automático roda todo dia às 02:30; ficam as 14 últimas cópias) |
| `backup-chave` | cria a chave de criptografia dos backups em `/etc/hubfiscal/backup.senha` (guarde uma cópia fora da VM) |
| `backup-testar` | restaura o último backup numa pasta temporária e confere integridade dos bancos e quantidade de usuários |
| `firewall` | mostra as portas abertas e, com confirmação, liga o ufw só com SSH, 80, 443 e 8090 (ver 2.5) |
| `testar` | testa a classificação de cClassTrib numa cópia do hub na porta 8091 (usuários temporários; não toca no hub em uso): NF-e com um item por situação (correto, REG-011, REG-006, REG-005, REG-029, benefício não aplicado), conferência na calculadora oficial, planilha e vigência 2027. Não precisa de sudo. Arquivos em `scripts/linux/testes/` |

Comandos do systemd úteis:

```bash
systemctl status hubfiscal --no-pager            # hub
systemctl is-enabled hubfiscal hubfiscal-calc-rg hubfiscal-calc-sn   # devem dizer "enabled"
systemctl status hubfiscal-atualizacao.timer hubfiscal-atualizacao.path --no-pager
journalctl -b -u hubfiscal --no-pager | tail -30 # o que aconteceu com o hub neste boot
uptime -s                                        # desde quando a VM está ligada
```

Depois de um reinício da VM, os serviços levam **1 a 2 minutos** para ficar prontos.

---

## 5. Atualizações

### 5.1 Atualizar o Hub Fiscal (versão nova da ferramenta)

Quando uma mudança é publicada no GitHub (branch `ubuntu-server`):

```bash
sudo bash /opt/hub-fiscal/scripts/linux/hub.sh atualizar-hub
```

Ele baixa (`git pull`), devolve os arquivos ao usuário do serviço, atualiza o agendamento e o gatilho, recompila só o
hub e o reinicia (as calculadoras não param). Leva 1 a 2 minutos. Depois, no navegador, **Ctrl+F5**.

> Se a compilação falhar, o hub continua na versão anterior: **não reinicie a VM**, corrija e rode `atualizar-hub` de novo.

### 5.2 Atualizar a base das calculadoras da Receita

- **Automático:** todo dia às 03:00 (timer do systemd). Se a VM estava desligada, roda quando ligar.
- **Na hora, pela tela:** Sistema → Situação do sistema → **Atualizar agora** (administradores). A tela mostra
  "solicitada", "em andamento" e o resultado. Se houver versão nova, as calculadoras e o hub ficam fora do ar por
  alguns minutos – avise a equipe.
- **Na hora, pelo SSH:** `sudo bash /opt/hub-fiscal/scripts/linux/hub.sh verificar`.

Em todos os casos só baixa e recompila quando a Receita publicou versão nova; senão, só registra "em dia". O topo do
hub mostra "Base atualizada em … · Próxima: …".

### 5.3 Fluxo de desenvolvimento (de uma mudança até a VM)

No computador de desenvolvimento (Windows, branch `main`):

1. alterar o código e testar: `parar-hub.bat` → compilar → `iniciar-hub.bat` → **`testar-hub.bat`** (todos os testes
   precisam passar);
2. commit na `main` e `git push`;
3. levar para a produção:
   ```bash
   git checkout ubuntu-server
   git merge main
   # conflitos esperados: arquivos do Windows e testes\ (modificados na main, apagados aqui) → git rm -f <arquivo>
   #   ou git rm -r -f testes ; application.yml → manter o comentário do Linux e as configurações novas;
   #   README.md → manter a versão "Hub Fiscal (Ubuntu Server)"
   git commit --no-edit
   git push
   git checkout main
   ```
4. na VM: `sudo bash /opt/hub-fiscal/scripts/linux/hub.sh atualizar-hub`.

---

## 6. Backup e restauração

- **O que copiar:** a pasta `/opt/hub-fiscal/dados/` (usuários e senhas, empresas e suas particularidades, logo). O
  resto se recria a partir dos repositórios.
- **Backup automático:** todo dia às 02:30 (`hubfiscal-backup.timer`) o hub grava
  `/opt/hub-fiscal/backups/dados-AAAAMMDD-HHMMSS.tar.gz` (bancos copiados com o `.backup` do sqlite3) e mantém as 14
  últimas cópias. Para fazer na hora: `sudo bash /opt/hub-fiscal/scripts/linux/hub.sh backup`.
- **Criptografia (recomendado):** `sudo bash /opt/hub-fiscal/scripts/linux/hub.sh backup-chave` cria
  `/etc/hubfiscal/backup.senha` (só root lê). A partir daí os backups saem como `.tar.gz.gpg` (AES-256). Copie a
  chave (`sudo cat /etc/hubfiscal/backup.senha`) para um gerenciador de senhas **fora da VM**: sem ela, os backups
  criptografados não abrem. Sem chave, o backup continua sendo feito, sem criptografia, com um aviso.
- **Cópia fora da VM:** crie `/etc/hubfiscal/backup.conf` com `BACKUP_DESTINO="usuario@servidor:/pasta/backups"`
  (rsync por SSH com chave, sem senha; teste antes com `sudo ssh usuario@servidor`) ou uma pasta montada
  (`BACKUP_DESTINO="/mnt/nas/hubfiscal"`). Cada backup é enviado logo depois de gravado; se falhar, sai um alerta.
- **Teste de restauração automático:** cada backup é restaurado numa pasta temporária e conferido (descriptografa,
  descompacta, `PRAGMA integrity_check` em cada banco, quantidade de usuários igual à do banco em uso). O resultado
  fica em `/opt/hub-fiscal/logs/ultimo-backup.json`; se falhar, sai um alerta. Para conferir na hora:
  `hub.sh backup-testar`.
- **Restaurar:** `hub.sh parar`; se o arquivo for `.gpg`, primeiro
  `sudo gpg --batch --pinentry-mode loopback --passphrase-file /etc/hubfiscal/backup.senha -o /tmp/dados.tar.gz -d backups/dados-....tar.gz.gpg`;
  depois `sudo tar -xzf <arquivo .tar.gz> -C /opt/hub-fiscal`,
  `sudo chown -R hubfiscal:hubfiscal /opt/hub-fiscal/dados` e `hub.sh iniciar`.
- **Logs:** os arquivos de `logs/` giram todo dia (`/etc/logrotate.d/hubfiscal`), compactados, por 30 dias.
- Alternativa: backup/ponto de verificação da VM inteira no Hyper-V.
- Perdeu o acesso de todos os administradores: `hub.sh parar`, renomeie `dados/hub-usuarios.db`, `hub.sh iniciar` e
  rode `hub.sh criar-admin`.

---

## 7. Configurações (`application.yml`)

| Chave (`hub.`) | Padrão | Para quê |
|---|---|---|
| `banco-usuarios` | `../dados/hub-usuarios.db` | usuários e senhas (BCrypt) |
| `banco-empresas` | `../dados/hub-empresas.db` | empresas e particularidades |
| `arquivo-logo` | `../dados/logo.png` | logo do escritório |
| `consulta-cnpj-url` | BrasilAPI, minhareceita.org | serviços de consulta de CNPJ, em ordem (vírgula); `desativada` desliga |
| `atualizacao-manual` | `auto` | botão "Atualizar agora"; `desativada` esconde |
| `cenario-cbs.aliquota` / `rotulo` | `10.5` / `Cenário CBS` | cenário de CBS de todo o hub (seletor do topo); em 2027 e 2028 o hub desconta 0,1 ponto (ADCT, art. 127: 10,4%); apagar `aliquota` tira o seletor |
| `cenario-cbs.nominal-oficial` | `8.8` | CBS de 2027 em diante com o seletor em "Oficial" (a base oficial não publica alíquota para esses anos) |
| `paralelismo` | 8 | chamadas simultâneas às calculadoras nos lotes |
| `retencao-resultados-minutos` | 240 | quanto tempo um resultado de lote fica disponível para download |
| `resultados-por-usuario` | 5 | resultados de lote guardados por usuário; o mais antigo sai antes da retenção |
| `lotes-simultaneos` | 2 | lotes processados ao mesmo tempo; os demais esperam na fila (a tela mostra "Na fila") |
| `limites.lotes` / `arquivos` / `calculos` / `consultas` | 60 / 300 / 1200 / 60 | por usuário: lotes, planilhas/PDFs e consultas de CNPJ (serviço externo) a cada 10 min, cálculos por minuto (429 ao passar) |
| `sessao-maxima-horas` | 12 | duração máxima da sessão mesmo em uso (por inatividade: 8 h) |
| `alertas-url` | `desativada` | endereço que recebe os alertas de segurança (ntfy, Discord ou Slack) |

**Ajustes deste servidor fora do repositório:** `/etc/hubfiscal/hub.yml` (criado pelo instalador, dono root, grupo
hubfiscal, 640). O hub lê esse arquivo por cima do `application.yml`, e o `atualizar-hub` não mexe nele. Exemplo:

```yaml
hub:
  alertas-url: https://ntfy.sh/hubfiscal-8f3k2q9x
  limites:
    calculos: 2000
```

Limites de envio: 5 GB por envio, 300 MB por arquivo, 1.000 arquivos e 15 GB descompactados (ZIP/RAR abertos). O
envio fica no disco temporário enquanto é lido: a VPS precisa de espaço livre para isso (deixe 20 GB ou mais livres).

Memória do hub: por padrão, **metade da RAM da VM** (24 GB → 11 GB; mínimo 2 GB). Envios de 5 GB com centenas de
milhares de NFC-e pedem 6 GB ou mais. Para fixar outro valor, grave uma linha no arquivo `/etc/hubfiscal/memoria-hub`
(ex.: `sudo mkdir -p /etc/hubfiscal && echo 12g | sudo tee /etc/hubfiscal/memoria-hub`) e rode `hub.sh atualizar-hub`; o arquivo fica fora do
repositório e vale nas próximas atualizações. As calculadoras usam o padrão do Java (até 1/4 da RAM cada). Se faltar
memória, o Java encerra e o systemd religa em 10 segundos, em vez de ficar travado.

Depois de alterar: `sudo bash /opt/hub-fiscal/scripts/linux/hub.sh reiniciar`.

---

## 8. Problemas enfrentados e solução

| Sintoma | Causa | Solução |
|---|---|---|
| `git clone` na VM pedia usuário/senha | repositório estava privado | repositório tornado **público** |
| Na VM faltava `scripts/linux` após o `git pull` | o commit do Linux ainda não estava no GitHub | `git push` feito do computador de desenvolvimento |
| "Não consigo colar o código na VM" (console do Hyper-V) | o console não aceita colar | usar **SSH** (`ssh hub@hubfiscal`) |
| VM com IP diferente a cada reinício (teste no Default Switch) | Default Switch dá IP novo | usar o nome (`hubfiscal.mshome.net` no teste; `hubfiscal` em produção) e reservar o IP no roteador |
| Tela "Hub ainda não configurado" | nenhum administrador criado | `hub.sh criar-admin` |
| `criar-admin`: "O hub recusou: Recarregue a página" | o script enviava o token CSRF mascarado do JSON; o hub compara com o cookie | **corrigido**: o script envia o valor do cookie `XSRF-TOKEN` |
| Situação da atualização "Falhou" sem motivo | `ultima-atualizacao.json` vazio (lido durante a gravação) | **corrigido**: gravação atômica (arquivo temporário + `mv`) e arquivo vazio = "sem verificação" |
| Hub não volta depois de reiniciar o servidor | dentro da VM os serviços estavam `enabled` e subiram sozinhos (journal); a VM é que não ligava / acesso cedo demais | `Set-VM -AutomaticStartAction Start`; aguardar 1–2 min após o boot |
| Botão "Atualizar agora" parado em "solicitada" | o gatilho (`.path`) não tinha sido instalado: o `atualizar-hub` executava a versão **anterior** do script após o `git pull` | rodar `atualizar-hub` de novo; **corrigido**: o comando se reexecuta com o script novo após o pull |
| Consulta de CNPJ: "HTTP 503 / Bad Gateway" | a BrasilAPI responde 503 sempre para alguns CNPJs (ex.: 05.015.854/0001-65) | **corrigido**: serviço reserva **minhareceita.org** (fonte da BrasilAPI) |
| CBS do Cenário TCU "muito alta" na auditoria | não era erro: 11,3% ÷ 0,9% = 12,56× (R$ 75.710 → R$ 950.618, base ≈ R$ 8,4 mi) | conferência documentada; a CBS do regime pleno substitui PIS/COFINS |
| Aviso "Firewall (ufw) inativo" | informativo | ver 2.5 |
| "Ambiente: offline" nas calculadoras | modo oficial da Receita para instalação local | nada a fazer |

---

## 9. Bugs corrigidos (registro)

| Onde | Bug | Correção | Teste que cobre |
|---|---|---|---|
| `scripts/linux/hub.sh` (criar-admin) | token CSRF errado (403) | envia o cookie `XSRF-TOKEN` | uso manual na VM |
| login (`UsuarioService`) | errar a senha de alguém de propósito travava a conta da pessoa em todos os computadores | bloqueio por usuário + computador; conta só com 30 erros de vários computadores | `ProtecaoAcessoTest` |
| importação de XML (lotes) | notas canceladas por evento (arquivo `procEventoNFe` separado, como a SEFAZ entrega) contavam como venda e eram auditadas (confirmado num movimento real) | eventos de cancelamento homologados (110111/110112, cStat 135/136/155) marcam a nota como cancelada | `ImportacaoTest`, `lote.py` |
| importação de XML (lotes) | a mesma NF-e enviada duas vezes (solta e dentro do ZIP) contava em dobro | notas com a mesma chave contam uma vez, com aviso | `ImportacaoTest`, `lote.py` |
| fila de lotes (memória) | dois SPEDs grandes ao mesmo tempo esgotavam a memória: o hub caía (OutOfMemoryError) e todos perdiam sessão e lotes | um lote grande por vez (os pequenos continuam passando); SPED enviado lido em fluxo (pico de heap 1,45 GB → 0,91 GB com 251 MB) | `MemoriaTest`, `estresse.py` fase 3 |
| catálogo (memória) | tabela de classificações guardada por data, sem limite (~0,5 MB por data, até a Receita publicar base nova) | caches com tamanho máximo (`CacheLimitado`): 365 datas = +10 MB | `MemoriaTest`, `estresse.py` fase 1 |
| leitor de SPED | valor com ponto decimal ("100.50", fora do leiaute) lido cem vezes maior, sem aviso; arquivo cortado (sem 9999) aceito sem aviso | valor desconsiderado com aviso; aviso de arquivo incompleto | `ImportacaoTest` |
| ZIP | ZIP corrompido no meio: o que vinha depois sumia sem aviso | aviso de ZIP incompleto, com quantos arquivos foram lidos | `ImportacaoTest` |
| Validar XML no leiaute | modo "grupo" exigia um envelope não documentado (o exemplo da tela nunca era aceito); NFe recortado ou nota sem protocolo recusados com mensagem técnica | o hub monta o envelope exigido (`EnvelopeXml`) e explica o ajuste | `EnvelopeXmlTest` |
| `hub.sh criar-admin` | criava o administrador mas terminava com erro (`cookies: unbound variable`, código 1) | trap desfeito ao sair da função | instalação na VPS |
| `/error` e proxy | `/error` direto respondia 500 (status 999); erros da calculadora citavam classes Java | erro próprio sem detalhes; mensagem sem nomes de classe | `seg_vivo.sh` |
| CI (Trivy) | a varredura em modo `fs` não abria o jar (0 bibliotecas: "0 vulnerabilidades" falso) | modo `rootfs`, confere que leu as bibliotecas e barra HIGH/CRITICAL com correção | CI |
| Comparador / Empresas / pergunta "Adicionar empresas?" | resposta lenta chegando depois de trocar de tela: erro de JavaScript ou janela por cima da tela nova | só atualiza/abre se a tela ainda estiver aberta | `testes/navegador/telas.py` |
| proxy das calculadoras | erros repassavam campos internos (`instance`, `type`) | removidos nas respostas de erro | validação na VPS |
| `hub.sh` / `SistemaController` | JSON de atualização vazio → "Falhou" | gravação atômica; vazio = null | suíte Funcional |
| `hub.sh atualizar-hub` | passos novos só rodavam na 2ª execução | `exec` do script novo após o pull | uso na VM |
| `SpedParser` | SPED de 244 MB estourava a memória (1,2 GB de heap) | leitura linha a linha, UTF-8 validado sem alocar, itens sem mapas vazios | medição: erro → 6,4 s |
| `SpedParser` | SPED em UTF-8 com BOM perdia o registro 0000 | remove o BOM | "SPED com BOM" |
| `AuditoriaService` | data de emissão inválida derrubava o lote inteiro (500) | item "Não auditado" com motivo | "XML malformado (data-invalida)" |
| `AuditoriaService` | `nItem` inválido/repetido derrubava o lote | idem + proteção final | "XML malformado (nitem-texto)" |
| `AuditoriaService` | município com menos de 7 dígitos derrubava o lote | `infra/Ufs` valida o código | "XML malformado (municipio-curto)" |
| `XmlFiscalParser` | leitor de XML recriado a cada arquivo | leitor por thread reaproveitado | 20 mil XMLs: 5,6 s → 2,1 s |
| `ConsultaCnpjService` | 503 da BrasilAPI sem alternativa | serviço reserva | "principal com 503 → reserva" |
| Auditor | recalculava só com 0,9% mesmo com o cenário TCU | CBS oficial e do cenário lado a lado | "auditor: R$ 1.000 → 9,00 e 113,00" |
| CSS (Tabela cClassTrib e outras) | texto ao lado do campo colado na base | centralizado na altura do campo | auditoria de telas |
| CSS do topo | pílula de datas estourava a largura em 1366 px | rótulos curtos até 1520 px | auditoria de telas |
| Logo no cabeçalho | imagem saía do tamanho | altura fixa | auditoria de telas |
| `cenario-cbs.js` | listeners acumulavam a cada tela | remove ao sair | auditoria de telas |
| Projeção (importação) | ZIP de 3,9 MB com SPEDs de 290 MB esgotava a memória e derrubava o hub (os SPEDs e PDFs dos ZIPs ficavam inteiros na memória) | ZIP lido em fluxo; cada arquivo dele vai para um temporário em disco, apagado no fim | `ImportacaoProjecaoTest`, auditoria de 30/11 |
| Projeção (importação) | o mesmo SPED duas vezes, ou original + retificadora, somava as vendas em dobro sem aviso | mesma escrituração (tipo, CNPJ e período) conta uma vez; a retificadora substitui a original | `ImportacaoProjecaoTest` |
| Projeção (importação) | com SPEDs da matriz e da filial no mesmo mês, o ICMS de uma sobrescrevia o da outra | apurações somadas por estabelecimento | `ImportacaoProjecaoTest` |
| Projeção (balancete em PDF) | PDF de 4 MB que descompactava em 1,5 GB de texto prendia uma vaga da fila por 2 minutos | até 300 páginas e 100 mil caracteres por página | `BalancetePdfLimiteTest` |
| SPED (registro 0000) | CNPJ alfanumérico (julho de 2026 em diante) não reconhecido | aceita letras nas 12 primeiras posições | `ImportacaoProjecaoTest` |
| Mensagens de erro | banco oficial ausente e arquivos ilegíveis mostravam caminhos do servidor ao usuário | caminho só no log | auditoria de 30/11 |
| Projeção (cálculo) | UF não validada (a calculadora recusava os itens) | sigla de uma das 27 UFs e coerente com o município | auditoria de 30/11 |
| Seletor CBS no celular | texto cortado ("Oficial (calculador…") | texto curto até 900 px ("Oficial", "TCU 11,3%") | auditoria de telas |
| Cenário TCU 2027/2028 | CBS de 11,3% em 2027 e 2028, sem a redução de 0,1 ponto do ADCT, art. 127 | 11,2% nesses anos (decisão do escritório, 30/11) em todas as telas e na projeção | `ProjecaoRegrasTest`, telas |
| Alíquota do cenário de CBS (10/12) | 11,3% ("Cenário TCU"); 11,2% em 2027 e 2028 | 10,5% ("Cenário CBS"); 10,4% em 2027 e 2028; só `hub.cenario-cbs` mudou, a calculadora oficial não | suítes Funcional e Simulador, `ProjecaoRegrasTest`, `precisao.py` |
| Pedágio no cenário de CBS (10/12) | parte do trecho tirada da alíquota efetiva de 4 casas e cada trecho arredondado sozinho: até 2 centavos de diferença | mesma regra da calculadora oficial: km do trecho ÷ km total e centavos pelo maior resto (trechos somam base × alíquota) | `PedagioCenarioTest`; 98 trechos conferidos com a oficial |
| NFS-e na projeção (10/12) | NFS-e municipal (ABRASF) não lida; NFS-e nacional cancelada por evento no mesmo arquivo contada; ISS dentro da base; serviço sem PIS/Cofins na carga atual (cumulativo pelas notas) | lê ABRASF v1/v2 (várias notas por arquivo, cancelada/substituída fora); eventos 101101, 105102, 105104 e 305101 cancelam; base = serviço − desconto − ISS (até 2032); no cumulativo, 0,65% e 3% do serviço | `NfseProjecaoTest`; lote real de 67 NFS-e conferido nota a nota |
| Limites de envio (11/12) | envio acima de 600 MB (NFC-e de várias lojas) cortava a conexão e a tela parava em "Enviando arquivos..."; SPED só com saídas sem C170 dava "0 itens" sem explicação | 2 GB por envio e 6 GB descompactados (300 MB por arquivo); a tela confere antes de enviar; a classificação avisa as saídas do SPED sem itens e sem XML | `FiltroSaidasTest`; com `MEMORIA_HUB` de 2 GB, um envio grande pode faltar memória: acompanhar e, se preciso, subir a variável |
| Projeção com NFC-e e várias empresas (11/12) | envio de 5 empresas recusado; ~220 mil NFC-e passavam de 200 mil arquivos; cada XML do ZIP virava um temporário em disco (mais de 10 min); ~5 KB de memória por nota; lista de arquivos com uma linha por nota na tela | escolha da empresa na tela sem reenviar (`importarEmpresas`); 500 mil arquivos na projeção; arquivo de até 1 MB do ZIP/RAR lido da memória; nota compactada (`DocumentoFiscal.compactar`, ~1,9 KB); tela com até 1.000 linhas, o que pede atenção primeiro | carga de 221 mil NFC-e com 2 GB: 41 s, 611 MB de memória, nenhum temporário restante; `ImportacaoProjecaoTest`, `DocumentoFiscalTest`, `InfraTest` |

Rodadas anteriores (24–25/11): auditoria de segurança (CSP, proxy com caminho canônico, calculadoras só em
127.0.0.1, sessão/CSRF), rótulos em linguagem de contador, acessibilidade (rótulos ligados aos campos).

---

## 10. Funcionalidades (resumo por versão)

| Data | Commit | Principais mudanças |
|---|---|---|
| 24/11 | `9d4369a` … `7d2f13a` | hub sobre as calculadoras; login, perfis e permissões por ferramenta; novo visual |
| 25/11 | `f42a2a2` | auditoria, 5S, testes automatizados, cenário de CBS 11,3%, telas em linguagem de contador |
| 25/11 | `54e4b27`, `f3c7202`, `55820a8` | documentação PDF; instalação e operação no Ubuntu (systemd, timer 03:00) |
| 26/11 | `0e7ddb7`, `556b654` | correções do Linux (criar-admin, arquivo de atualização) |
| 26/11 | `75d6ccc` | nome, logo cadastrável, acessibilidade |
| 26/11 | `e2764d2` | cadastro de empresas, empresa nos simuladores, relatórios PDF/Excel, datas da base no topo |
| 26/11 | `a98c9a3` | importação XML/SPED no simulador, consulta de CNPJ, auditor 0,9% × 11,3%, "Atualizar agora", QA e desempenho |
| 26/11 | `39b9130` | `atualizar-hub` com o script novo |
| 26/11 | `163e6fe` | importação pergunta antes de cadastrar empresas, seleção múltipla com exclusão, CNPJ com serviço reserva |
| 26/11 | `857bdab` | vendas por NCM na classificação e na auditoria (tela e Excel); este manual |
| 29/11 | `ab653c3` … `45787ff` | 1ª auditoria completa: notas canceladas e repetidas, fila de lotes grandes, segurança, 5S |
| 30/11 | `e495b85` … `db8e23d` | projeção do IBS/CBS e estudo comparativo em PDF; ICMS completo do SPED; envio de até 1000 arquivos; seletor CBS como fonte única |
| 01/12 | `93dbd5a` … | 2ª auditoria: correções da projeção (memória, escrituração repetida, ICMS de filiais, PDF), CBS de 2027/2028 com a redução do ADCT |
| 02/12 | `14ad0ea` … | Excel em linguagem de contador; classificação só das saídas da empresa escolhida; **atividade da empresa (CNAE) na classificação** |
| 16/12 | `39e947f` | **Precificação – ICMS (Pará)** (grupo novo "Planejamento tributário") e **Simulador da reforma no Simples** (por dentro × híbrido) |
| 18/12 | `1e3298d` | Precificação: **leitura do extrato do PGDAS-D em PDF** (RBT12 do mês seguinte e conferência do DAS declarado) |
| 18/12 | – | Estudo (projeção): **arquivos de outra empresa não entram mais no estudo** – empresas também reconhecidas pelas notas (escolha da empresa) e PDF contábil pelo CNPJ do cabeçalho; DANFE/DACTE em PDF no ZIP é ignorado (a nota entra pelo XML), sem o aviso "nenhuma conta reconhecida"; na tabela de estabelecimentos, o tipo de cada escrituração (EFD Contribuições, EFD ICMS/IPI...) e a marca "só transmite a escrituração" no estabelecimento sem movimento; período da base na capa do PDF corrigido quando o histórico cruza a virada do ano (saía "janeiro de 2026 a dezembro de 2025") |
| 19/12 | – | Desempenho: XMLs do estudo lidos em paralelo (2× mais rápido em 8 núcleos), cálculo reaproveita as respostas da calculadora, nova tentativa e "fora do ar" rápido quando a calculadora cai, tempos de cada etapa no log, SQLite espera a trava (sem "database is locked") e temporários de leituras interrompidas apagados ao iniciar |

Destaques de uso:

- **Cadastros → Empresas:** particularidades usadas nos simuladores; consulta de CNPJ (situação, CNAEs, endereço,
  Simples/MEI, QSA); seleção múltipla e "Excluir selecionadas". Ao importar SPED/XML, o hub **pergunta** quais
  empresas novas adicionar (cada uma com a consulta do CNPJ).
- **Simuladores:** seletor "Empresa da simulação"; relatório PDF e Excel; o Simulador Regime Regular importa XML/SPED
  (cClassTrib ausente vira sugestão marcada em amarelo).
- **Lotes (classificação e auditoria):** planilha Excel; quadro e aba **Vendas por NCM** (seção 11); auditor com CBS a
  0,9% e no cenário de CBS lado a lado.
- **Situação do sistema:** datas da base, botão "Atualizar agora".
- **Planejamento tributário → Precificação – ICMS (Pará) (16/12):** custo com créditos, ICMS-ST com MVA ajustada,
  antecipação na entrada (Simples), preço pelo lucro desejado ou por índice, DRE, sensibilidade ao desconto, os 4
  cenários do DAS (Anexo I) e o comparativo 2026 × 2027. Regras do Pará: interna de 19%; compra a 7% (Sul/Sudeste
  exceto ES), 12% (demais) ou 4% (importados); venda interestadual a 12% com DIFAL ao destino. Origem: planilha da
  G2Tax, sem o layout e sem o diferimento do Paraná. Contas na própria tela (`Hub.motorPrecificacao`).
  "Carregar extrato do PGDAS-D" (18/12) lê o PDF no servidor e preenche a RBT12 do mês seguinte ao da apuração
  (11 meses do histórico + receita do PA, com a prova) e confere o DAS declarado de cada atividade de revenda.
  Nome e CNPJ do extrato não são guardados nem mostrados; o hub avisa se o extrato for de outra empresa.
- **Simples Nacional → Simulador da reforma no Simples (16/12):** por dentro do DAS × híbrido, ponto de virada,
  desconto de equivalência, capital de giro com split payment (gráfico de 90 dias) e negociação. Origem: simulador da
  BSSP, sem o layout. A CBS vem do seletor do topo; as parcelas de CBS/IBS do DAS vêm do cadastro (só em 2027–2028).
- **Classificação × atividade da empresa (02/12):** nos anexos que descrevem um produto específico (IV e XII
  dispositivos médicos, V e XIII acessibilidade, VI nutrição enteral, IX insumos agropecuários, X produções culturais)
  o NCM não basta: a LC 214/2025 dá o benefício ao produto "relacionado no Anexo" (ex.: Anexo IV, item 7, "conector
  completo com tampa", NCM 3917.40.90 – o mesmo de sifões e conexões de PVC). A calculadora oficial só confere o NCM
  ("Aceita – NCM compatível"). O hub usa o **CNAE principal** do cadastro (consulta de CNPJ) para escolher a sugestão:
  farmácia/saúde → dispositivos médicos e acessibilidade; agro → insumos agropecuários; demais (ou sem CNAE) →
  tributação integral, com o benefício como alternativa e o item em "Revisar". Tabela de CNAEs em
  `classificacao/PerfilAtividade.java`. Para o hub usar o CNAE, cadastre a empresa com a consulta de CNPJ.

## 11. Vendas por NCM – o que entra

- **Venda:** item de saída com CFOP de venda ou prestação (5/6/7 com final 101–125, 251–258, 301–307, 351–360,
  401–405, 651–656, 667, 932, 933); NFS-e; cupom fiscal (C425); serviço prestado no SPED (A170 com IND_OPER = 1).
- **Fica de fora (com o valor informado na tela):** entradas, remessas, transferências, devoluções, bonificações,
  amostras, venda de ativo (551), 929 (nota também lançada no ECF) e notas canceladas/denegadas.
- Agrupado por **empresa** (emitente do XML / contribuinte do SPED) e NCM (NBS nos serviços): em XMLs de compra o
  emitente é o fornecedor – use o filtro de empresa.
- Nota presente no SPED e no XML, ou enviada mais de uma vez (mesma chave), conta **uma vez**. Valor vendido =
  produtos − descontos.
- **Notas canceladas:** a SEFAZ entrega o cancelamento num XML separado (evento `procEventoNFe`, tipo 110111/110112);
  a nota continua com cStat 100. Envie os eventos junto com as notas: as canceladas ficam fora das vendas e não são
  auditadas (a tela avisa quantas). Sem o evento, o hub não tem como saber que a nota foi cancelada.

---

## 12. Testes automatizados (computador de desenvolvimento)

**Testes unitários (JUnit, 50):** `cd hub-fiscal` e `mvnw test`. Leitores de SPED e XML (inclusive XML malicioso,
notas canceladas e repetidas, arquivos incompletos), regras de CFOP, agrupamento dos itens, fila de lotes e memória,
caches, envelope da validação de XML, proteções de acesso e o hub inteiro subindo (`ContextoTest`). Não precisam das
calculadoras no ar e rodam no GitHub Actions a cada push nas duas branches. O build falha com qualquer aviso do
compilador (`-Xlint:all -Werror`).

**Baterias da auditoria (Linux):** `scripts/linux/testes/auditoria/` – lote de XML/SPED (válidos, corrompidos, zip
bombs, notas reais), precisão contra a calculadora oficial, estresse e memória, e evidências de segurança, numa
instalação de teste isolada. Instruções e resultados de referência no README da pasta.

**No servidor Linux:** `bash /opt/hub-fiscal/scripts/linux/hub.sh testar` (classificação de cClassTrib contra a
calculadora oficial que está no ar, numa cópia isolada do hub).

**Telas no navegador:** `testes/navegador/telas.py` (Playwright com o Chrome instalado) contra uma cópia de teste
do hub com banco de usuários vazio. Percorre todas as telas (sem erro de JavaScript, bloqueio de CSP ou 5xx),
os fluxos principais, o celular e o **teste de XSS**: `testes/navegador/nfe-xss.xml` traz HTML/JavaScript em
todos os campos mostrados, e nada pode executar. Instruções no início do arquivo.

**GitHub:** o CI (`.github/workflows/ci.yml`) compila, roda os testes e varre as bibliotecas do jar com o Trivy
(vulnerabilidades HIGH/CRITICAL no log). O Dependabot (`.github/dependabot.yml`) abre pull requests semanais com
versões novas das bibliotecas e das ações. Para receber os alertas de segurança: GitHub → Settings → Code security
→ ativar *Dependabot alerts* e *Dependabot security updates*.

`testar-hub.bat` sobe uma cópia isolada do hub (porta 8091, bancos temporários, API de CNPJ simulada) e roda 225 testes:

| Suíte | Testes | O que confere |
|---|---|---|
| Referência | 36 | respostas comparadas com `testes\referencia` (lotes JSON e Excel, consultas, proxy) |
| Funcional | 59 | arquivos inválidos, limites, botão "Atualizar agora", regressões do QA |
| Empresas | 44 | empresas encontradas na importação, cadastro, edição, exclusão, permissões, PDF |
| Simulador | 36 | importação no simulador, consulta de CNPJ (principal/reserva/erros), auditor 0,9% × 10,5%, vendas por NCM |
| Segurança | 50 | permissões, CSRF, sessões, cabeçalhos, logo, força bruta (roda por último) |

Mudança intencional nas respostas: conferir as diferenças e aprovar com
`powershell -ExecutionPolicy Bypass -File testes\executar-testes.ps1 -GravarReferencia`.
