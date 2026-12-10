<#
  Suíte funcional: entradas inválidas, arquivos ruins e limites. Cada caso diz o que se espera.
#>
$Suite = 'Funcional'
$adm = Enter-Hub $UsuarioAdmin $SenhaAdmin
$nfe = Join-Path $Dados 'nfe-ibscbs.xml'
$sped = Join-Path $Dados 'sped-efd-icms-ipi.txt'

# binário com extensão .xml (gerado aqui para não versionar lixo)
$binario = Join-Path ([IO.Path]::GetTempPath()) 'hub-teste-binario.xml'
[IO.File]::WriteAllBytes($binario, [byte[]](0..255))

# ---------------------------------------------------------------- lotes
$r = Send-Arquivos $adm '/hub/lote/classificacao?data=2026-03-10' @($nfe)
Assert-Resposta $Suite 'classificação de NF-e com HTML no texto e item sem NCM' $r 200 '"SEM_NOMENCLATURA":1'
Assert-Resposta $Suite 'SPED: lê cadastro 0200 e movimentos C170' (Send-Arquivos $adm '/hub/lote/classificacao' @($sped)) 200 '6 itens no 0200, 4 movimentos'
Assert-Resposta $Suite 'XML quebrado é recusado com explicação' (Send-Arquivos $adm '/hub/lote/classificacao' @((Join-Path $Dados 'xml-quebrado.xml'))) 422 'XML inválido ou corrompido'
Assert-Resposta $Suite 'XML com DOCTYPE/entidade externa (XXE) é recusado' (Send-Arquivos $adm '/hub/lote/classificacao' @((Join-Path $Dados 'xml-xxe.xml'))) 422 'DOCTYPE'
Assert-Resposta $Suite 'arquivo vazio é explicado' (Send-Arquivos $adm '/hub/lote/classificacao' @((Join-Path $Dados 'vazio.xml'))) 422 'Arquivo vazio'
Assert-Resposta $Suite 'binário com extensão .xml é ignorado' (Send-Arquivos $adm '/hub/lote/classificacao' @($binario)) 422 'Formato não reconhecido'
Assert-Resposta $Suite 'data em formato errado' (Send-Arquivos $adm '/hub/lote/classificacao?data=31-12-2026' @($nfe)) 400 'AAAA-MM-DD'
Assert-Resposta $Suite 'lote sem arquivo' (Invoke-Hub $adm 'POST' '/hub/lote/classificacao' $null) 400 'Nenhum arquivo'
$r = Send-Arquivos $adm '/hub/lote/auditoria' @($nfe)
Assert-Resposta $Suite 'auditoria recalcula na calculadora oficial (diverge: 200003 tem redução de 100%)' $r 200 '"DIVERGENTE":1'
Assert-Resposta $Suite 'auditoria com SPED avisa que ele não é usado' (Send-Arquivos $adm '/hub/lote/auditoria' @($sped)) 200 'Arquivos SPED não são usados'
Assert-Resposta $Suite 'Excel de resultado inexistente' (Invoke-Hub $adm 'GET' '/hub/lote/classificacao/nao-existe/excel') 422 'Resultado não encontrado'
Remove-Item $binario -ErrorAction SilentlyContinue

