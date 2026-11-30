package br.com.escritorio.hubfiscal.infra;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.function.Function;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import br.com.escritorio.hubfiscal.config.HubProperties;

/**
 * Limita quantos lotes rodam ao mesmo tempo ({@code hub.lotes-simultaneos}) e guarda o andamento de cada um.
 * <p>
 * Cada lote guarda na memória o que leu dos arquivos (SPED de centenas de MB): sem o limite, alguns envios grandes
 * simultâneos esgotavam a memória do hub e derrubavam o processamento de todos. Quem chega com as vagas
 * ocupadas espera na fila, e a tela mostra "Na fila". Além disso, só um lote GRANDE roda por vez
 * ({@link Andamento#consumir}): com dois SPEDs de 250 MB ao mesmo tempo, o hub de 2 GB caía (OutOfMemoryError).
 */
@Component
public class FilaLotes {

    /** Código que a tela gera para acompanhar o envio (UUID ou parecido). */
    private static final Pattern TAREFA = Pattern.compile("[A-Za-z0-9-]{8,64}");

    private final Semaphore vagas;
    /** Um lote grande por vez (ver {@link Andamento#consumir}). */
    private final Semaphore vagaGrande = new Semaphore(1, true);
    private final long limiteLoteGrande;
    private final Map<String, Andamento> andamentos = new ConcurrentHashMap<>();

    @Autowired // o outro construtor é para os testes
    public FilaLotes(HubProperties props) {
        this(props.lotesSimultaneos(), Runtime.getRuntime().maxMemory() / 40);
    }

    /**
     * @param limiteLoteGrande bytes de arquivo a partir dos quais o lote é "grande". Padrão: 1/40 da memória do hub
     *                         (51 MB com 2 GB): um lote lê até ~6× o tamanho dos arquivos na memória; com um grande
     *                         e um pequeno ao mesmo tempo, o total fica abaixo do limite.
     */
    FilaLotes(int simultaneos, long limiteLoteGrande) {
        this.vagas = new Semaphore(simultaneos, true);
        this.limiteLoteGrande = Math.max(limiteLoteGrande, 16L * 1024 * 1024);
    }

    long limiteLoteGrande() {
        return limiteLoteGrande;
    }

    /**
     * O lote passou do limite: espera a vaga de lote grande (a tela mostra "Na fila"). Enquanto espera, devolve a vaga
     * comum, para os lotes pequenos não ficarem parados atrás de dois grandes; quem segura a vaga grande nunca espera
     * outra coisa além da vaga comum que já tem, então não há espera circular.
     */
    void ocuparVagaGrande(Andamento a) {
        if (!vagaGrande.tryAcquire()) {
            String antes = (String) a.resumo().get("etapa");
            a.etapa("Na fila: outro lote com arquivos grandes está em processamento", 0);
            vagas.release();
            vagaGrande.acquireUninterruptibly();
            vagas.acquireUninterruptibly();
            a.etapa(antes, 0);
        }
        a.grande = true;
    }

    /**
     * Executa {@code trabalho} quando houver vaga. Com {@code tarefa}, o andamento fica disponível em
     * {@link #andamento} até o fim do processamento.
     */
    public <T> T executar(long usuario, String tarefa, Function<Andamento, T> trabalho) {
        Andamento a = new Andamento(this);
        String chave = tarefa != null && TAREFA.matcher(tarefa).matches() ? usuario + ":" + tarefa : null;
        if (chave != null) {
            andamentos.put(chave, a);
        }
        try {
            if (!vagas.tryAcquire()) {
                a.etapa("Na fila: aguardando outro processamento terminar", 0);
                vagas.acquireUninterruptibly();
            }
            try {
                return trabalho.apply(a);
            } finally {
                if (a.grande) {
                    vagaGrande.release();
                }
                vagas.release();
            }
        } finally {
            if (chave != null) {
                andamentos.remove(chave);
            }
        }
    }

    /** Andamento do lote {@code tarefa} do usuário (vazio se já terminou, se não existe ou se é de outro usuário). */
    public Optional<Map<String, Object>> andamento(long usuario, String tarefa) {
        return Optional.ofNullable(andamentos.get(usuario + ":" + tarefa)).map(Andamento::resumo);
    }
}
