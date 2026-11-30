package br.com.escritorio.hubfiscal.xml;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

import org.w3c.dom.Attr;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * Prepara o XML informado pelo usuário no formato que o validador oficial da calculadora exige (NF-e e NFC-e).
 * <p>
 * Formatos aceitos pelo validador (conferidos com notas reais):
 * <ul>
 * <li>"nota": a nota autorizada inteira ({@code nfeProc} com {@code protNFe}) ou o grupo {@code NFe} com o namespace
 * do leiaute. Um {@code NFe} recortado do arquivo perde o namespace (declarado no {@code nfeProc}) e era recusado com
 * "Cannot find the declaration of element 'NFe'"; um {@code nfeProc} sem protocolo também.</li>
 * <li>"grupo": {@code infNFe} (sem {@code Id}) › {@code det nItem} › {@code imposto} › {@code IBSCBS} de cada item e
 * {@code total} › {@code IBSCBSTot}. A tela sugeria colar só o {@code infNFe}, formato que nunca era aceito.</li>
 * </ul>
 * Aqui o hub monta esse envelope a partir do que foi colado (nota inteira, {@code NFe}, {@code infNFe}, itens ou só os
 * grupos {@code IBSCBS}); os valores não são alterados. Demais documentos (NFS-e, CT-e...) seguem como foram enviados.
 */
public final class EnvelopeXml {

    static final String NS = "http://www.portalfiscal.inf.br/nfe";
    private static final Set<String> TIPOS_NFE = Set.of("nfe", "nfce");

    /** XML a enviar ao validador e, quando o hub montou o envelope, a explicação para o usuário. */
    public record Envelope(byte[] xml, String ajuste) {
    }

    private EnvelopeXml() {
    }

    public static Envelope preparar(byte[] xml, String tipo, String subtipo) {
        if (tipo == null || !TIPOS_NFE.contains(tipo.toLowerCase(Locale.ROOT))) {
            return new Envelope(xml, null);
        }
        Document doc;
        try {
            doc = leitor().parse(new ByteArrayInputStream(xml));
        } catch (Exception e) {
            return new Envelope(xml, null); // malformado: o validador oficial aponta linha e coluna
        }
        Element raiz = doc.getDocumentElement();
        return "grupo".equalsIgnoreCase(subtipo) ? grupo(xml, raiz) : nota(xml, raiz);
    }

    private static Envelope nota(byte[] original, Element raiz) {
        if ("nfeProc".equals(raiz.getLocalName()) && !elementos(raiz, "protNFe").isEmpty()) {
            return new Envelope(original, null);
        }
        List<Element> nfe = elementos(raiz, "NFe");
        Element alvo = "NFe".equals(raiz.getLocalName()) ? raiz : nfe.isEmpty() ? null : nfe.get(0);
        if (alvo == null || (alvo == raiz && NS.equals(raiz.getNamespaceURI()))) {
            return new Envelope(original, null);
        }
        Document novo = novoDocumento();
        novo.appendChild(copiar(alvo, novo));
        return new Envelope(escrever(novo), alvo == raiz
                ? "O hub incluiu o namespace do leiaute (xmlns) no grupo NFe colado, como no arquivo original."
                : "Validado o grupo NFe da nota. A nota completa (nfeProc) só é aceita com o protocolo de autorização "
                        + "(protNFe); o conteúdo da nota foi validado por inteiro.");
    }

