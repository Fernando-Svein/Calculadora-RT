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

- JUnit: `mvnw package` em `hub-fiscal/` (JDK 25). Usar sempre `clean package`: a extensão Java do VS Code grava classes
  (às vezes quebradas) em `target/classes`, e o build incremental as reaproveita, escondendo erro de compilação.
- Suíte do Windows: `testes\executar-testes.ps1`. Usa a porta 8091 e precisa das calculadoras no ar. Para regravar as
  referências, usar `-GravarReferencia`, só depois de conferir as diferenças.
- Os `.ps1` precisam ser UTF-8 **com BOM**. Os `.sh` usam LF.

## Decisões recentes

- **Classificação de cClassTrib**:
  - só entram as saídas da empresa escolhida;
  - nos anexos de descrição específica da LC 214/2025 (IV, V, VI, IX, X, XII, XIII), o benefício só vira sugestão se o
    CNAE principal da empresa combinar (`classificacao/PerfilAtividade`). Senão a sugestão é 000001 e o status é Revisar.
- **Cenário de CBS** (`hub.cenario-cbs` no `application.yml`, única fonte): 10,5%, rótulo "Cenário CBS" (antes 11,3%,
  "Cenário TCU"); em 2027 e 2028, 10,4%. O id interno do cenário na projeção continua "TCU".
- **Classificação na projeção** (`ProjecaoService.classificacao`):
  - ordem: a cClassTrib da própria nota; sem ela, a predominante nas demais notas do mesmo NCM (mesmo NCM, mesmo
    tratamento); sem nenhuma, a sugestão pelo NCM; senão 000001;
  - nas saídas, a sugestão nunca é alíquota zero nem benefício condicional, e os anexos de descrição específica seguem a
    mesma regra do CNAE da classificação (`PerfilAtividade`); empresa sem cadastro = sem CNAE = sem esses benefícios;
  - o estudo mostra as vendas por classificação aplicada e os "Benefícios a confirmar" (tela, PDF e Excel).
- **"Aceita – NCM compatível"**: a calculadora oficial confere só o NCM, não a descrição do produto.
- **Planilha do ERP**: as colunas seguem a ordem pedida pelo usuário (ver `ParametrizacaoExcel`).
- **ZIP**: os nomes em CP850 (ZIP feito pelo Windows) são aceitos (`ImportacaoService.abrirZip`).
- **RAR**: o hub usa um programa externo (`importacao/ExtratorRar`).
  - Ordem de busca: 7-Zip do Windows, depois `/usr/local/bin/7zz`, depois `bsdtar`.
  - O pacote `7zip` do Ubuntu **não tem RAR** (extrai os arquivos vazios). Por isso o `hub.sh` instala o 7-Zip oficial
    25.01 com SHA-256 fixo.
- **Projeção com matriz e filial** (`ImportacaoProjecao.escolherPrincipal`, `ProjecaoService.locais`):
  - todas as notas da raiz do CNPJ entram; a empresa mostrada é a matriz (0001), senão a de mais notas;
  - o resultado sai por estabelecimento (`ResultadoProjecao.PorEstabelecimento`) e consolidado, na tela, no PDF e no
    Excel;
  - a matriz usa o município escolhido na tela; as filiais usam o próprio município;
  - despesas do balancete e crédito do estoque entram só no consolidado;
  - envio com várias empresas (raízes de CNPJ das escriturações): `ImportacaoProjecao.importarEmpresas` lê tudo uma vez
    e separa por empresa; a tela lista e o escritório escolhe (`POST /hub/projecao/{envio}/empresa/{indice}`), sem
    reenviar. PDF sem CNPJ fica fora nesse caso;
  - as empresas do envio também saem das notas (`ImportacaoProjecao.outrasEmpresasDasNotas`): notas que não envolvem
    nenhuma empresa conhecida e têm uma raiz em 3 ou mais delas viram outra empresa da escolha (antes caíam como
    "entre terceiros" e o estudo seguia sem perguntar). Uma ou duas notas avulsas continuam "entre terceiros";
  - o PDF contábil vai para a empresa do CNPJ escrito no cabeçalho (`BalancetePdfParser.cnpjs`, duas primeiras
    páginas, só CNPJ válido); com o CNPJ de outra empresa fica fora, mesmo com uma empresa só no envio. DANFE, DACTE, DANFSe e DAMDFE em PDF
    (`BalancetePdfParser.documentoAuxiliar`) saem antes, sem aviso por arquivo: a nota entra pelo XML; sem o XML, a lista
    de arquivos avisa.
  - estabelecimento só no cabeçalho de uma escrituração, sem nota nem lançamento (`Estabelecimento.semMovimento`; ex.: a
    matriz que transmite a EFD Contribuições de quem opera pela filial), aparece marcado e não soma nada; a tabela mostra
    o tipo de cada escrituração (`tiposEscrituracao`).
- **PIS/Cofins sem a EFD Contribuições** (`DadosProjecao.PisCofinsNotas`):
  - o regime sai da alíquota das notas (pPIS 0,65 = cumulativo; 1,65 = não cumulativo);
  - no cumulativo, a carga atual é o destacado nas vendas menos 0,65% e 3% da base das devoluções;
  - no não cumulativo, o campo fica vazio e o destacado aparece só como referência, porque não desconta os créditos;
  - o ICMS nunca vem da nota: só da EFD ICMS/IPI ou digitado.
