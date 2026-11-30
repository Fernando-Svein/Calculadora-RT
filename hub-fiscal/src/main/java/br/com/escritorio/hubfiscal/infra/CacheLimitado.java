package br.com.escritorio.hubfiscal.infra;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * Cache em memória com número máximo de entradas: ao passar do limite, sai a usada há mais tempo (LRU).
 * <p>
 * Os caches eram mapas sem limite, limpos só quando a Receita publicava uma base nova: cada data diferente escolhida
 * numa consulta ou num lote guardava de novo a tabela inteira de classificações (~0,5 MB por data; 365 datas = 180 MB)
 * e cada código de NCM digitado ficava guardado para sempre. Com o limite, a memória fica estável.
 * <p>
 * Thread-safe. O cálculo de um valor ausente roda fora da trava (pode consultar a calculadora): duas threads que
 * pedem a mesma chave ao mesmo tempo podem calcular duas vezes, o que é inofensivo.
 */
public final class CacheLimitado<K, V> {

    private final int maximo;
    private final LinkedHashMap<K, V> mapa;

    public CacheLimitado(int maximo) {
        this.maximo = maximo;
        this.mapa = new LinkedHashMap<>(16, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> maisAntiga) {
                return size() > CacheLimitado.this.maximo;
            }
        };
    }

    public synchronized V get(K chave) {
        return mapa.get(chave);
    }

    public synchronized void put(K chave, V valor) {
        if (valor != null) {
            mapa.put(chave, valor);
        }
    }

    /** Valor guardado, ou calculado e guardado (valores nulos não são guardados). */
    public V computeIfAbsent(K chave, Function<? super K, ? extends V> calcular) {
        V v = get(chave);
        if (v != null) {
            return v;
        }
        V novo = calcular.apply(chave);
        put(chave, novo);
        return novo;
    }

    public synchronized void clear() {
        mapa.clear();
    }

    public synchronized int size() {
        return mapa.size();
    }
}
