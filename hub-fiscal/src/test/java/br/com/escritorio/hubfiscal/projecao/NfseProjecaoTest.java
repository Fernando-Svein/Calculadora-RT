package br.com.escritorio.hubfiscal.projecao;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import br.com.escritorio.hubfiscal.importacao.DocumentoFiscal;
import br.com.escritorio.hubfiscal.importacao.ItemFiscal;
import br.com.escritorio.hubfiscal.importacao.XmlFiscalParser;

/**
 * NFS-e na projeção: padrão municipal ABRASF (várias notas no arquivo, cancelamento e substituição no CompNfse), padrão
 * nacional com evento de cancelamento no mesmo arquivo ou separado, ISS fora da base e PIS/Cofins dos serviços no
 * cumulativo. Dados fictícios.
 */
class NfseProjecaoTest {

    private static final String PRESTADOR = "11222333000181";

    /** CompNfse ABRASF 2.04; cancelada = com NfseCancelamento e a substituta. */
    private static String compAbrasf(String numero, String data, String valor, String iss, String nbs, String cancelada) {
        return "<CompNfse><Nfse versao=\"2.04\"><InfNfse><Numero>" + numero + "</Numero>"
                + "<DataEmissao>" + data + "T10:00:00.000</DataEmissao>"
                + "<ValoresNfse><BaseCalculo>" + valor + "</BaseCalculo><Aliquota>5</Aliquota><ValorIss>" + iss + "</ValorIss></ValoresNfse>"
                + "<PrestadorServico><RazaoSocial>Laboratorio Teste Ltda</RazaoSocial><Endereco><Endereco>Rua A</Endereco>"
                + "<CodigoMunicipio>1600303</CodigoMunicipio><Uf>AP</Uf></Endereco></PrestadorServico>"
                + "<OrgaoGerador><CodigoMunicipio>1600303</CodigoMunicipio><Uf>AP</Uf></OrgaoGerador>"
                + "<DeclaracaoPrestacaoServico><InfDeclaracaoPrestacaoServico><Competencia>" + data + "</Competencia>"
                + "<Servico><Valores><ValorServicos>" + valor + "</ValorServicos><ValorDeducoes>0.00</ValorDeducoes>"
                + "<DescontoIncondicionado>0.00</DescontoIncondicionado></Valores><IssRetido>1</IssRetido>"
                + "<ItemListaServico>04.03</ItemListaServico><CodigoTributacaoMunicipio>8640202</CodigoTributacaoMunicipio>"
                + "<CodigoNbs>" + nbs + "</CodigoNbs><Discriminacao>Exames</Discriminacao><CodigoMunicipio>1600303</CodigoMunicipio>"
                + "<MunicipioIncidencia>1600303</MunicipioIncidencia></Servico>"
                + "<Prestador><CpfCnpj><Cnpj>" + PRESTADOR + "</Cnpj></CpfCnpj></Prestador>"
                + "<TomadorServico><IdentificacaoTomador><CpfCnpj><Cnpj>99888777000166</Cnpj></CpfCnpj></IdentificacaoTomador>"
                + "<RazaoSocial>Fundo Municipal Teste</RazaoSocial></TomadorServico>"
                + "<OptanteSimplesNacional>2</OptanteSimplesNacional></InfDeclaracaoPrestacaoServico></DeclaracaoPrestacaoServico>"
                + "</InfNfse></Nfse>"
                + (cancelada == null ? "" : "<NfseCancelamento><Confirmacao><DataHora>" + data + "T11:00:00</DataHora></Confirmacao>"
                        + "</NfseCancelamento><SubstituicaoNfse>" + cancelada + "</SubstituicaoNfse>")
                + "</CompNfse>";
    }

    private static String abrasf(String... comps) {
        return "<ConsultarNfseServicoPrestadoResposta xmlns=\"http://www.abrasf.org.br/nfse.xsd\"><ListaNfse>"
                + String.join("", comps) + "</ListaNfse></ConsultarNfseServicoPrestadoResposta>";
    }

    private static String chave(String numero) {
        return "160030312" + PRESTADOR + "0000000000" + String.format("%03d", Integer.parseInt(numero)) + "26051778616841";
    }

