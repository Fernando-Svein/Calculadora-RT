# Hub Fiscal (Ubuntu Server)

Aplicação web interna do departamento fiscal, construída sobre as **calculadoras oficiais da Receita Federal/Serpro** (CBS, IBS e Imposto Seletivo – LC 214/2025). Atende clientes do **Regime Regular** e do **Simples Nacional**.

> Esta é a branch **`ubuntu-server`**: a versão para rodar num servidor Ubuntu. Os scripts e testes do Windows ficam na branch `main`.
> O código do hub e das telas é o mesmo nas duas; mudanças feitas na `main` são trazidas para cá com `git merge main`.

## Instalação (Ubuntu Server 24.04 LTS)

Requisitos da VM: 4 vCPU, 6 a 8 GB de RAM, 40 GB de disco e acesso à internet (`github.com` e `repo.maven.apache.org`).

```bash
sudo git clone -b ubuntu-server https://github.com/Fernando-Svein/Calculadora-RT.git /opt/hub-fiscal
sudo bash /opt/hub-fiscal/scripts/linux/instalar.sh          # 10 a 20 minutos
sudo bash /opt/hub-fiscal/scripts/linux/hub.sh criar-admin     # cria o administrador do hub
```

O instalador:

- instala `git`, `curl` e `jq` e baixa o Java 25 (Eclipse Temurin) para `tools/`;
- cria o usuário de sistema `hubfiscal` (sem login), dono dos arquivos e dos processos;
- baixa as calculadoras oficiais do GitHub da Receita, gera o banco oficial (Flyway) e compila os três serviços;
- registra três serviços no systemd, que sobem com a VM e voltam sozinhos se caírem:
  `hubfiscal-calc-rg` (127.0.0.1:8080), `hubfiscal-calc-sn` (127.0.0.1:8082) e `hubfiscal` (porta 8090);
- agenda `hubfiscal-atualizacao.timer`: todo dia às 03:00 verifica se a Receita publicou versão nova das calculadoras;
- se o firewall `ufw` estiver ativo, libera a porta 8090 só para redes internas.

Acesse `http://<ip-do-servidor>:8090`. As calculadoras atendem só a própria VM; da rede, só o hub, que exige login.
Ajuste o fuso para as datas e o horário da atualização: `sudo timedatectl set-timezone America/Sao_Paulo`.

## Operação

Todos os comandos: `sudo bash /opt/hub-fiscal/scripts/linux/hub.sh <comando>`

| Comando | O que faz |
|---|---|
| `status` | Situação dos três serviços, versão da base oficial e próxima verificação de atualização |
| `iniciar` / `parar` / `reiniciar` | Liga, desliga ou reinicia os três serviços |
| `logs [hub\|regime-geral\|simples-nacional]` | Acompanha o log (Ctrl+C para sair) |
| `criar-admin` | Cria o administrador inicial (só enquanto não há usuários) |
| `verificar` | Atualiza as calculadoras só se houver versão nova; se falhar, volta à anterior (é o que roda às 03:00) |
| `atualizar` | Força a atualização das calculadoras: git pull, banco novo, compilação e reinício |
| `atualizar-hub` | Baixa a versão nova do Hub Fiscal desta branch, recompila e reinicia só o hub |
| `testar` | Testa a classificação de cClassTrib numa cópia isolada do hub (porta 8091), conferindo na calculadora oficial. Não precisa de sudo |
| `backup` | Copia `dados/` para `backups/` na hora (o automático roda todo dia às 02:30 e guarda as 14 últimas cópias) |
| `backup-chave` | Cria a chave de criptografia dos backups (`/etc/hubfiscal/backup.senha`); guarde uma cópia fora da VM |
| `backup-testar` | Restaura o último backup numa pasta temporária e confere bancos e usuários |
| `firewall` | Mostra as portas abertas e, com confirmação, liga o firewall (ufw) só com SSH, web e hub |

O resultado de cada verificação aparece em **Sistema → Situação do sistema** e em `logs/atualizacao.log`.

**Backup:** a pasta `/opt/hub-fiscal/dados/` (usuários, senhas, empresas e logo) é copiada todo dia às 02:30 para
`/opt/hub-fiscal/backups/`; leve essa pasta para fora da VM de vez em quando. O resto se recria a partir dos repositórios.
Os logs giram todo dia (30 dias, compactados) e o hub roda com até 2 GB de memória; lotes grandes esperam numa fila
(2 por vez), e a tela mostra o andamento.
Se perder o acesso de todos os administradores: `hub.sh parar`, renomeie esse arquivo, `hub.sh iniciar` e rode `hub.sh criar-admin`.

## Acesso (login e senha)

Depois do `criar-admin`, o administrador cadastra a equipe em **Sistema → Usuários**:

