package br.com.escritorio.hubfiscal.seguranca;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import br.com.escritorio.hubfiscal.config.ErroHandler.ErroNegocio;
import br.com.escritorio.hubfiscal.infra.AlertaService;
import br.com.escritorio.hubfiscal.seguranca.Usuario.Perfil;

/** Regras de usuários: autenticação, bloqueio por tentativas, política de senha e administração. */
@Service
public class UsuarioService {

    private static final Logger log = LoggerFactory.getLogger(UsuarioService.class);

    /** Erros de senha do mesmo usuário no mesmo computador, em 15 minutos, antes do bloqueio temporário. */
    static final int MAX_TENTATIVAS = 5;
    static final Duration BLOQUEIO = Duration.ofMinutes(15);
    /**
     * Erros de senha de um usuário somando todos os computadores, em 15 minutos, que bloqueiam a conta: protege contra
     * tentativa distribuída, e fica bem acima do limite por computador para um atacante sozinho não conseguir travar
     * a conta de alguém (o bloqueio por usuário era só pelo login: 5 erros de qualquer lugar travavam a pessoa).
     */
    static final int MAX_FALHAS_CONTA = 30;

    private static final String ALFABETO_PROVISORIA = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final UsuarioRepositorio repo;
    private final PasswordEncoder encoder;
    /** Hash usado quando o login não existe, para o tempo de resposta não revelar se o usuário existe. */
    private final String hashFicticio;

    /** Erros dentro da janela de 15 minutos que começou em {@code inicio}; bloqueado até {@code bloqueadoAte}. */
    private record Falhas(int quantidade, Instant inicio, Instant bloqueadoAte) {
        boolean bloqueado(Instant agora) {
            return bloqueadoAte != null && agora.isBefore(bloqueadoAte);
        }

        boolean vencido(Instant agora) {
            return agora.isAfter(bloqueadoAte != null ? bloqueadoAte : inicio.plus(BLOQUEIO));
        }

        /** Mais um erro: renova a janela se a anterior venceu e bloqueia ao chegar no limite. */
        Falhas mais(Instant agora, int limite) {
            Falhas base = vencido(agora) ? new Falhas(0, agora, null) : this;
            int qtd = base.quantidade + 1;
            return new Falhas(qtd, base.inicio, qtd >= limite ? agora.plus(BLOQUEIO) : base.bloqueadoAte);
        }
    }

    /** Por "login|ip" (bloqueia o usuário naquele computador) e por login (bloqueia a conta toda). */
    private final Map<String, Falhas> falhas = new ConcurrentHashMap<>();
    private final Map<String, Falhas> falhasConta = new ConcurrentHashMap<>();

    /**
     * Limite por endereço IP, contra tentativas espalhadas por vários usuários (password spraying),
     * que o bloqueio por usuário não pega: 20 erros em 15 minutos bloqueiam o IP por 15 minutos.
     */
    static final int MAX_FALHAS_POR_IP = 20;
    private static final Duration JANELA_IP = Duration.ofMinutes(15);

    private record FalhasIp(int quantidade, Instant inicio, Instant bloqueadoAte) {
    }

    private final Map<String, FalhasIp> falhasPorIp = new ConcurrentHashMap<>();

    private Optional<Instant> ipBloqueado(String ip) {
        FalhasIp f = falhasPorIp.get(ip);
        return f != null && f.bloqueadoAte() != null && Instant.now().isBefore(f.bloqueadoAte())
                ? Optional.of(f.bloqueadoAte()) : Optional.empty();
    }

    private void registrarFalhaIp(String ip) {
        Instant agora = Instant.now();
        falhasPorIp.compute(ip, (k, f) -> {
            if (f == null || agora.isAfter(f.inicio().plus(JANELA_IP))) {
                return new FalhasIp(1, agora, null);
            }
            int qtd = f.quantidade() + 1;
            if (qtd >= MAX_FALHAS_POR_IP) {
                alertas.avisar("Computador bloqueado", "o endereço " + ip + " errou " + qtd + " logins em "
                        + JANELA_IP.toMinutes() + " minutos e foi bloqueado por " + JANELA_IP.toMinutes() + " minutos.");
                return new FalhasIp(qtd, f.inicio(), agora.plus(JANELA_IP));
            }
            return new FalhasIp(qtd, f.inicio(), f.bloqueadoAte());
        });
    }