    /** NFS-e nacional; eventos = elementos e1xxxxx já processados no mesmo CompNfse. */
    private static String nacional(String numero, String data, String valor, String iss, String cClassTrib, String... eventos) {
        String ch = chave(numero);
        StringBuilder ev = new StringBuilder();
        for (String e : eventos) {
            ev.append("<Evento versao=\"1.01\"><infEvento Id=\"EVT").append(ch).append(e.substring(1)).append("001\">")
                    .append("<dhProc>").append(data).append("T12:00:00-03:00</dhProc><pedRegEvento><infPedReg><")
                    .append(e).append("><xDesc>Evento ").append(e).append("</xDesc></").append(e).append("></infPedReg></pedRegEvento>")
                    .append("</infEvento></Evento>");
        }
        return "<ConsultarNfseServicoPrestadoResposta xmlns=\"http://www.sped.fazenda.gov.br/nfse\"><ListaNfse><CompNfse>"
                + "<NFSe versao=\"1.01\"><infNFSe Id=\"NFS" + ch + "\"><nNFSe>" + numero + "</nNFSe><cLocIncid>1600303</cLocIncid>"
                + "<cStat>100</cStat><dhProc>" + data + "T10:00:00-03:00</dhProc>"
                + "<emit><CNPJ>" + PRESTADOR + "</CNPJ><xNome>Laboratorio Teste Ltda</xNome><enderNac><cMun>1600303</cMun><UF>AP</UF></enderNac></emit>"
                + "<valores><vBC>" + valor + "</vBC><pAliqAplic>5.00</pAliqAplic><vISSQN>" + iss + "</vISSQN></valores>"
                + "<DPS versao=\"1.01\"><infDPS><dhEmi>" + data + "T10:00:00-03:00</dhEmi><dCompet>" + data + "</dCompet>"
                + "<prest><CNPJ>" + PRESTADOR + "</CNPJ><regTrib><opSimpNac>1</opSimpNac></regTrib></prest>"
                + "<toma><CNPJ>99888777000166</CNPJ><xNome>Fundo Municipal Teste</xNome></toma>"
                + "<serv><cServ><cTribNac>040301</cTribNac><xDescServ>Exames</xDescServ><cNBS>123019300</cNBS></cServ></serv>"
                + "<valores><vServPrest><vServ>" + valor + "</vServ></vServPrest></valores>"
                + (cClassTrib == null ? "" : "<IBSCBS><valores><trib><gIBSCBS><CST>200</CST><cClassTrib>" + cClassTrib
                        + "</cClassTrib></gIBSCBS></trib></valores></IBSCBS>")
                + "</infDPS></DPS></infNFSe></NFSe>" + ev + "</CompNfse></ListaNfse></ConsultarNfseServicoPrestadoResposta>";
    }