# ---------------------------------------------------------------- consultas
Assert-Resposta $Suite 'NCM válido' (Invoke-Hub $adm 'GET' '/hub/ncm/10063021?data=2026-03-10') 200 '"valida":true'
Assert-Resposta $Suite 'NCM com letras é inválido' (Invoke-Hub $adm 'GET' '/hub/ncm/abc') 200 '"valida":false'
Assert-Resposta $Suite 'NCM gigante é inválido (sem erro)' (Invoke-Hub $adm 'GET' ('/hub/ncm/' + ('9' * 200))) 200 '"valida":false'
Assert-Resposta $Suite 'cClassTrib inexistente' (Invoke-Hub $adm 'GET' '/hub/classificacao/zzzzzz') 422 'não encontrado'
Assert-Resposta $Suite 'busca com 1 caractere devolve lista vazia' (Invoke-Hub $adm 'GET' '/hub/busca/ncm?q=a') 200 '[]'
Assert-Resposta $Suite 'busca: % é texto, não curinga' (Invoke-Hub $adm 'GET' '/hub/busca/ncm?q=%25%25%25') 200 '[]'
$r = Invoke-Hub $adm 'GET' '/hub/busca/ncm?q=de&limite=-1'   # "de" aparece em milhares de descrições
$qtd = @(Get-Texto $r | ConvertFrom-Json).Count
Add-Resultado $Suite 'busca: limite negativo não remove o teto de 300' ($qtd -le 300) "devolveu $qtd linhas"
Assert-Resposta $Suite 'busca com tipo inválido' (Invoke-Hub $adm 'GET' '/hub/busca/xyz?q=abc') 400 'use ncm ou nbs'
Assert-Resposta $Suite 'situação do sistema' (Invoke-Hub $adm 'GET' '/hub/status') 200 '"regimeGeral"'

# ---------------------------------------------------------------- cenário de CBS (alíquota alternativa)
# Entradas: respostas reais da calculadora oficial em 2026 (CBS de teste 0,90%). Esperado com 10,5%:
#   item 1: 000001, base 1.000,00 → 1.000 × 10,5% = 105,00
#   item 2: 200030, redução 60%, base 300,00 → efetiva 10,5 × 0,4 = 4,2% → 300 × 4,2% = 12,60
#   total CBS 117,60; IBS inalterado (1,12)
$cfg = Get-Texto (Invoke-Hub $adm 'GET' '/hub/cenario-cbs') | ConvertFrom-Json
Add-Resultado $Suite 'cenário de CBS configurado (hub.cenario-cbs)' ($cfg.disponivel -and $cfg.aliquota -gt 0) "resposta: $($cfg | ConvertTo-Json -Compress)"
$oficialRg = '{"objetos":[{"nObj":1,"estadoItem":"CALCULADO","tribCalc":{"IBSCBS":{"CST":"000","cClassTrib":"000001","gIBSCBS":{"vBC":1000.00,"gIBSUF":{"pIBSUF":0.10,"vIBSUF":1.00},"gIBSMun":{"pIBSMun":0.00,"vIBSMun":0.00},"vIBS":1.00,"gCBS":{"pCBS":0.90,"vCBS":9.00}},"memoriaCalculo":{"cbs":"A base de cálculo utilizada é de R$ 1.000,00, com alíquota de 0,90%."}}}},{"nObj":2,"estadoItem":"CALCULADO","tribCalc":{"IBSCBS":{"CST":"200","cClassTrib":"200030","gIBSCBS":{"vBC":300.00,"gIBSUF":{"pIBSUF":0.10,"gRed":{"pRedAliq":60.00,"pAliqEfet":0.04},"vIBSUF":0.12},"gIBSMun":{"pIBSMun":0.00,"vIBSMun":0.00},"vIBS":0.12,"gCBS":{"pCBS":0.90,"gRed":{"pRedAliq":60.00,"pAliqEfet":0.36},"vCBS":1.08}}}}},{"nObj":3,"estadoItem":"INCONSISTENCIA_ENTRADA","erros":[{"code":"REG-011"}]}],"total":{"tribCalc":{"IBSCBSTot":{"vBCIBSCBS":1300.00,"gIBS":{"vIBS":1.12},"gCBS":{"vDif":0.00,"vDevTrib":0.00,"vCBS":10.08,"vCredPres":0.00}}}}}'
$r = Invoke-Hub $adm 'POST' '/hub/cenario-cbs/regime-geral?data=2026-03-10' $oficialRg
$j = Get-Texto $r | ConvertFrom-Json
$i1 = $j.objetos[0].tribCalc.IBSCBS; $i2 = $j.objetos[1].tribCalc.IBSCBS
Add-Resultado $Suite 'cenário: item integral → CBS 10,5% de 1.000,00 = 105,00' (($i1.gIBSCBS.gCBS.pCBS -eq 10.5) -and ($i1.gIBSCBS.gCBS.vCBS -eq 105)) "pCBS=$($i1.gIBSCBS.gCBS.pCBS) vCBS=$($i1.gIBSCBS.gCBS.vCBS)"
Add-Resultado $Suite 'cenário: redução de 60% preservada → efetiva 4,2%, CBS 12,60' (($i2.gIBSCBS.gCBS.gRed.pAliqEfet -eq 4.2) -and ($i2.gIBSCBS.gCBS.vCBS -eq 12.60) -and ($i2.gIBSCBS.gCBS.gRed.pRedAliq -eq 60)) "efetiva=$($i2.gIBSCBS.gCBS.gRed.pAliqEfet) vCBS=$($i2.gIBSCBS.gCBS.vCBS)"
Add-Resultado $Suite 'cenário: total da CBS = 117,60' ($j.total.tribCalc.IBSCBSTot.gCBS.vCBS -eq 117.60) "total=$($j.total.tribCalc.IBSCBSTot.gCBS.vCBS)"
Add-Resultado $Suite 'cenário: IBS e base não mudam' (($j.total.tribCalc.IBSCBSTot.gIBS.vIBS -eq 1.12) -and ($i2.gIBSCBS.gIBSUF.vIBSUF -eq 0.12) -and ($i1.gIBSCBS.vBC -eq 1000)) "IBS=$($j.total.tribCalc.IBSCBSTot.gIBS.vIBS)"
Add-Resultado $Suite 'cenário: item com erro fica como veio' ($j.objetos[2].estadoItem -eq 'INCONSISTENCIA_ENTRADA' -and $j.objetos[2].erros[0].code -eq 'REG-011') ($j.objetos[2] | ConvertTo-Json -Compress -Depth 5)
Add-Resultado $Suite 'cenário: memória de cálculo indica as duas alíquotas' ($i1.memoriaCalculo.cbs -like '*10,50%*oficial 0,90%*') $i1.memoriaCalculo.cbs
Add-Resultado $Suite 'cenário: resultado identificado (rótulo, alíquota oficial, itens ajustados)' ($j.cenarioCbs.aliquotaOficial -eq 0.9 -and $j.cenarioCbs.itensAjustados -eq 2 -and $j.cenarioCbs.rotulo) ($j.cenarioCbs | ConvertTo-Json -Compress)