- **Estudos (projeção)**:
  - ao ler os arquivos, os estabelecimentos fora do cadastro abrem a mesma pergunta "Adicionar empresas ao
    cadastro?" dos lotes (`ProjecaoController.encontradas` → `EmpresaService.guardarEncontradas(List, ...)`);
  - "Concluir estudo" (`POST /hub/projecao/{id}/concluir`) arquiva no histórico (`estudo/`, tabela `estudo` no
    banco de empresas) com o PDF, se calculado (senão status SEM_CALCULO, sem PDF), tira a leitura da memória e
    limpa a tela. Concluir de novo a mesma leitura devolve o mesmo registro;
  - o histórico é por raiz do CNPJ e aparece no cadastro da empresa (seção Estudos). `/hub/estudos` exige
    calc-rg ou empresas. Excluir a empresa não apaga os estudos.
- **Apoio administrativo = folha** (`CategoriaDespesa.apoioAdministrativo`, `ProjecaoService.semApoioAdministrativo`):
  algumas empresas lançam a folha como "serviços de apoio administrativo". Na revisão da projeção, a caixa "Apoio
  administrativo é folha" desmarca e trava essas contas do balancete. O servidor também as tira do crédito
  (`Parametros.semApoioAdministrativo`), e as premissas listam as contas retiradas. O reconhecimento é pelo nome da
  conta, não pelo código.

- **NFS-e** (`XmlFiscalParser`):
  - lê o padrão nacional e o municipal ABRASF (v1 e v2). Um arquivo pode trazer várias notas (`Leitura.documentos`);
  - cancelam: no ABRASF, `NfseCancelamento` no CompNfse; no nacional, os eventos 101101, 105102, 105104 e 305101 (no
    mesmo arquivo ou separado). A solicitação de análise (101103) não cancela;
  - o ISS fica em `ItemFiscal.valorIss`, fora dos componentes, para a auditoria não mudar. Na projeção sai da base
    até 2032;
  - no PIS/Cofins pelas notas (cumulativo), o serviço entra com 0,65% e 3% do valor, porque a NFS-e não destaca;
  - havendo serviço prestado, o estudo mostra "Vendas: mercadorias e serviços" (página no PDF e quadro na tela).

- **Precificação (Pará) e Simulador da reforma no Simples** (`modulos/precificacao.js`, `modulos/reforma-simples.js`):
  - pedidos pelo usuário a partir de duas ferramentas de terceiros (G2Tax e BSSP): só as contas foram aproveitadas,
    sem marca nem layout. Os motores ficam em `Hub.motorPrecificacao` e `Hub.motorReformaSimples` e foram conferidos
    contra os originais (768 e 2.304 combinações iguais);
  - as contas são feitas na tela, não na calculadora oficial (exceção sinalizada na tela e no relatório);
  - a precificação é só para o Pará: interna de 19%, compra a 7%/12%/4% conforme a origem, venda interestadual a 12%
    com DIFAL. Saiu o diferimento parcial do Paraná. CBS/IBS na base do ICMS em 2027 = "Sim" por padrão (SP e PR já
    orientaram; o Pará ainda não);
  - a CBS das duas vem do seletor do topo (`aliquotaNominal`); em 2027 a carga por fora é a CBS + IBS de teste de 0,1%;
  - extrato do PGDAS-D em PDF (`pgdas/ExtratoPgdas`, `POST /hub/pgdas/extrato`, ferramenta precificacao): lido no
    servidor com PDFBox, nada é gravado. Devolve só números: nome e CNPJ não saem (o CNPJ básico só confere se o
    extrato é da empresa da tela). A RBT12 usada é a do mês seguinte ao PA (11 meses do histórico, interno +
    externo, + RPA), com a prova; a tela confere o DAS declarado de cada atividade de revenda pelo Anexo I. Testado
    com um extrato real de locação (Anexo III); a conferência de revenda com ST/monofásico só foi testada com texto
    montado, porque o formato da linha da parcela com ST não foi visto num extrato real.

- **Desempenho e estabilidade** (lote de 19/12/2026):
  - XMLs da projeção lidos em paralelo (`ImportacaoProjecao.Leitura.lerXml`/`concluirXmls`, um núcleo por thread),
    juntados na ordem do envio; `LeituraParalelaTest` confere que o resultado é igual ao de uma thread só;
  - respostas da calculadora guardadas por operação + versão da base (`ProjecaoService.calcularNaReceita`, 300
    respostas): recalcular só chama a calculadora para o que mudou;
  - `ApiReceitaClient`: nova tentativa em falha de conexão (1 s e 2 s) e em 502/503/504 (uma vez); sem resposta, fica
    "fora do ar" por 15 s e responde na hora. Timeout não repete;
  - tempos no log: "Projeção lida: ..." (por etapa) e "Projeção: <cenário> – ... chamadas ... em N ms";
  - SQLite com `busy_timeout` de 5 s (sem WAL: o backup copia a pasta `dados/` com o hub no ar);
  - `infra/LimpezaTemporarios`: ao iniciar, apaga `hub-projecao-*` e `hub-rar-*` com mais de 6 h.

## Em aberto

- Etapa 2 da classificação: guardar a decisão do contador por empresa e produto, para o item voltar como Conferido nos
  lotes seguintes.
- Opcional: fazer o CI tentar baixar o Maven de novo antes de falhar.
- Precificação: conferir a leitura das parcelas com ICMS-ST e monofásico num extrato real de revenda.
