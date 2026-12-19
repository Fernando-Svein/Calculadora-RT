package br.com.escritorio.hubfiscal.estudo;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Repository;

import br.com.escritorio.hubfiscal.config.HubProperties;

/**
 * Histórico dos estudos concluídos (projeção do Simulador Regime Regular), no mesmo arquivo SQLite do cadastro de
 * empresas (pasta dados/, que entra no backup diário). O estudo fica ligado à raiz do CNPJ (matriz e filiais): o
 * cadastro de qualquer estabelecimento da empresa mostra o histórico dela. Excluir a empresa do cadastro não apaga os
 * estudos.
 */
@Repository
public class EstudoRepositorio {

    /** Situação do estudo no histórico. */
    public enum Status {
        /** Concluído com o cálculo: o PDF do estudo fica guardado. */
        CONCLUIDO,
        /** Concluído antes do cálculo (só a leitura dos arquivos): não há PDF. */
        SEM_CALCULO
    }

    /** Linha do histórico (sem o PDF, que só é lido no download). */
    public record Estudo(long id, String cnpj, String empresa, String concluidoEm, String usuario, Status status,
            String periodo, String cenario, BigDecimal cargaAtual, BigDecimal cargaCenario, int arquivos, boolean temPdf) {
    }

    private final String url;

    public EstudoRepositorio(HubProperties props) {
        Path arquivo = Path.of(props.bancoEmpresas()).toAbsolutePath().normalize();
        try {
            Files.createDirectories(arquivo.getParent());
        } catch (Exception e) {
            throw new IllegalStateException("Não foi possível criar a pasta do banco de empresas: " + arquivo.getParent(), e);
        }
        this.url = "jdbc:sqlite:" + arquivo;
        executar("""
                CREATE TABLE IF NOT EXISTS estudo (
                  id            INTEGER PRIMARY KEY AUTOINCREMENT,
                  chave         TEXT NOT NULL UNIQUE,
                  cnpj          TEXT NOT NULL,
                  raiz          TEXT NOT NULL,
                  empresa       TEXT,
                  concluido_em  TEXT NOT NULL,
                  usuario       TEXT,
                  status        TEXT NOT NULL,
                  periodo       TEXT,
                  cenario       TEXT,
                  carga_atual   TEXT,
                  carga_cenario TEXT,
                  arquivos      INTEGER NOT NULL DEFAULT 0,
                  pdf           BLOB
                )""");
        executar("CREATE INDEX IF NOT EXISTS estudo_raiz ON estudo (raiz)");
    }

    private Connection conectar() throws SQLException {
        // dois usuários gravando ao mesmo tempo: espera até 5 s pela trava do arquivo em vez de falhar na hora
        // com "database is locked" (o SQLite libera a trava em milissegundos)
        java.util.Properties p = new java.util.Properties();
        p.setProperty("busy_timeout", "5000");
        return DriverManager.getConnection(url, p);
    }

    private void executar(String sql, Object... params) {
        try (Connection c = conectar(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Erro no histórico de estudos: " + e.getMessage(), e);
        }
    }

    private static final String COLUNAS = """
            id, cnpj, empresa, concluido_em, usuario, status, periodo, cenario, carga_atual, carga_cenario, arquivos,
            pdf IS NOT NULL AS tem_pdf""";

    private List<Estudo> consultar(String sql, Object... params) {
        try (Connection c = conectar(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            List<Estudo> lista = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    lista.add(new Estudo(rs.getLong("id"), rs.getString("cnpj"), rs.getString("empresa"), rs.getString("concluido_em"),
                            rs.getString("usuario"), Status.valueOf(rs.getString("status")), rs.getString("periodo"),
                            rs.getString("cenario"), decimal(rs.getString("carga_atual")), decimal(rs.getString("carga_cenario")),
                            rs.getInt("arquivos"), rs.getInt("tem_pdf") == 1));
                }
            }
            return lista;
        } catch (SQLException e) {
            throw new IllegalStateException("Erro no histórico de estudos: " + e.getMessage(), e);
        }
    }

    private static BigDecimal decimal(String s) {
        return s == null ? null : new BigDecimal(s);
    }

    /**
     * Grava o estudo concluído. {@code chave} identifica a leitura dos arquivos: concluir a mesma leitura de novo (dois
     * cliques, duas abas) não cria outro registro e devolve o que já existe.
     */
    public Estudo registrar(String chave, String cnpj, String empresa, String usuario, Status status, String periodo,
            String cenario, BigDecimal cargaAtual, BigDecimal cargaCenario, int arquivos, byte[] pdf) {
        executar("""
                INSERT OR IGNORE INTO estudo (chave, cnpj, raiz, empresa, concluido_em, usuario, status, periodo, cenario,
                  carga_atual, carga_cenario, arquivos, pdf) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                chave, cnpj, cnpj.substring(0, 8), empresa, LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS).toString(), usuario,
                status.name(), periodo, cenario, cargaAtual == null ? null : cargaAtual.toPlainString(),
                cargaCenario == null ? null : cargaCenario.toPlainString(), arquivos, pdf);
        return consultar("SELECT " + COLUNAS + " FROM estudo WHERE chave = ?", chave).get(0);
    }

    /** Estudos da empresa (raiz do CNPJ: matriz e filiais), do mais recente para o mais antigo. */
    public List<Estudo> daEmpresa(String cnpj) {
        return consultar("SELECT " + COLUNAS + " FROM estudo WHERE raiz = ? ORDER BY concluido_em DESC, id DESC", cnpj.substring(0, 8));
    }

    /** Estudo já concluído a partir desta leitura dos arquivos (id da importação), se houver. */
    public Optional<Estudo> porChave(String chave) {
        return consultar("SELECT " + COLUNAS + " FROM estudo WHERE chave = ?", chave).stream().findFirst();
    }

    public Optional<Estudo> porId(long id) {
        return consultar("SELECT " + COLUNAS + " FROM estudo WHERE id = ?", id).stream().findFirst();
    }

    /** PDF guardado do estudo (vazio se o estudo não existe ou foi concluído sem cálculo). */
    public Optional<byte[]> pdf(long id) {
        try (Connection c = conectar(); PreparedStatement ps = c.prepareStatement("SELECT pdf FROM estudo WHERE id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.ofNullable(rs.getBytes(1)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Erro no histórico de estudos: " + e.getMessage(), e);
        }
    }
}