# pedágio: 200,00 em dois trechos (10 km e 5 km). Oficial 0,90% → 1,20 + 0,60. Cenário: 14,00 + 7,00 = 21,00
$oficialPed = '{"baseCalculo":200.00,"extensaoTotal":15,"total":{"cbsTotal":{"baseCalculo":"200.00","valorApurado":"1.80","valorDevido":"1.80","valorTributo":"1.80"},"ibsEstadualTotal":{"valorTributo":"0.20"}},"trechos":[{"baseCalculo":200.00,"cbs":{"aliquota":0.9,"aliquotaEfetiva":0.6000,"tributoCalculado":1.20},"extensaoTrecho":10,"ibsEstadual":{"aliquota":0.1,"aliquotaEfetiva":0.0667,"tributoCalculado":0.13},"numero":1},{"baseCalculo":200.00,"cbs":{"aliquota":0.9,"aliquotaEfetiva":0.3000,"tributoCalculado":0.60},"extensaoTrecho":5,"ibsEstadual":{"aliquota":0.1,"aliquotaEfetiva":0.0333,"tributoCalculado":0.07},"numero":2}]}'
$p = Get-Texto (Invoke-Hub $adm 'POST' '/hub/cenario-cbs/pedagio' $oficialPed) | ConvertFrom-Json
Add-Resultado $Suite 'cenário no pedágio: trechos 14,00 + 7,00 e total "21.00"' (($p.trechos[0].cbs.tributoCalculado -eq 14) -and ($p.trechos[1].cbs.tributoCalculado -eq 7) -and ($p.total.cbsTotal.valorTributo -eq '21.00') -and ($p.total.cbsTotal.valorDevido -eq '21.00')) "trechos=$($p.trechos[0].cbs.tributoCalculado)/$($p.trechos[1].cbs.tributoCalculado) total=$($p.total.cbsTotal.valorTributo)"
Add-Resultado $Suite 'cenário no pedágio: IBS não muda' ($p.trechos[0].ibsEstadual.tributoCalculado -eq 0.13 -and $p.total.ibsEstadualTotal.valorTributo -eq '0.20') "IBS trecho 1=$($p.trechos[0].ibsEstadual.tributoCalculado)"
Assert-Resposta $Suite 'cenário: entrada que não é a resposta da calculadora → 400' (Invoke-Hub $adm 'POST' '/hub/cenario-cbs/regime-geral?data=2026-03-10' '[1,2]') 400

