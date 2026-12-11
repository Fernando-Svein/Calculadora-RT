package br.com.escritorio.hubfiscal.importacao;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import br.com.escritorio.hubfiscal.infra.Valores;

/**
 * Leitor de arquivos SPED: EFD ICMS/IPI e EFD Contribuições.
 * <p>
 * Registros usados:
 * <ul>
 * <li>0000 – contribuinte e período</li>
 * <li>0200 – cadastro de itens (código, descrição, NCM, tipo do item)</li>
 * <li>C100/C170 – documentos e itens de mercadorias (modelo, CFOP, valores)</li>
 * <li>A100/A170 – serviços (EFD Contribuições)</li>
 * <li>C400/C425 – itens de cupom fiscal (ECF)</li>
 * </ul>
 * No EFD ICMS/IPI, as saídas com NF-e própria normalmente não têm C170; para
 * elas o cadastro 0200 é a fonte principal (os XMLs complementam com os CFOPs).
 */
public final class SpedParser {

    /**
     * Resultado da leitura de um arquivo SPED.
     *
     * @param uf                UF do contribuinte (registro 0000)
     * @param municipio         código IBGE do município do contribuinte (registro 0000)
     * @param incidenciaPisCofins EFD Contribuições, registro 0110 (COD_INC_TRIB): 1 = não cumulativo, 2 = cumulativo,
     *                          3 = ambos; null quando o arquivo não informa
     * @param avisos            problemas do arquivo que o usuário precisa saber (incompleto, valores fora do leiaute)
     * @param saidasSemItens    notas de saída (C100, situação regular) sem itens C170 – comum na NF-e própria: o SPED
     *                          não diz o produto vendido, só o XML
     */
    public record ResultadoSped(String tipo, String nome, String cnpj, String dataInicial, String dataFinal,
            List<ItemFiscal> cadastro, List<ItemFiscal> movimentos, String uf, Integer municipio,
            String incidenciaPisCofins, List<String> avisos, List<SaidaSemItens> saidasSemItens) {

        public ResultadoSped(String tipo, String nome, String cnpj, String dataInicial, String dataFinal,
                List<ItemFiscal> cadastro, List<ItemFiscal> movimentos, String uf, Integer municipio,
                String incidenciaPisCofins, List<String> avisos) {
            this(tipo, nome, cnpj, dataInicial, dataFinal, cadastro, movimentos, uf, municipio, incidenciaPisCofins, avisos,
                    List.of());
        }
    }

    /** Nota de saída do SPED sem itens: número, chave da NF-e (pode faltar) e valor do documento. */
    public record SaidaSemItens(String numero, String chave, BigDecimal valor) {
    }

    /** Situações do C100 que são nota válida (regular, extemporânea, complementar, regime especial). */
    private static final java.util.Set<String> SITUACAO_REGULAR = java.util.Set.of("00", "01", "06", "07", "08");

    /**
     * CNPJ no registro 0000: numérico ou alfanumérico (IN RFB 2.229/2024, a partir de julho de 2026) – 12 posições de
     * letras maiúsculas ou dígitos e 2 dígitos verificadores.
     */
    public static final String CNPJ = "[0-9A-Z]{12}\\d{2}";

    /** Origem do arquivo, que pode ser aberta mais de uma vez (arquivo enviado, em disco, ou bytes já em memória). */
    @FunctionalInterface
    public interface Fonte {
        InputStream abrir() throws IOException;
    }

    private SpedParser() {
    }

    /** O conteúdo começa com o registro 0000 (ignorando BOM)? */
    public static boolean pareceSped(byte[] conteudo) {
        int i = 0;
        if (conteudo.length >= 3 && (conteudo[0] & 0xFF) == 0xEF && (conteudo[1] & 0xFF) == 0xBB) {
            i = 3;
        }
        return conteudo.length > i + 6 && conteudo[i] == '|' && new String(conteudo, i, 6, StandardCharsets.ISO_8859_1).equals("|0000|");
    }

