package br.com.escritorio.hubfiscal.sistema;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Endereço público para monitores de disponibilidade (UptimeRobot, Uptime Kuma...): responde 200 enquanto o hub está
 * no ar. Não exige login e não devolve nenhuma informação além disso (a situação detalhada fica em /hub/status).
 */
@RestController
public class SaudeController {

    @GetMapping("/saude")
    public Map<String, String> saude() {
        return Map.of("status", "ok");
    }
}