# ponta a ponta: cálculo real de 2026 na calculadora oficial e reescala pelo hub
$real = Get-Texto (Invoke-Hub $adm 'POST' '/proxy/rg/calculadora/regime-geral' '{"id":"c","versao":"1.0.0","dhFatoGerador":"2026-03-10T10:00:00-03:00","municipio":3550308,"uf":"SP","tpDoc":55,"itens":[{"numero":1,"ncm":"73181500","cst":"000","cClassTrib":"000001","baseCalculo":250}]}')
$e2e = Get-Texto (Invoke-Hub $adm 'POST' '/hub/cenario-cbs/regime-geral?data=2026-03-10' $real) | ConvertFrom-Json
$g = $e2e.objetos[0].tribCalc.IBSCBS.gIBSCBS.gCBS
# a reescala mantém o formato da calculadora (pCBS em texto, "10.50"): compara como número
Add-Resultado $Suite 'cenário ponta a ponta: calculadora oficial (0,90%) + hub → 10,50% de 250,00 = 26,25' (([decimal]"$($g.pCBS)" -eq 10.5) -and ([decimal]"$($g.vCBS)" -eq 26.25) -and ([decimal]"$($e2e.cenarioCbs.aliquotaOficial)" -eq 0.9)) "pCBS=$($g.pCBS) vCBS=$($g.vCBS) oficial=$($e2e.cenarioCbs.aliquotaOficial)"

