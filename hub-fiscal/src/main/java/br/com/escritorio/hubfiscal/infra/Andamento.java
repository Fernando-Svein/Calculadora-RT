package br.com.escritorio.hubfiscal.infra;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Andamento de um processamento em lote (etapa atual e quantos itens dela já terminaram). A tela consulta
 * enquanto espera a resposta do envio; os serviços só avisam o que estão fazendo, sem saber quem acompanha.
 */
public final class Andamento {

    private volatile String etapa = "Preparando";
    private volatile int total;
    private final AtomicInteger feitos = new AtomicInteger();

    /** Fila que controla a memória deste lote (null fora da fila: testes e usos diretos). */
    private final FilaLotes fila;
    /** Bytes de arquivos lidos até agora por este lote. */
    private long lidos;
    /** Este lote passou do limite e segura a vaga de "lote grande" (liberada pela fila no fim). */
    boolean grande;

    public Andamento() {
        this(null);
    }

    Andamento(FilaLotes fila) {
        this.fila = fila;
    }

    /**
     * Avisa que o lote vai ler mais {@code bytes} de arquivo (chamado ANTES de carregar os dados na memória). Ao
     * passar do limite de lote grande, espera, se for o caso, outro lote grande terminar: dois arquivos grandes ao
     * mesmo tempo esgotavam a memória do hub e o derrubavam para todos.
     */
    public void consumir(long bytes) {
        lidos += Math.max(bytes, 0);
        if (fila != null && !grande && lidos > fila.limiteLoteGrande()) {
            fila.ocuparVagaGrande(this);
        }
    }

    /** Começa uma etapa com {@code total} itens (0 quando não há contagem, ex.: leitura dos arquivos). */
    public void etapa(String descricao, int total) {
        this.feitos.set(0);
        this.total = Math.max(total, 0);
        this.etapa = descricao;
    }

    /** Mais um item da etapa atual concluído (chamado das threads do processamento). */
    public void avancar() {
        feitos.incrementAndGet();
    }

    public Map<String, Object> resumo() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("etapa", etapa);
        m.put("feitos", Math.min(feitos.get(), total));
        m.put("total", total);
        return m;
    }
}