    /**
     * UTF-8 quando o arquivo inteiro é UTF-8 válido; senão ISO-8859-1, a codificação padrão do SPED. A conferência
     * percorre o arquivo em blocos de 64 KB, sem guardá-lo na memória (o decodificador estrito do JDK recusa
     * sequências sobrelongas e surrogates).
     */
    static Charset codificacao(Fonte fonte) throws IOException {
        CharsetDecoder d = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        ByteBuffer bb = ByteBuffer.allocate(1 << 16);
        CharBuffer cb = CharBuffer.allocate(1 << 16);
        try (InputStream in = semBom(fonte.abrir())) {
            int n;
            while ((n = in.read(bb.array(), bb.position(), bb.remaining())) >= 0) {
                bb.position(bb.position() + n);
                bb.flip();
                if (decodificarBloco(d, bb, cb, false)) {
                    return StandardCharsets.ISO_8859_1;
                }
                bb.compact();
            }
            bb.flip();
            if (decodificarBloco(d, bb, cb, true) || d.flush(cb).isError()) {
                return StandardCharsets.ISO_8859_1;
            }
        } catch (CharacterCodingException e) {
            return StandardCharsets.ISO_8859_1;
        }
        return StandardCharsets.UTF_8;
    }

    /** Decodifica o que há no bloco; true se encontrou uma sequência inválida. */
    private static boolean decodificarBloco(CharsetDecoder d, ByteBuffer bb, CharBuffer cb, boolean fim) {
        while (true) {
            cb.clear();
            CoderResult r = d.decode(bb, cb, fim);
            if (r.isError()) {
                return true;
            }
            if (r.isUnderflow()) {
                return fim && bb.hasRemaining();
            }
        }
    }

    /** Pula o marcador de ordem de bytes (BOM) do UTF-8, se houver. */
    static InputStream semBom(InputStream in) throws IOException {
        BufferedInputStream b = new BufferedInputStream(in, 1 << 16);
        b.mark(3);
        byte[] c = b.readNBytes(3);
        if (!(c.length == 3 && (c[0] & 0xFF) == 0xEF && (c[1] & 0xFF) == 0xBB && (c[2] & 0xFF) == 0xBF)) {
            b.reset();
        }
        return b;
    }

    /** Registros lidos; os demais (C190, E110, ...) são pulados sem criar texto nem dividir campos. */
    private static final String[] REGISTROS_USADOS = { "|0000|", "|0110|", "|0200|", "|C100|", "|C170|", "|A100|", "|A170|",
            "|C400|", "|C405|", "|C425|" };

    private static boolean usado(String linha) {
        for (String r : REGISTROS_USADOS) {
            if (linha.startsWith(r)) {
                return true;
            }
        }
        return false;
    }

    /** Lê o arquivo já em memória (arquivo dentro de um ZIP, testes). */
    public static ResultadoSped ler(byte[] conteudo) {
        try {
            return ler(() -> new ByteArrayInputStream(conteudo));
        } catch (IOException e) {
            throw new UncheckedIOException(e); // não acontece com bytes em memória
        }
    }