# regressão (QA do cenário): diferimento e suspensão. Oráculo: a própria calculadora oficial com a CBS do cenário (10,5%)
# (aceita alíquota informada a partir de 2027). A CBS do hub em 2026 tem de bater centavo a centavo.
foreach ($caso in @(
        @{ nome = 'diferimento 510001'; item = '"ncm":"73181500","cst":"510","cClassTrib":"510001"' },
        @{ nome = 'diferimento com redução 515001'; item = '"ncm":"01022110","cst":"515","cClassTrib":"515001"' },
        @{ nome = 'suspensão 550001 (tributação regular)'; item = '"ncm":"73181500","cst":"550","cClassTrib":"550001","tributacaoRegular":{"cst":"000","cClassTrib":"000001"}' })) {
    $op26 = '{"id":"q","versao":"1.0.0","dhFatoGerador":"2026-03-10T10:00:00-03:00","municipio":3550308,"uf":"SP","tpDoc":55,"itens":[{"numero":1,' + $caso.item + ',"quantidade":1,"unidade":"UN","baseCalculo":1234.57}]}'
    $op27 = $op26.Replace('2026-03-10', '2027-03-10').Replace('"baseCalculo":1234.57', '"baseCalculo":1234.57,"aliquotasNominais":{"cbs":' + $cfg.aliquota + ',"ibsEstadual":0.1,"ibsMunicipal":0}')
    $oficial = Get-Texto (Invoke-Hub $adm 'POST' '/proxy/rg/calculadora/observabilidade/regime-geral' $op26)
    $hubG = (Get-Texto (Invoke-Hub $adm 'POST' '/hub/cenario-cbs/regime-geral?data=2026-03-10' $oficial) | ConvertFrom-Json).objetos[0].tribCalc.IBSCBS.gIBSCBS
    $calcG = (Get-Texto (Invoke-Hub $adm 'POST' '/proxy/rg/calculadora/observabilidade/regime-geral' $op27) | ConvertFrom-Json).objetos[0].tribCalc.IBSCBS.gIBSCBS
    $campos = @(@('vCBS', { param($g) $g.gCBS.vCBS }), @('vDif', { param($g) $g.gCBS.gDif.vDif }), @('pAliqEfet', { param($g) $g.gCBS.gRed.pAliqEfet }),
        @('pAliqEfetRegCBS', { param($g) $g.gTribRegular.pAliqEfetRegCBS }), @('vTribRegCBS', { param($g) $g.gTribRegular.vTribRegCBS }))
    $dif = @($campos | ? { $a = & $_[1] $hubG; $b = & $_[1] $calcG; [string]([decimal]("0$a")) -ne [string]([decimal]("0$b")) } | % { "$($_[0]): hub $(& $_[1] $hubG) × calculadora $(& $_[1] $calcG)" })
    Add-Resultado $Suite "cenário = calculadora oficial a $($cfg.aliquota)%: $($caso.nome)" (-not $dif -and $hubG) ($dif -join '; ')
}

# regressão: compra governamental — o grupo gTribCompraGov (CBS que seria devida) também vai para o cenário
$opGov = '{"id":"g","versao":"1.0.0","dhFatoGerador":"2026-03-10T10:00:00-03:00","municipio":3550308,"uf":"SP","tpDoc":55,"gCompraGov":{"tpEnteGov":2},"itens":[{"numero":1,"ncm":"30049099","cst":"200","cClassTrib":"200030","baseCalculo":300}]}'
$gov = (Get-Texto (Invoke-Hub $adm 'POST' '/hub/cenario-cbs/regime-geral?data=2026-03-10' (Get-Texto (Invoke-Hub $adm 'POST' '/proxy/rg/calculadora/observabilidade/regime-geral' $opGov))) | ConvertFrom-Json).objetos[0].tribCalc.IBSCBS.gIBSCBS.gTribCompraGov
Add-Resultado $Suite 'cenário: compra governamental com redução de 60% → gTribCompraGov 4,2% / 12,60' ([decimal]"$($gov.pAliqCBS)" -eq 4.2 -and [decimal]"$($gov.vTribCBS)" -eq 12.6) "pAliqCBS=$($gov.pAliqCBS) vTribCBS=$($gov.vTribCBS)"

# regressão: arredondamento igual ao da calculadora oficial (HALF_EVEN): 6.465,00 × 10,5% = 678,825 → 678,82
$empate = Get-Texto (Invoke-Hub $adm 'POST' '/proxy/rg/calculadora/observabilidade/regime-geral' '{"id":"e","versao":"1.0.0","dhFatoGerador":"2026-03-10T10:00:00-03:00","municipio":3550308,"uf":"SP","tpDoc":55,"itens":[{"numero":1,"ncm":"73181500","cst":"000","cClassTrib":"000001","baseCalculo":6465}]}')
$vEmp = (Get-Texto (Invoke-Hub $adm 'POST' '/hub/cenario-cbs/regime-geral?data=2026-03-10' $empate) | ConvertFrom-Json).objetos[0].tribCalc.IBSCBS.gIBSCBS.gCBS.vCBS
Add-Resultado $Suite 'cenário: empate de arredondamento segue a calculadora (678,825 → 678,82)' ($vEmp -eq 678.82) "vCBS=$vEmp"

