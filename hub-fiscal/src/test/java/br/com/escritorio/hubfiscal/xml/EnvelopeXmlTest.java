package br.com.escritorio.hubfiscal.xml;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

/**
 * Envelope do validador oficial de XML. Os formatos aceitos foram conferidos na calculadora com notas reais: "grupo"
 * = infNFe › det › imposto › IBSCBS + total › IBSCBSTot; "nota" = nfeProc com protNFe ou NFe com o namespace.
 */
class EnvelopeXmlTest {

    private static final String NS = "http://www.portalfiscal.inf.br/nfe";
    private static final String DS = "http://www.w3.org/2000/09/xmldsig#";
    private static final String GRUPO = "<IBSCBS><CST>000</CST><cClassTrib>000001</cClassTrib><gIBSCBS><vBC>100.00</vBC>"
            + "</gIBSCBS></IBSCBS>";
    private static final String NFE = "<NFe><infNFe Id=\"NFe1\" versao=\"4.00\"><ide><mod>55</mod></ide>"
            + "<det nItem=\"1\"><prod><cProd>A</cProd></prod><imposto><ICMS/>" + GRUPO + "</imposto></det>"
            + "<det nItem=\"2\"><prod><cProd>B</cProd></prod><imposto>" + GRUPO.replace("000001", "200003").replace("<CST>000", "<CST>200")
            + "</imposto></det><total><ICMSTot/><IBSCBSTot><vBCIBSCBS>200.00</vBCIBSCBS></IBSCBSTot></total></infNFe>"
            + "<Signature xmlns=\"" + DS + "\"><SignedInfo/></Signature></NFe>";
    private static final String PROC = "<nfeProc xmlns=\"" + NS + "\" versao=\"4.00\">" + NFE
            + "<protNFe><infProt><cStat>100</cStat></infProt></protNFe></nfeProc>";

    private static Document ler(byte[] xml) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        return f.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
    }

    private static byte[] b(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void notaAutorizadaSegueComoVeio() {
        EnvelopeXml.Envelope e = EnvelopeXml.preparar(b(PROC), "nfe", "nota");
        assertArrayEquals(b(PROC), e.xml());
        assertNull(e.ajuste());
    }

    @Test
    void notaSemProtocoloViraNFeComNamespaceEAssinaturaPreservada() throws Exception {
        String semProt = "<nfeProc xmlns=\"" + NS + "\" versao=\"4.00\">" + NFE + "</nfeProc>";
        EnvelopeXml.Envelope e = EnvelopeXml.preparar(b(semProt), "nfe", "nota");
        Element raiz = ler(e.xml()).getDocumentElement();
        assertEquals("NFe", raiz.getLocalName());
        assertEquals(NS, raiz.getNamespaceURI());
        Element assinatura = (Element) raiz.getElementsByTagNameNS(DS, "Signature").item(0);
        assertNotNull(assinatura, "a assinatura mantém o namespace xmldsig");
        assertNotNull(e.ajuste());
    }

    @Test
    void nfeColadaSemNamespaceGanhaONamespace() throws Exception {
        EnvelopeXml.Envelope e = EnvelopeXml.preparar(b(NFE), "nfe", "nota");
        Element raiz = ler(e.xml()).getDocumentElement();
        assertEquals(NS, raiz.getNamespaceURI());
        assertEquals(NS, ((Element) raiz.getElementsByTagNameNS("*", "cProd").item(0)).getNamespaceURI());
    }

    @Test
    void grupoMontadoAPartirDaNotaInteira() throws Exception {
        EnvelopeXml.Envelope e = EnvelopeXml.preparar(b(PROC), "nfe", "grupo");
        Element inf = ler(e.xml()).getDocumentElement();
        assertEquals("infNFe", inf.getLocalName());
        assertEquals(NS, inf.getNamespaceURI());
        assertEquals("", inf.getAttribute("Id"), "o validador recusa o atributo Id no envelope do grupo");
        assertEquals(2, inf.getElementsByTagNameNS(NS, "det").getLength());
        assertEquals(0, inf.getElementsByTagNameNS(NS, "prod").getLength(), "só o grupo IBSCBS de cada item");
        assertEquals(0, inf.getElementsByTagNameNS(NS, "ICMS").getLength());
        assertEquals("2", ((Element) inf.getElementsByTagNameNS(NS, "det").item(1)).getAttribute("nItem"));
        assertEquals(1, inf.getElementsByTagNameNS(NS, "IBSCBSTot").getLength());
        assertEquals("200003", inf.getElementsByTagNameNS(NS, "cClassTrib").item(1).getTextContent(), "valores intactos");
        assertTrue(e.ajuste().contains("2 item(ns)"), e.ajuste());
    }

    @Test
    void soOsGruposIbsCbsColados() throws Exception {
        EnvelopeXml.Envelope e = EnvelopeXml.preparar(b("<x>" + GRUPO + GRUPO + "</x>"), "nfce", "grupo");
        Element inf = ler(e.xml()).getDocumentElement();
        assertEquals(2, inf.getElementsByTagNameNS(NS, "IBSCBS").getLength());
        assertEquals(1, inf.getElementsByTagNameNS(NS, "total").getLength());
        assertTrue(e.ajuste().contains("IBSCBSTot"), "avisa que o total da nota não veio (validados só os itens)");
    }

    @Test
    void outrosDocumentosEXmlMalformadoSeguemComoVieram() {
        assertArrayEquals(b(NFE), EnvelopeXml.preparar(b(NFE), "nfse", "grupo").xml());
        assertArrayEquals(b("<IBSCBS><CST>"), EnvelopeXml.preparar(b("<IBSCBS><CST>"), "nfe", "grupo").xml());
        byte[] xxe = b("<?xml version=\"1.0\"?><!DOCTYPE a [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><IBSCBS>&x;</IBSCBS>");
        assertArrayEquals(xxe, EnvelopeXml.preparar(xxe, "nfe", "grupo").xml(), "DTD recusado: nada é lido do disco");
    }
}