    /**
     * Lê o arquivo: contribuinte, período, cadastro de itens (0200) e movimentos completados pelo cadastro.
     * <p>
     * Memória: o arquivo é lido em fluxo, linha a linha, sem guardar o conteúdo inteiro nem o texto decodificado
     * (antes, um SPED de 250 MB ocupava 2 × 250 MB só nessas cópias); textos que se repetem em milhões de linhas
     * (código do item, unidade, CFOP) são guardados uma vez só.
     */
    public static ResultadoSped ler(Fonte fonte) throws IOException {
        String tipo = "EFD";
        String nome = null;
        String cnpj = null;
        String dtIni = null;
        String dtFin = null;
        String uf = null;
        Integer municipio = null;
        String incidencia = null;

        Map<String, ItemFiscal> cadastro = new HashMap<>();
        List<ItemFiscal> ordemCadastro = new ArrayList<>();
        List<ItemFiscal> movimentos = new ArrayList<>();
        Integer modeloDocumento = null; // modelo do documento corrente (C100); A100 e C400 não têm modelo numérico
        String operacaoDocumento = null; // IND_OPER do documento corrente: 0 = entrada, 1 = saída
        String chaveDocumento = null; // chave da NF-e do C100 corrente (evita contar a nota duas vezes com o XML)
        SaidaSemItens saidaCorrente = null; // C100 de saída ainda sem C170
        List<SaidaSemItens> saidasSemItens = new ArrayList<>();

        Map<String, String> textos = new HashMap<>(); // uma instância por texto repetido (código, unidade, CFOP)
        int[] foraDoLeiaute = { 0 }; // valores com ponto decimal (o leiaute usa vírgula)
        boolean encerrado = false; // registro 9999 (último do arquivo) encontrado

        try (BufferedReader leitor = new BufferedReader(new InputStreamReader(semBom(fonte.abrir()), codificacao(fonte)),
                1 << 16)) {
            String linha;
            while ((linha = leitor.readLine()) != null) {
                if (linha.startsWith("|9999|")) {
                    encerrado = true;
                    continue;
                }
                if (linha.length() < 6 || !usado(linha)) {
                    continue;
                }
                String[] f = linha.split("\\|", -1);
                if (f.length < 3) {
                    continue;
                }
                if (saidaCorrente != null && !f[1].equals("C170")) {
                    // o C100 de saída terminou sem item (C170 vem logo depois do C100 e dos seus filhos C101–C116)
                    if (f[1].equals("C100") || f[1].equals("A100") || f[1].equals("C400") || f[1].equals("C405")
                            || f[1].equals("C425") || f[1].equals("A170")) {
                        saidasSemItens.add(saidaCorrente);
                        saidaCorrente = null;
                    }
                }
                switch (f[1]) {
                    case "0000" -> {
                        if (f.length > 9 && f[4].matches("\\d{8}") && f[7].matches(CNPJ)) {
                            tipo = "EFD ICMS/IPI";
                            dtIni = dataSped(f[4]);
                            dtFin = dataSped(f[5]);
                            nome = f[6];
                            cnpj = f[7];
                            uf = campo(f, 9);
                            municipio = Valores.inteiro(campo(f, 11));
                        } else if (f.length > 10) {
                            tipo = "EFD Contribuições";
                            dtIni = dataSped(f[6]);
                            dtFin = dataSped(f[7]);
                            nome = f[8];
                            cnpj = f[9];
                            uf = campo(f, 10);
                            municipio = Valores.inteiro(campo(f, 11));
                        }
                    }
                    case "0110" -> incidencia = campo(f, 2);
                    case "0200" -> {
                        ItemFiscal it = novoItem("0200", cnpj, nome, null);
                        it.codigo = unico(textos, campo(f, 2));
                        it.descricao = campo(f, 3);
                        it.unidade = unico(textos, campo(f, 6));
                        it.tipoItemSped = campo(f, 7);
                        it.ncm = somenteDigitos(campo(f, 8));
                        if (it.codigo != null) {
                            cadastro.put(it.codigo, it);
                            ordemCadastro.add(it);
                        }
                    }
                    case "C100" -> {
                        // |C100|IND_OPER|IND_EMIT|COD_PART|COD_MOD|COD_SIT|SER|NUM_DOC|CHV_NFE|...
                        modeloDocumento = Valores.inteiro(campo(f, 5));
                        operacaoDocumento = campo(f, 2);
                        chaveDocumento = campo(f, 9);
                        if ("1".equals(operacaoDocumento) && SITUACAO_REGULAR.contains(campo(f, 6))) {
                            saidaCorrente = new SaidaSemItens(campo(f, 8), chaveDocumento, decimalSped(campo(f, 12), new int[1]));
                        }
                    }
                    case "A100" -> {
                        // |A100|IND_OPER|...: 0 = serviço contratado (entrada), 1 = serviço prestado (saída)
                        modeloDocumento = null;
                        operacaoDocumento = campo(f, 2);
                        chaveDocumento = null;
                    }
                    case "C400", "C405" -> {
                        modeloDocumento = null;
                        operacaoDocumento = "1"; // cupom fiscal (ECF): venda
                        chaveDocumento = null;
                    }
                    case "C170" -> {
                        saidaCorrente = null; // a nota tem itens
                        ItemFiscal it = novoItem("C170", cnpj, nome, modeloDocumento);
                        it.numeroItem = Valores.inteiro(campo(f, 2));
                        it.codigo = unico(textos, campo(f, 3));
                        it.quantidade = decimalSped(campo(f, 5), foraDoLeiaute);
                        it.unidade = unico(textos, campo(f, 6));
                        it.valor = decimalSped(campo(f, 7), foraDoLeiaute);
                        it.desconto = decimalSped(campo(f, 8), foraDoLeiaute);
                        it.cfop = unico(textos, campo(f, 11));
                        it.saida = "1".equals(operacaoDocumento);
                        it.chave = chaveDocumento;
                        movimentos.add(it);
                    }
                    case "A170" -> {
                        ItemFiscal it = novoItem("A170", cnpj, nome, modeloDocumento);
                        it.numeroItem = Valores.inteiro(campo(f, 2));
                        it.codigo = unico(textos, campo(f, 3));
                        it.valor = decimalSped(campo(f, 5), foraDoLeiaute);
                        it.desconto = decimalSped(campo(f, 6), foraDoLeiaute);
                        it.saida = "1".equals(operacaoDocumento);
                        movimentos.add(it);
                    }
                    case "C425" -> {
                        ItemFiscal it = novoItem("C425", cnpj, nome, null);
                        it.codigo = unico(textos, campo(f, 2));
                        it.quantidade = decimalSped(campo(f, 3), foraDoLeiaute);
                        it.unidade = unico(textos, campo(f, 4));
                        it.valor = decimalSped(campo(f, 5), foraDoLeiaute);
                        it.saida = true;
                        movimentos.add(it);
                    }
                    default -> {
                        // demais registros não são usados
                    }
                }
            }
        }
        if (saidaCorrente != null) {
            saidasSemItens.add(saidaCorrente);
        }
        // completa os movimentos com os dados do cadastro e marca a origem (o tipo só é conhecido após o 0000)
        for (ItemFiscal m : movimentos) {
            ItemFiscal c = cadastro.get(m.codigo);
            if (c != null) {
                m.descricao = c.descricao;
                m.ncm = c.ncm;
                m.tipoItemSped = c.tipoItemSped;
            }
            m.origem = tipo;
        }
        for (ItemFiscal c : ordemCadastro) {
            c.origem = tipo;
        }
        if (uf != null && !uf.matches("[A-Za-z]{2}")) {
            uf = null;
        }
        List<String> avisos = new ArrayList<>();
        if (!encerrado) {
            avisos.add("arquivo incompleto: falta o registro 9999, que encerra o SPED. O arquivo pode ter sido cortado "
                    + "na cópia ou no envio; confira se todos os movimentos foram lidos.");
        }
        if (foraDoLeiaute[0] > 0) {
            avisos.add(foraDoLeiaute[0] + " valor(es) com ponto decimal foram desconsiderados: o leiaute do SPED usa "
                    + "vírgula (ex.: 100,50). Corrija o arquivo no sistema que o gerou e envie de novo.");
        }
        return new ResultadoSped(tipo, nome, cnpj, dtIni, dtFin, ordemCadastro, movimentos,
                uf == null ? null : uf.toUpperCase(), municipio, incidencia, avisos, saidasSemItens);
    }