# ---------------------------------------------------------------- exportação e erros de requisição
Assert-Resposta $Suite 'Excel genérico' (Invoke-Hub $adm 'POST' '/hub/excel' '{"colunas":[{"titulo":"A"}],"linhas":[["x"]]}') 200
Assert-Resposta $Suite 'Excel sem colunas' (Invoke-Hub $adm 'POST' '/hub/excel' '{"titulo":"x"}') 400 'Informe as colunas'
Assert-Resposta $Suite 'Excel com coluna sem título' (Invoke-Hub $adm 'POST' '/hub/excel' '{"colunas":[{"tipo":"texto"}],"linhas":[]}') 200
Assert-Resposta $Suite 'tipo de conteúdo errado → 415' (Invoke-Hub $adm 'POST' '/hub/excel' 'x' 'text/plain') 415
Assert-Resposta $Suite 'método errado → 405' (Invoke-Hub $adm 'DELETE' '/hub/status') 405
$r = Invoke-Hub $adm 'POST' '/hub/excel' '{"colunas":"nao-e-lista"}'
Assert-Resposta $Suite 'JSON em formato errado → 400' $r 400 'formato inválido'
Add-Resultado $Suite 'erros não expõem nomes de classes Java' (-not ((Get-Texto $r) -match 'Exception|java\.|br\.com\.')) (Get-Texto $r)

# ---------------------------------------------------------------- botão "Atualizar agora" (Situação do sistema)
# a cópia de teste usa "--hub.atualizacao-manual=pedido": só grava o pedido em $tmp, nenhum script é executado
$pedidoArq = Join-Path $tmp 'pedido-atualizacao.json'
$limF = Enter-Hub $UsuarioLimitado $SenhaLimitado
Assert-Resposta $Suite 'atualizar agora: usuário comum não pode' (Invoke-Hub $limF 'POST' '/admin/sistema/atualizar-calculadoras') 403
Assert-Resposta $Suite 'atualizar agora: sem token CSRF é recusado' (Invoke-Hub $adm 'POST' '/admin/sistema/atualizar-calculadoras' -SemToken) 403 'CSRF'
Add-Resultado $Suite 'atualizar agora: nenhum pedido antes do clique' (-not (Test-Path $pedidoArq)) ''
$r = Invoke-Hub $adm 'POST' '/admin/sistema/atualizar-calculadoras'
Assert-Resposta $Suite 'atualizar agora: administrador registra o pedido' $r 202 '"pedidoEm"'
Add-Resultado $Suite 'atualizar agora: pedido gravado ao lado do resultado da verificação' ((Test-Path $pedidoArq) -and (Get-Content $pedidoArq -Raw) -match '"por": "admin.teste"') ''
Assert-Resposta $Suite 'atualizar agora: segundo clique é recusado enquanto o pedido está pendente' (Invoke-Hub $adm 'POST' '/admin/sistema/atualizar-calculadoras') 422 'já foi solicitada'
$st = Get-Texto (Invoke-Hub $adm 'GET' '/hub/status') | ConvertFrom-Json
Add-Resultado $Suite 'atualizar agora: status mostra o pedido pendente' ($st.atualizacaoManual.disponivel -and $st.atualizacaoManual.pedidoEm -and -not $st.atualizacaoManual.emAndamentoDesde) ($st.atualizacaoManual | ConvertTo-Json -Compress)
Remove-Item $pedidoArq -Force
'{"desde": "2026-01-01T00:00:00"}' | Set-Content (Join-Path $tmp 'atualizacao-em-andamento.json')
Assert-Resposta $Suite 'atualizar agora: recusado com verificação em andamento' (Invoke-Hub $adm 'POST' '/admin/sistema/atualizar-calculadoras') 422 'em andamento'
Remove-Item (Join-Path $tmp 'atualizacao-em-andamento.json') -Force