    private static Envelope grupo(byte[] original, Element raiz) {
        Document novo = novoDocumento();
        Element inf = novo.createElementNS(NS, "infNFe");
        novo.appendChild(inf);
        int itens = 0;
        List<Element> dets = elementos(raiz, "det");
        if (!dets.isEmpty()) {
            for (Element det : dets) {
                List<Element> g = elementos(det, "IBSCBS");
                if (!g.isEmpty()) {
                    itens++;
                    String n = det.getAttribute("nItem");
                    inf.appendChild(item(novo, n == null || n.isBlank() ? String.valueOf(itens) : n, g.get(0)));
                }
            }
        } else {
            for (Element g : elementos(raiz, "IBSCBS")) {
                itens++;
                inf.appendChild(item(novo, String.valueOf(itens), g));
            }
        }
        if (itens == 0) {
            return new Envelope(original, null); // sem grupo IBSCBS: o validador explica o que falta
        }
        Element total = novo.createElementNS(NS, "total");
        inf.appendChild(total);
        List<Element> tot = elementos(raiz, "IBSCBSTot");
        if (!tot.isEmpty()) {
            total.appendChild(copiar(tot.get(0), novo));
        }
        return new Envelope(escrever(novo), "O hub montou o envelope que o validador oficial exige para o grupo "
                + "(infNFe › det › imposto › IBSCBS e total › IBSCBSTot) com " + itens + " item(ns) do XML informado"
                + (tot.isEmpty() ? "; o XML não traz o total da nota (IBSCBSTot): foram validados só os grupos dos itens." : "."));
    }

    private static Element item(Document doc, String nItem, Element ibscbs) {
        Element det = doc.createElementNS(NS, "det");
        det.setAttribute("nItem", nItem);
        Element imposto = doc.createElementNS(NS, "imposto");
        det.appendChild(imposto);
        imposto.appendChild(copiar(ibscbs, doc));
        return det;
    }

    /**
     * Cópia do elemento: sem namespace (trecho colado sem o xmlns) vai para o namespace do leiaute; com outro
     * namespace (ex.: a assinatura digital, em xmldsig) mantém o seu.
     */
    private static Element copiar(Element origem, Document destino) {
        String ns = origem.getNamespaceURI() == null ? NS : origem.getNamespaceURI();
        Element e = destino.createElementNS(ns, origem.getLocalName() != null ? origem.getLocalName() : origem.getNodeName());
        NamedNodeMap atributos = origem.getAttributes();
        for (int i = 0; i < atributos.getLength(); i++) {
            Attr a = (Attr) atributos.item(i);
            String nome = a.getName();
            if (!nome.equals("xmlns") && !nome.startsWith("xmlns:")) {
                e.setAttribute(a.getLocalName() != null ? a.getLocalName() : nome, a.getValue());
            }
        }
        NodeList filhos = origem.getChildNodes();
        for (int i = 0; i < filhos.getLength(); i++) {
            Node f = filhos.item(i);
            if (f instanceof Element fe) {
                e.appendChild(copiar(fe, destino));
            } else if (f.getNodeType() == Node.TEXT_NODE || f.getNodeType() == Node.CDATA_SECTION_NODE) {
                e.appendChild(destino.createTextNode(f.getNodeValue()));
            }
        }
        return e;
    }

    /** Descendentes (qualquer nível, inclusive o próprio) com o nome local informado, em ordem do documento. */
    private static List<Element> elementos(Element pai, String nome) {
        List<Element> r = new ArrayList<>();
        if (nome.equals(pai.getLocalName())) {
            r.add(pai);
            return r;
        }
        NodeList l = pai.getElementsByTagNameNS("*", nome);
        for (int i = 0; i < l.getLength(); i++) {
            r.add((Element) l.item(i));
        }
        return r;
    }

    /** Leitor sem DTD nem entidades externas (proteção contra XXE), como nos lotes. */
    private static javax.xml.parsers.DocumentBuilder leitor() throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        f.setFeature("http://xml.org/sax/features/external-general-entities", false);
        f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        f.setXIncludeAware(false);
        f.setExpandEntityReferences(false);
        return f.newDocumentBuilder();
    }

    private static Document novoDocumento() {
        try {
            return leitor().newDocument();
        } catch (Exception e) {
            throw new IllegalStateException("Leitor de XML indisponível", e);
        }
    }

    private static byte[] escrever(Document doc) {
        try {
            TransformerFactory tf = TransformerFactory.newInstance();
            tf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            tf.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            tf.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
            Transformer t = tf.newTransformer();
            t.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes");
            t.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            t.transform(new DOMSource(doc), new StreamResult(out));
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("Não foi possível montar o XML", e);
        }
    }
}