    private static ItemFiscal novoItem(String registro, String cnpj, String nome, Integer modelo) {
        ItemFiscal it = ItemFiscal.semGrupos(); // o SPED não tem componentes de base nem grupo IBS/CBS
        it.registro = registro;
        it.donoCnpj = cnpj;
        it.donoNome = nome;
        it.modelo = modelo;
        return it;
    }

    static String campo(String[] f, int i) {
        if (i >= f.length) {
            return null;
        }
        String v = f[i].trim();
        return v.isEmpty() ? null : v;
    }

    /** Só os dígitos do texto (NCM/NBS com pontos), ou null se não houver nenhum. */
    static String somenteDigitos(String s) {
        if (s == null) {
            return null;
        }
        String d = s.replaceAll("\\D", "");
        return d.isEmpty() ? null : d;
    }

    /**
     * Valor no formato do SPED (vírgula decimal, ponto de milhar opcional): "1.234,56". Ponto sem vírgula ("100.50")
     * está fora do leiaute e é ambíguo (decimal ou milhar?): o valor é desconsiderado e contado em
     * {@code foraDoLeiaute} para avisar o usuário. Antes era lido como 10050, cem vezes maior, sem aviso.
     */
    static BigDecimal decimalSped(String s, int[] foraDoLeiaute) {
        if (s == null) {
            return null;
        }
        String v = s.trim();
        if (v.indexOf('.') >= 0 && v.indexOf(',') < 0) {
            foraDoLeiaute[0]++;
            return null;
        }
        try {
            return new BigDecimal(v.replace(".", "").replace(',', '.'));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Mesma instância para textos iguais (milhões de linhas repetem o mesmo código, unidade e CFOP). */
    private static String unico(Map<String, String> textos, String s) {
        return s == null ? null : textos.computeIfAbsent(s, k -> k);
    }

    /** ddMMaaaa → aaaa-MM-dd */
    static String dataSped(String s) {
        if (s == null || !s.matches("\\d{8}")) {
            return null;
        }
        return s.substring(4) + "-" + s.substring(2, 4) + "-" + s.substring(0, 2);
    }
}