# ---------------------------------------------------------------- regressões do QA (bugs corrigidos)
$tmpQa = Join-Path $tmp 'qa'; New-Item -ItemType Directory -Force $tmpQa | Out-Null
$spedTxt = [IO.File]::ReadAllText($sped, [Text.Encoding]::UTF8)
# SPED com BOM: o registro 0000 (contribuinte e período) era descartado
$spedBom = Join-Path $tmpQa 'sped-bom.txt'; [IO.File]::WriteAllText($spedBom, $spedTxt, (New-Object Text.UTF8Encoding($true)))
Assert-Resposta $Suite 'SPED com BOM: lê o contribuinte do registro 0000' (Send-Arquivos $adm '/hub/lote/classificacao' @($spedBom)) 200 'EFD ICMS/IPI de EMPRESA TESTE LTDA'
# acentos em ISO-8859-1 (padrão do SPED) e em UTF-8
$spedAc = $spedTxt.Replace('|ARROZ POLIDO|', '|AÇÚCAR CRISTAL ÍNDIO|')
$spedLatin = Join-Path $tmpQa 'sped-latin1.txt'; [IO.File]::WriteAllBytes($spedLatin, [Text.Encoding]::GetEncoding(28591).GetBytes($spedAc))
$spedUtf = Join-Path $tmpQa 'sped-utf8.txt'; [IO.File]::WriteAllText($spedUtf, $spedAc, (New-Object Text.UTF8Encoding($false)))
Assert-Resposta $Suite 'SPED em ISO-8859-1: acentos preservados' (Send-Arquivos $adm '/hub/lote/classificacao' @($spedLatin)) 200 'AÇÚCAR CRISTAL ÍNDIO'
Assert-Resposta $Suite 'SPED em UTF-8: acentos preservados' (Send-Arquivos $adm '/hub/lote/classificacao' @($spedUtf)) 200 'AÇÚCAR CRISTAL ÍNDIO'
# XMLs malformados: antes derrubavam a auditoria do lote inteiro (HTTP 500)
$xmlBom = [IO.File]::ReadAllText((Join-Path $Dados 'nfe-auditoria-cenario.xml'))
$ruins = [ordered]@{
    'data-invalida' = @($xmlBom.Replace('2026-03-10T10:00:00-03:00', 'abc'), 'Data de emissão inválida')
    'nitem-texto' = @($xmlBom.Replace('nItem="1"', 'nItem="x"'), 'nItem')
    'municipio-curto' = @($xmlBom.Replace('<cMunFG>3550308</cMunFG>', '<cMunFG>5</cMunFG>'), '"totalDocumentos":2')
}
foreach ($k in $ruins.Keys) {
    # chave de acesso própria: com a mesma chave da nota boa, o hub conta as duas como a mesma nota (regra de 29/11)
    $ruim = $ruins[$k][0].Replace('35260355123456000130550010000000771000000771', '35260355123456000130550010000000781000000781')
    $arq = Join-Path $tmpQa "$k.xml"; [IO.File]::WriteAllText($arq, $ruim, (New-Object Text.UTF8Encoding($false)))
    Assert-Resposta $Suite "auditoria com XML malformado ($k) não derruba o lote" (Send-Arquivos $adm '/hub/lote/auditoria' @($arq, (Join-Path $Dados 'nfe-auditoria-cenario.xml'))) 200 $ruins[$k][1]
}
$r = Send-Arquivos $adm '/hub/lote/auditoria' @((Join-Path $tmpQa 'data-invalida.xml'), (Join-Path $Dados 'nfe-auditoria-cenario.xml'))
$st = (Get-Texto $r | ConvertFrom-Json).contagemStatus
Add-Resultado $Suite 'auditoria: o documento bom do mesmo lote continua auditado (3 OK + 3 não auditados)' ($st.OK -eq 3 -and $st.NAO_AUDITADO -eq 3) ($st | ConvertTo-Json -Compress)