    /** Libera o usuário em todos os computadores (reativado ou com senha redefinida pelo administrador). */
    private void desbloquear(String login) {
        falhas.keySet().removeIf(k -> k.startsWith(login + "|"));
        falhasConta.remove(login);
    }

    /** Remove contadores vencidos (evita que logins inventados façam os mapas crescerem sem limite). */
    @Scheduled(fixedDelay = 10 * 60 * 1000)
    public void limparContadores() {
        Instant agora = Instant.now();
        falhas.entrySet().removeIf(e -> e.getValue().vencido(agora));
        falhasConta.entrySet().removeIf(e -> e.getValue().vencido(agora));
        falhasPorIp.entrySet().removeIf(e -> {
            FalhasIp f = e.getValue();
            Instant fim = f.bloqueadoAte() != null ? f.bloqueadoAte() : f.inicio().plus(JANELA_IP);
            return agora.isAfter(fim);
        });
    }

    private final AlertaService alertas;

    public UsuarioService(UsuarioRepositorio repo, PasswordEncoder encoder, AlertaService alertas) {
        this.repo = repo;
        this.encoder = encoder;
        this.alertas = alertas;
        this.hashFicticio = encoder.encode("senha-ficticia-para-tempo-constante");
    }

    /** Resultado de uma tentativa de login. */
    public sealed interface ResultadoLogin {
        record Sucesso(Usuario usuario) implements ResultadoLogin {
        }

        record Falha(String mensagem, int status) implements ResultadoLogin {
        }
    }

    public ResultadoLogin autenticar(String loginInformado, String senha, String ip) {
        String login = normalizarLogin(loginInformado);
        if (login.isEmpty() || senha == null || senha.isEmpty()) {
            return new ResultadoLogin.Falha("Informe usuário e senha.", 400);
        }
        Optional<Instant> ipAte = ipBloqueado(ip);
        if (ipAte.isPresent()) {
            long min = Math.max(1, Duration.between(Instant.now(), ipAte.get()).toMinutes() + 1);
            return new ResultadoLogin.Falha("Muitas tentativas erradas a partir deste computador. Aguarde " + min + " minuto(s).", 429);
        }
        Instant agora = Instant.now();
        String chave = login + "|" + ip;
        for (Falhas f : new Falhas[] { falhas.get(chave), falhasConta.get(login) }) {
            if (f != null && f.bloqueado(agora)) {
                long min = Math.max(1, Duration.between(agora, f.bloqueadoAte()).toMinutes() + 1);
                log.warn("Login bloqueado (tentativas excedidas): {} de {}", login, ip);
                return new ResultadoLogin.Falha("Muitas tentativas erradas. Acesso bloqueado por " + min + " minuto(s).", 429);
            }
        }
        Optional<Usuario> u = repo.porLogin(login);
        boolean senhaOk = encoder.matches(senha, u.map(Usuario::senhaHash).orElse(hashFicticio));
        if (u.isEmpty() || !senhaOk) {
            Falhas nova = falhas.compute(chave, (k, f) -> (f == null ? new Falhas(0, agora, null) : f).mais(agora, MAX_TENTATIVAS));
            Falhas conta = falhasConta.compute(login, (k, f) -> (f == null ? new Falhas(0, agora, null) : f).mais(agora, MAX_FALHAS_CONTA));
            if (conta.bloqueado(agora) && conta.quantidade() == MAX_FALHAS_CONTA) {
                alertas.avisar("Conta bloqueada", "o usuário \"" + login + "\" teve " + MAX_FALHAS_CONTA
                        + " senhas erradas em " + BLOQUEIO.toMinutes() + " minutos, de vários computadores (último: " + ip + ").");
            }
            int qtd = nova.quantidade();
            registrarFalhaIp(ip);
            log.warn("Login recusado: {} de {} (tentativa {})", login, ip, qtd);
            int restantes = MAX_TENTATIVAS - qtd;
            return new ResultadoLogin.Falha(restantes > 0
                    ? "Usuário ou senha inválidos."
                    : "Usuário ou senha inválidos. Acesso bloqueado por " + BLOQUEIO.toMinutes() + " minutos.", 401);
        }
        if (!u.get().ativo()) {
            log.warn("Login de usuário desativado: {} de {}", login, ip);
            return new ResultadoLogin.Falha("Usuário desativado. Procure o administrador do hub.", 403);
        }
        falhas.remove(chave);
        repo.registrarAcesso(u.get().id());
        log.info("Login: {} de {}", login, ip);
        return new ResultadoLogin.Sucesso(repo.porId(u.get().id()).orElseThrow());
    }