    private static MockMultipartFile xml(String nome, String conteudo) {
        return new MockMultipartFile("arquivos", nome, "application/xml", conteudo.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void abrasfComVariasNotasECancelamento() {
        XmlFiscalParser.Leitura l = XmlFiscalParser.interpretar("abrasf.xml", abrasf(
                compAbrasf("610", "2026-02-05", "1000.00", "50.00", "123019300", "613"),
                compAbrasf("613", "2026-02-06", "1200.00", "60.00", "123019300", null)).getBytes(StandardCharsets.UTF_8));
        assertEquals(2, l.documentos().size(), l.motivo());
        DocumentoFiscal cancelada = l.documentos().get(0);
        assertEquals(91, cancelada.modelo);
        assertEquals("610", cancelada.numero);
        assertEquals("NFS-e cancelada (substituída pela nº 613)", cancelada.situacao);
        DocumentoFiscal d = l.documentos().get(1);
        assertNull(d.situacao);
        assertEquals(PRESTADOR, d.emitenteCnpj);
        assertEquals("Laboratorio Teste Ltda", d.emitenteNome);
        assertEquals("AP", d.emitenteUf);
        assertEquals(1600303, d.emitenteMunicipio);
        assertEquals("99888777000166", d.destinatarioCnpj);
        assertEquals("1", d.emitenteOpSimpNac, "ABRASF 2 (não optante) = opSimpNac 1");
        assertEquals("2026-02-06T10:00:00.000", d.dataHoraEmissao);
        assertEquals("NFSe-" + PRESTADOR + "-1600303-613", d.chave);
        ItemFiscal it = d.itens.get(0);
        assertEquals("123019300", it.nbs);
        assertEquals(0, new BigDecimal("1200.00").compareTo(it.valor));
        assertEquals(0, new BigDecimal("60.00").compareTo(it.valorIss));
        assertTrue(it.componentes.isEmpty(), "a auditoria continua a enviar a NFS-e pela base do XML");
    }

    @Test
    void abrasfVersao1() {
        String v1 = "<ConsultarNfseResposta xmlns=\"http://www.abrasf.org.br/ABRASF/arquivos/nfse.xsd\"><ListaNfse><CompNfse><Nfse>"
                + "<InfNfse><Numero>77</Numero><DataEmissao>2025-11-03T09:00:00</DataEmissao>"
                + "<Servico><Valores><ValorServicos>500.00</ValorServicos><ValorIss>25.00</ValorIss></Valores>"
                + "<ItemListaServico>4.03</ItemListaServico><Discriminacao>Exames</Discriminacao>"
                + "<CodigoMunicipio>1600303</CodigoMunicipio></Servico>"
                + "<PrestadorServico><IdentificacaoPrestador><Cnpj>" + PRESTADOR + "</Cnpj></IdentificacaoPrestador>"
                + "<RazaoSocial>Laboratorio Teste Ltda</RazaoSocial></PrestadorServico>"
                + "<TomadorServico><IdentificacaoTomador><CpfCnpj><Cpf>12345678909</Cpf></CpfCnpj></IdentificacaoTomador>"
                + "<RazaoSocial>Paciente</RazaoSocial></TomadorServico><OptanteSimplesNacional>2</OptanteSimplesNacional>"
                + "</InfNfse></Nfse></CompNfse></ListaNfse></ConsultarNfseResposta>";
        DocumentoFiscal d = XmlFiscalParser.interpretar("v1.xml", v1.getBytes(StandardCharsets.UTF_8)).documento();
        assertNotNull(d);
        assertEquals("77", d.numero);
        assertEquals(PRESTADOR, d.emitenteCnpj);
        assertEquals("12345678909", d.destinatarioCnpj);
        assertEquals(0, new BigDecimal("25.00").compareTo(d.itens.get(0).valorIss));
        assertEquals("4.03", d.itens.get(0).codigo);
    }

    @Test
    void nacionalComEventoDeCancelamentoNoMesmoArquivo() {
        DocumentoFiscal deferida = XmlFiscalParser.interpretar("a.xml",
                nacional("632", "2026-05-12", "1000.00", "50.00", "000001", "e101103", "e105104").getBytes(StandardCharsets.UTF_8))
                .documento();
        assertEquals("NFS-e cancelada (Evento e105104)", deferida.situacao);
        assertEquals(0, new BigDecimal("50.00").compareTo(deferida.itens.get(0).valorIss));
        // só a solicitação de análise fiscal não cancela
        DocumentoFiscal solicitada = XmlFiscalParser.interpretar("b.xml",
                nacional("633", "2026-05-12", "1000.00", "50.00", "000001", "e101103").getBytes(StandardCharsets.UTF_8)).documento();
        assertNull(solicitada.situacao);
    }

    @Test
    void eventoNacionalEmArquivoSeparado() {
        String ch = chave("650");
        String ev = "<evento xmlns=\"http://www.sped.fazenda.gov.br/nfse\"><infEvento Id=\"EVT" + ch + "105102001\">"
                + "<dhProc>2026-09-02T10:00:00-03:00</dhProc><pedRegEvento><infPedReg><chNFSe>" + ch + "</chNFSe>"
                + "<e105102><xDesc>Cancelamento de NFS-e por Substituição</xDesc></e105102></infPedReg></pedRegEvento>"
                + "</infEvento></evento>";
        XmlFiscalParser.Leitura l = XmlFiscalParser.interpretar("ev.xml", ev.getBytes(StandardCharsets.UTF_8));
        assertEquals(ch, l.chaveCancelada());
        assertTrue(l.documentos().isEmpty());
    }

    @Test
    void projecaoComServicosDosDoisPadroes() {
        DadosProjecao d = new ImportacaoProjecao().importar(List.of(
                xml("municipal.xml", abrasf(
                        compAbrasf("610", "2026-02-05", "1000.00", "50.00", "123019300", "613"),
                        compAbrasf("613", "2026-02-06", "1200.00", "60.00", "123019300", null))),
                xml("n650.xml", nacional("650", "2026-09-01", "2000.00", "100.00", null, "e105102")),
                xml("n653.xml", nacional("653", "2026-09-01", "2100.00", "105.00", null)),
                xml("n654.xml", nacional("654", "2026-09-30", "400.00", "20.00", "200029"))), null);
        assertEquals(PRESTADOR, d.empresaCnpj);
        assertTrue(d.avisos.stream().anyMatch(a -> a.startsWith("2 NFS-e cancelada(s)")), d.avisos.toString());
        Map<YearMonth, BigDecimal> valor = new java.util.TreeMap<>();
        Map<YearMonth, BigDecimal> base = new java.util.TreeMap<>();
        d.grupos.forEach((g, s) -> {
            assertEquals(ClassificadorOperacao.Tipo.VENDA, g.tipo());
            assertEquals(ClassificadorOperacao.Categoria.SERVICO, g.categoria());
            assertEquals(91, g.modelo());
            valor.merge(g.mes(), s.valorOperacao(), BigDecimal::add);
            base.merge(g.mes(), s.baseEstimada(), BigDecimal::add);
        });
        // fevereiro: só a substituta (613); setembro: 653 e 654, sem a 650 cancelada
        assertEquals(0, new BigDecimal("1200.00").compareTo(valor.get(YearMonth.of(2026, 2))));
        assertEquals(0, new BigDecimal("2500.00").compareTo(valor.get(YearMonth.of(2026, 9))));
        // base do IBS/CBS sem o ISS
        assertEquals(0, new BigDecimal("1140.00").compareTo(base.get(YearMonth.of(2026, 2))));
        assertEquals(0, new BigDecimal("2375.00").compareTo(base.get(YearMonth.of(2026, 9))));
        // PIS/Cofins dos serviços (NFS-e não destaca): 0,65% e 3% do valor do serviço
        DadosProjecao.PisCofinsNotas set = d.pisCofinsNotas.get(YearMonth.of(2026, 9));
        assertEquals(0, new BigDecimal("2500.00").compareTo(set.baseServicos));
        assertEquals(new BigDecimal("16.25"), set.pisCumulativo());
        assertEquals(new BigDecimal("75.00"), set.cofinsCumulativo());
    }
}