- cada usuário novo recebe uma **senha provisória**, mostrada uma única vez, que ele troca no primeiro acesso;
- perfis: **Usuário** (usa as ferramentas liberadas para ele) e **Administrador** (todas as ferramentas e gestão de usuários);
- **Desativar** bloqueia o acesso na hora; **Redefinir senha** gera nova provisória;
- senhas com no mínimo 8 caracteres, letras e números (BCrypt); 5 erros seguidos bloqueiam o usuário **naquele computador**
  por 15 minutos (errar a senha de alguém de propósito não trava a conta da pessoa); 30 erros do mesmo usuário vindos de
  vários computadores bloqueiam a conta; 20 erros do mesmo computador bloqueiam esse computador; reativar o usuário ou
  redefinir a senha desbloqueia;
- a sessão expira após 8 horas sem uso e, mesmo em uso contínuo, após 12 horas (`hub.sessao-maxima-horas`);
- limites por usuário (`hub.limites`) para lotes, planilhas/PDFs, cálculos e consultas de CNPJ: ao passar, o hub responde "tente novamente em…";
- alertas de segurança (bloqueios, limite de uso, erro interno, backup com problema) vão para o log com `[ALERTA]` e, se
  configurado `hub.alertas-url` em `/etc/hubfiscal/hub.yml` (ntfy, Discord ou Slack), também para o celular;
- `/saude` responde `{"status":"ok"}` sem login, para monitores de disponibilidade;
- no servidor: `hub.sh backup-chave` (backups criptografados), `BACKUP_DESTINO` em `/etc/hubfiscal/backup.conf` (cópia
  fora da VM), `hub.sh backup-testar` (restauração conferida), fail2ban nos logins e `hub.sh firewall` (opcional).
  Detalhes em `docs/MANUAL-OPERACAO.md` (seções 2.5, 6 e 7).

## Logo do escritório

O administrador cadastra a logo em **Sistema → Logo do escritório** (PNG ou JPEG, até 2 MB; de preferência PNG com fundo
transparente). Ela aparece para todos no cabeçalho do menu, na tela de login e no ícone da aba do navegador; sem logo, fica o
ícone padrão "HF". No modo escuro a logo ganha uma placa branca para continuar legível.

Por segurança o hub não guarda o arquivo enviado: confere o formato pelos bytes (SVG é recusado, pois pode conter scripts),
abre a imagem e regrava como um PNG novo, reduzido para no máximo 640 × 320 px. O arquivo fica em
`/opt/hub-fiscal/dados/logo.png` (configurável em `hub.arquivo-logo`) – inclua no backup junto com os usuários.

> **Manual de instalação, operação e atualização (VM, comandos, problemas resolvidos):** [docs/MANUAL-OPERACAO.md](docs/MANUAL-OPERACAO.md)

## Empresas, simuladores e relatórios

