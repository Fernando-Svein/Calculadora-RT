package br.com.escritorio.hubfiscal.estudo;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import br.com.escritorio.hubfiscal.config.ErroHandler.ErroNegocio;
import br.com.escritorio.hubfiscal.empresa.EmpresaService;
import br.com.escritorio.hubfiscal.estudo.EstudoRepositorio.Estudo;
import br.com.escritorio.hubfiscal.estudo.EstudoRepositorio.Status;
import br.com.escritorio.hubfiscal.projecao.DadosProjecao;
import br.com.escritorio.hubfiscal.projecao.ResultadoProjecao;
import br.com.escritorio.hubfiscal.relatorio.EstudoPdf;

/**
 * Conclusão do estudo: o que estava na tela de trabalho (leitura dos arquivos e, se houver, o cálculo) vai para o
 * histórico da empresa, com o PDF do estudo quando ele foi calculado. Depois disso a tela fica limpa para o próximo.
 */
@Service
public class EstudoService {

    private static final Logger log = LoggerFactory.getLogger(EstudoService.class);

    private final EstudoRepositorio repo;

    public EstudoService(EstudoRepositorio repo) {
        this.repo = repo;
    }

    /**
     * @param d         leitura dos arquivos (a chave do histórico é o id dela)
     * @param r         cálculo dessa leitura, ou null se o estudo foi concluído antes de calcular
     * @param cenarioId cenário aberto na tela (o do PDF); null = o principal
     */
    public Estudo concluir(DadosProjecao d, ResultadoProjecao r, String cenarioId, byte[] logo, String usuario) {
        String cnpj = EmpresaService.normalizarCnpj(d.empresaCnpj);
        if (cnpj == null || cnpj.length() != 14) {
            throw new ErroNegocio("Os arquivos não identificam o CNPJ da empresa: o estudo não pode ir para o histórico. "
                    + "Limpe a tela e envie também um SPED ou XML da empresa.");
        }
        if (r != null && (r.dadosId == null || !r.dadosId.equals(d.id))) {
            throw new ErroNegocio("O cálculo informado não é desta leitura dos arquivos. Recarregue a página e conclua de novo.");
        }
        int arquivos = d.arquivos.size();
        if (r == null || r.cenarios.isEmpty()) {
            return repo.registrar(d.id, cnpj, d.empresaNome, usuario, Status.SEM_CALCULO, null, null, null, null, arquivos, null);
        }
        ResultadoProjecao doCenario = r.apenas(cenarioId);
        ResultadoProjecao.Cenario c = escolhido(doCenario.cenarios, cenarioId);
        byte[] pdf = EstudoPdf.gerar(doCenario, c.id, logo, usuario);
        Estudo e = repo.registrar(d.id, cnpj, d.empresaNome, usuario, Status.CONCLUIDO, r.periodoOrigem, c.rotulo,
                c.total.cargaAtual, c.total.cargaCenario, arquivos, pdf);
        log.info("Estudo concluído e arquivado: {} (id {})", EmpresaService.formatarCnpj(cnpj), e.id());
        return e;
    }

    /** O mesmo cenário que o PDF usa: o pedido; senão o de 2027+; senão o primeiro. */
    private static ResultadoProjecao.Cenario escolhido(List<ResultadoProjecao.Cenario> cenarios, String id) {
        return cenarios.stream().filter(x -> x.id != null && x.id.equals(id)).findFirst()
                .orElse(cenarios.stream().filter(x -> x.substituiPisCofins).findFirst().orElse(cenarios.get(0)));
    }

    /** Estudo já arquivado desta leitura (concluir de novo, em outra aba ou com clique repetido, não é erro). */
    public java.util.Optional<Estudo> jaConcluido(String idLeitura) {
        return idLeitura == null ? java.util.Optional.empty() : repo.porChave(idLeitura);
    }

    public List<Estudo> daEmpresa(String cnpj) {
        String c = EmpresaService.normalizarCnpj(cnpj);
        if (c == null || c.length() != 14) {
            throw new ErroNegocio("CNPJ inválido: informe os 14 caracteres.");
        }
        return repo.daEmpresa(c);
    }

    /** PDF do estudo; erro claro quando o estudo não existe ou foi concluído sem cálculo. */
    public byte[] pdf(long id) {
        Estudo e = repo.porId(id).orElseThrow(() -> new ErroNegocio("Estudo não encontrado no histórico."));
        if (!e.temPdf()) {
            throw new ErroNegocio("Este estudo foi concluído sem cálculo: não há PDF gerado.");
        }
        return repo.pdf(id).orElseThrow(() -> new ErroNegocio("Estudo não encontrado no histórico."));
    }

    public Estudo obter(long id) {
        return repo.porId(id).orElseThrow(() -> new ErroNegocio("Estudo não encontrado no histórico."));
    }
}