    // ---------------------------------------------------------------- senhas

    static String normalizarLogin(String login) {
        return login == null ? "" : login.trim().toLowerCase();
    }

    /** Política: mínimo de 8 caracteres, com letras e números, diferente do login. */
    static void validarSenha(String senha, String login) {
        if (senha == null || senha.length() < 8) {
            throw new ErroNegocio("A senha deve ter pelo menos 8 caracteres.");
        }
        if (senha.length() > 72) {
            throw new ErroNegocio("A senha deve ter no máximo 72 caracteres.");
        }
        if (!senha.matches(".*\\p{L}.*") || !senha.matches(".*\\d.*")) {
            throw new ErroNegocio("A senha deve conter letras e números.");
        }
        if (login != null && senha.equalsIgnoreCase(login)) {
            throw new ErroNegocio("A senha não pode ser igual ao usuário.");
        }
    }

    static String gerarProvisoria() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 10; i++) {
            sb.append(ALFABETO_PROVISORIA.charAt(RANDOM.nextInt(ALFABETO_PROVISORIA.length())));
        }
        // garante letra e número
        return sb.append(RANDOM.nextInt(10)).toString();
    }

    public void trocarPropriaSenha(long id, String senhaAtual, String novaSenha) {
        Usuario u = repo.porId(id).orElseThrow(() -> new ErroNegocio("Usuário não encontrado."));
        if (senhaAtual == null || !encoder.matches(senhaAtual, u.senhaHash())) {
            throw new ErroNegocio("A senha atual está incorreta.");
        }
        validarSenha(novaSenha, u.login());
        if (encoder.matches(novaSenha, u.senhaHash())) {
            throw new ErroNegocio("A nova senha deve ser diferente da atual.");
        }
        repo.definirSenha(id, encoder.encode(novaSenha), false);
        log.info("Senha alterada pelo próprio usuário: {}", u.login());
    }

    // ---------------------------------------------------------------- primeiro acesso

    public boolean semUsuarios() {
        return repo.contar() == 0;
    }

    public synchronized Usuario criarPrimeiroAdmin(String login, String nome, String senha) {
        if (!semUsuarios()) {
            throw new ErroNegocio("O administrador inicial já foi criado.");
        }
        String l = validarLogin(login);
        validarSenha(senha, l);
        repo.inserir(l, validarNome(nome), encoder.encode(senha), Perfil.ADMIN, false, null);
        log.info("Administrador inicial criado: {}", l);
        return repo.porLogin(l).orElseThrow();
    }

    // ---------------------------------------------------------------- administração

    public List<Usuario> listar() {
        return repo.listar();
    }

    public Optional<Usuario> porId(long id) {
        return repo.porId(id);
    }

    /** Cria o usuário com senha provisória (troca obrigatória no primeiro acesso). Devolve a senha provisória. */
    public String criar(String login, String nome, Perfil perfil, java.util.Collection<String> permissoes, String admin) {
        String l = validarLogin(login);
        if (repo.porLogin(l).isPresent()) {
            throw new ErroNegocio("Já existe um usuário com o login '" + l + "'.");
        }
        String provisoria = gerarProvisoria();
        repo.inserir(l, validarNome(nome), encoder.encode(provisoria), perfil == null ? Perfil.USUARIO : perfil, true, validarPermissoes(permissoes));
        log.info("Usuário criado: {} ({}) por {}", l, perfil, admin);
        return provisoria;
    }

    public void atualizar(long id, String nome, Perfil perfil, boolean ativo, java.util.Collection<String> permissoes, long idAdmin) {
        Usuario u = repo.porId(id).orElseThrow(() -> new ErroNegocio("Usuário não encontrado."));
        if (id == idAdmin && (!ativo || perfil != Perfil.ADMIN)) {
            throw new ErroNegocio("Você não pode desativar nem retirar o perfil de administrador da sua própria conta.");
        }
        boolean deixaDeSerAdminAtivo = u.perfil() == Perfil.ADMIN && u.ativo() && (perfil != Perfil.ADMIN || !ativo);
        if (deixaDeSerAdminAtivo && repo.contarAdminsAtivos() <= 1) {
            throw new ErroNegocio("É preciso manter ao menos um administrador ativo.");
        }
        repo.atualizar(id, validarNome(nome), perfil, ativo, validarPermissoes(permissoes));
        if (ativo) {
            desbloquear(u.login());
        }
        log.info("Usuário alterado: {} -> perfil {}, ativo {}, ferramentas {}", u.login(), perfil, ativo, permissoes == null ? "todas" : permissoes);
    }

    public String redefinirSenha(long id, String admin) {
        Usuario u = repo.porId(id).orElseThrow(() -> new ErroNegocio("Usuário não encontrado."));
        String provisoria = gerarProvisoria();
        repo.definirSenha(id, encoder.encode(provisoria), true);
        desbloquear(u.login());
        log.info("Senha redefinida: {} por {}", u.login(), admin);
        return provisoria;
    }

    public void excluir(long id, long idAdmin) {
        Usuario u = repo.porId(id).orElseThrow(() -> new ErroNegocio("Usuário não encontrado."));
        if (id == idAdmin) {
            throw new ErroNegocio("Você não pode excluir a sua própria conta.");
        }
        if (u.perfil() == Perfil.ADMIN && u.ativo() && repo.contarAdminsAtivos() <= 1) {
            throw new ErroNegocio("É preciso manter ao menos um administrador ativo.");
        }
        repo.excluir(id);
        log.info("Usuário excluído: {}", u.login());
    }

    /**
     * Ferramentas liberadas: null = todas (inclui as que forem criadas no futuro).
     * Marcar todas também grava "todas". Ids desconhecidos são recusados.
     */
    private static java.util.Set<String> validarPermissoes(java.util.Collection<String> permissoes) {
        if (permissoes == null) {
            return null;
        }
        java.util.Set<String> s = new java.util.LinkedHashSet<>();
        for (String p : permissoes) {
            if (!Ferramentas.IDS.contains(p)) {
                throw new ErroNegocio("Ferramenta desconhecida: " + p);
            }
            s.add(p);
        }
        return s.containsAll(Ferramentas.IDS) ? null : s;
    }

    private static String validarLogin(String login) {
        String l = normalizarLogin(login);
        if (!l.matches("[a-z0-9._-]{3,40}")) {
            throw new ErroNegocio("Login inválido: use de 3 a 40 caracteres (letras sem acento, números, ponto, hífen ou sublinhado).");
        }
        return l;
    }

    private static String validarNome(String nome) {
        String n = nome == null ? "" : nome.trim();
        if (n.isEmpty() || n.length() > 100) {
            throw new ErroNegocio("Informe o nome (até 100 caracteres).");
        }
        return n;
    }
}