- **Cadastros → Empresas**: empresas atendidas e suas particularidades (regime, Lucro Real/Presumido, município, alíquotas
  do DAS por anexo, fator r, sublimite, atividade, documento e cClassTrib usuais). Ao importar um SPED ou XML num
  processamento em lote ou no simulador, o hub pergunta se as empresas dos arquivos (contribuinte do SPED ou emitente do XML) que ainda não estão no cadastro devem ser adicionadas; cada uma escolhida entra com a consulta completa do CNPJ (ou, se a consulta falhar, com
  CNPJ e razão social, marcada como "A conferir"; o mesmo CNPJ nunca é cadastrado duas vezes. Incluir e editar exige a
  ferramenta "Empresas". Ficam em `/opt/hub-fiscal/dados/hub-empresas.db` (`hub.banco-empresas`) – inclua no backup.
- **Empresa da simulação**: todos os simuladores (Regime Regular, Simples, Comparador, Pedágio e Bases) têm o seletor no
  topo; a empresa escolhida preenche os campos (borda violeta) e aparece no resultado. Fica lembrada no navegador.
- **Relatórios**: depois de calcular, "Relatório PDF" e "Relatório Excel" (empresa, resumo, tabela e observações). Os
  lotes continuam com a planilha própria.
- **Importar XML/SPED no simulador**: o Simulador Regime Regular lê um ou mais XMLs (ou um SPED) e preenche data, local e
  itens (NCM/NBS, CST, cClassTrib, quantidade e base). Item sem cClassTrib recebe a classificação sugerida pelo NCM/NBS,
  marcada em amarelo como "sugerido – não veio do documento".
- **Consultar CNPJ**: no cadastro da empresa, busca na base pública (BrasilAPI, `hub.consulta-cnpj-url`) razão social,
  fantasia, situação cadastral, CNAEs, endereço, Simples/MEI, regime declarado e quadro societário. Falhas (CNPJ inexistente,
  limite de consultas, serviço fora) aparecem com mensagem e o cadastro manual continua. A VM precisa de acesso à internet.
- **Vendas por NCM**: na classificação de cadastro e na auditoria de XML, quadro abaixo do resultado (e aba na planilha) com o
  valor vendido por empresa e NCM, o total geral e o que ficou de fora (entradas, remessas, devoluções...).
- **Classificação conferida na calculadora oficial**: no lote de classificação, o cClassTrib das notas e o sugerido de cada
  item são enviados à calculadora do Regime Geral (NCM/NBS + CST + cClassTrib + modelo, base de teste 100,00). A planilha
  mostra "Aceita" ou "Rejeitada" com o código do erro oficial; rejeição do cClassTrib das notas deixa o item Divergente, e
  da sugestão, Revisar. A coluna "O que revisar" diz o que corrigir ou decidir em cada item.
- **Planilha para o ERP** (botão próprio no resultado da classificação, separado da planilha principal): uma linha por
  produto × CFOP × classificação usada nas saídas, com a situação de cada uma — Pronto (aceito pela calculadora oficial,
  traz o CST e o cClassTrib a parametrizar), Corrigir, Decidir ou Conferir operação (CFOP de remessa, transferência ou
  bonificação com outra classificação). Só as linhas Pronto devem ir para o ERP sem análise.
- **Auditor com cenário de CBS**: a CBS de cada item aparece calculada com a alíquota oficial (0,9% em 2026) e com a do cenário
  (10,5%), lado a lado, na tela e no Excel; o status OK/Divergente segue a alíquota oficial.
- **Base das calculadoras**: o topo mostra a data da última atualização da base e a da próxima verificação diária (timer
  das 03:00). O horário é registrado pelo `instalar.sh` e pelo `hub.sh atualizar-hub`/`verificar`; sem ele, aparece "não agendada".
- **Atualizar agora** (Sistema → Situação do sistema, só administradores): o hub grava um pedido e a unidade
  `hubfiscal-atualizacao.path` do systemd roda a mesma verificação das 03:00. O hub continua sem privilégios. O gatilho é
  instalado pelo `instalar.sh` e pelo `hub.sh atualizar-hub`.

## O que o hub oferece

**Consultas e tabelas:** classificar NCM/NBS (cClassTrib, anexos da LC 214/2025, Imposto Seletivo, fundamentação), tabela cClassTrib/CST,
alíquotas de referência, atividades do Simples, ferramentas da NFS-e, códigos de erro e demais dados abertos.

**Calculadoras:** simulador Regime Regular (vários itens, base pelos componentes da NF-e, IS, compra governamental, XML do grupo IBS/CBS),
bases de cálculo, pedágio, simulador Simples Nacional e comparador Simples × regime regular.

**Cenário de CBS (seletor "CBS" no topo):** simulações com 10,5% (Cenário CBS) sem alterar o cálculo oficial. Em 2026 o hub recalcula só a CBS
da resposta oficial; a partir de 2027 a alíquota vai como nominal para a calculadora, com a redução de 0,1 ponto em 2027 e 2028
(ADCT, art. 127): 10,4% de CBS + 0,1% de IBS nesses anos. O seletor é a única fonte da alíquota de CBS em todas as telas.
XML gerado e auditoria seguem a alíquota oficial. Configuração em `hub.cenario-cbs` no `application.yml`.

**Processamento em lote (com Excel):** classificar cadastro a partir de SPED/XML e auditar o IBS/CBS destacado nos XMLs.
- Nos lotes, a mesma nota enviada mais de uma vez conta uma vez só, e notas com evento de cancelamento (XML `procEventoNFe`
  enviado junto) ficam fora das vendas e da auditoria.
- Validar XML no leiaute: nota inteira, grupo `NFe` ou só os grupos `IBSCBS` (o hub monta o formato que o validador
  oficial exige), contra os XSD das notas técnicas.

## Estrutura

```
/opt/hub-fiscal/
├─ calculadora-rtc-regime-regular/    repositório oficial da Receita (não alterar) – 127.0.0.1:8080
├─ calculadora-rtc-simples-nacional/  repositório oficial da Receita (não alterar) – 127.0.0.1:8082
├─ hub-fiscal/                        aplicação do escritório (Spring Boot 4 + telas HTML/JS) – porta 8090
│  └─ src/main/resources/application.yml   URLs das calculadoras, caminhos, paralelismo, cenário de CBS
├─ scripts/linux/                     instalar.sh, hub.sh e comum.sh
├─ dados/                             hub-usuarios.db, hub-empresas.db e logo.png (fazer backup)
├─ logs/                              logs dos três serviços e das atualizações
├─ docs/                              documentação completa em PDF
└─ tools/                             Java 25 portátil
```

Fluxo: tela → hub (8090) → calculadora oficial. Os repositórios da Receita são usados **sem modificação**, para que as atualizações
sejam um simples `git pull`. O hub lê o banco oficial (SQLite) apenas em modo leitura.

## Limites conhecidos

- A partir de 2027 a base oficial não traz alíquotas de referência; os simuladores usam alíquotas informadas e marcam o resultado como simulado. O pedágio só calcula datas de 2026.
- As sugestões de classificação consideram NCM/NBS, documento e CFOP; requisitos externos exigem análise do responsável.
- O hub usa HTTP: use apenas na rede interna.

## Desenvolvimento

As mudanças no hub são feitas e testadas na branch `main` (que tem os testes automatizados) e trazidas para esta branch:

```bash
git checkout ubuntu-server
git merge main      # se a main mexeu num arquivo do Windows removido aqui: git rm <arquivo> e conclua o merge
git push
```

No servidor, aplique com `sudo bash /opt/hub-fiscal/scripts/linux/hub.sh atualizar-hub`.

Convenções de código: veja [CONVENCOES.md](CONVENCOES.md).
