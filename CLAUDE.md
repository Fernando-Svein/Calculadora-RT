# Contexto para o Claude Code

Lido automaticamente ao abrir o projeto, em qualquer computador. **O repositório é público**: não registrar aqui
nome, CNPJ ou dado de cliente.

## O projeto

- **Hub Fiscal**: web app interno do escritório, em `hub-fiscal/` (Spring Boot 4, telas HTML/JS sem build, porta 8090).
- Roda sobre as calculadoras oficiais da Receita, que são clonadas **sem modificação**:
  - `calculadora-rtc-regime-regular` (porta 8080);
  - `calculadora-rtc-simples-nacional` (porta 8082).
- **Nunca editar os repositórios da Receita.** Toda funcionalidade nova vai no `hub-fiscal`.
- Convenções de código e telas ficam em [CONVENCOES.md](CONVENCOES.md). Operação, VM e histórico de entregas ficam em
  [docs/MANUAL-OPERACAO.md](docs/MANUAL-OPERACAO.md).
- As telas usam linguagem de contador, nunca nomes crus da API. O dicionário fica em `static/js/rotulos.js`.
- Segurança:
  - a CSP é `script-src 'self'`, então nada de `<script>` inline nem `onclick=`;
  - as calculadoras só escutam em 127.0.0.1.

## Fluxo de trabalho

- O trabalho é feito na branch `v2`.
- "Commita e sobe" significa:
  1. commit na `v2` e push;
  2. fast-forward da `main`;
  3. `git merge main` na `ubuntu-server`;
  4. push das três.
- No merge para a `ubuntu-server`, os arquivos só de Windows (`testes/`, `.bat`, `hub.ps1`) dão conflito
  modificar/apagar. Resolver com `git rm -f`.
- **Só fazer commit e push quando o usuário autorizar explicitamente.** Antes, conferir `git status` e `git log`: o
  usuário às vezes commita pelo GitHub Desktop. Nunca reescrever o que já foi publicado.
- Para atualizar a VPS (Ubuntu, `/opt/hub-fiscal`): `sudo bash /opt/hub-fiscal/scripts/linux/hub.sh atualizar-hub`.
  A VPS busca a branch `ubuntu-server`.
- O CI (`.github/workflows/ci.yml`) às vezes falha ao baixar o Maven (`apache-maven-3.9.5-bin.zip`). É falha passageira:
  "Re-run" resolve.

## Testes

- JUnit: `mvnw package` em `hub-fiscal/` (JDK 25).
- Suíte do Windows: `testes\executar-testes.ps1`. Usa a porta 8091 e precisa das calculadoras no ar. Para regravar as
  referências, usar `-GravarReferencia`, só depois de conferir as diferenças.
- Os `.ps1` precisam ser UTF-8 **com BOM**. Os `.sh` usam LF.

## Decisões recentes

- **Classificação de cClassTrib**:
  - só entram as saídas da empresa escolhida;
  - nos anexos de descrição específica da LC 214/2025 (IV, V, VI, IX, X, XII, XIII), o benefício só vira sugestão se o
    CNAE principal da empresa combinar (`classificacao/PerfilAtividade`). Senão a sugestão é 000001 e o status é Revisar.
- **"Aceita – NCM compatível"**: a calculadora oficial confere só o NCM, não a descrição do produto.
- **Planilha do ERP**: as colunas seguem a ordem pedida pelo usuário (ver `ParametrizacaoExcel`).
- **ZIP**: os nomes em CP850 (ZIP feito pelo Windows) são aceitos (`ImportacaoService.abrirZip`).
- **RAR**: o hub usa um programa externo (`importacao/ExtratorRar`).
  - Ordem de busca: 7-Zip do Windows, depois `/usr/local/bin/7zz`, depois `bsdtar`.
  - O pacote `7zip` do Ubuntu **não tem RAR** (extrai os arquivos vazios). Por isso o `hub.sh` instala o 7-Zip oficial
    25.01 com SHA-256 fixo.

## Em andamento (parado em 03/12/2026)

**Projeção com matriz e filial.** Um cliente com a matriz numa UF e a filial em outra enviou os XMLs de saída dos dois
estabelecimentos (vários RARs). A tela da Projeção mostrou só o CNPJ da filial.

Diagnóstico pelo código (ainda não confirmado rodando):
- `ImportacaoProjecao.empresa()` agrupa pela raiz do CNPJ, então as notas da matriz e da filial entram todas.
- Mas `empresaCnpj` é o **primeiro** CNPJ encontrado, e o nome, a UF e o município vêm do primeiro documento
  (`preencherEmpresa`).
- A tela (`projecao.js`, cabeçalho "2. Revisão antes de calcular") mostra um CNPJ só.
- A projeção calcula tudo com **um único município/UF**, mesmo com estabelecimentos em UFs diferentes.

Próximos passos:
1. Confirmar com os arquivos do cliente, que ficam no PC do usuário e não estão no repositório. Pedir o caminho.
   Contar as notas por CNPJ emitente.
2. Mostrar os estabelecimentos na tela da projeção (CNPJ, UF e quantidade de notas).
3. Decidir **com o usuário** como tratar UF e município diferentes: cada estabelecimento calcula com o próprio município,
   ou todos com o da matriz.

**Também em aberto:**
- Etapa 2 da classificação: guardar a decisão do contador por empresa e produto, para o item voltar como Conferido nos
  lotes seguintes.
- Opcional: fazer o CI tentar baixar o Maven de novo antes de falhar.
