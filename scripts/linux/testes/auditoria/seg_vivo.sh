#!/usr/bin/env bash
# Evidências dinâmicas da revisão de segurança (só leitura) contra uma cópia de TESTE do hub.
# Uso: bash seg_vivo.sh <url> <usuario admin> <senha>
B=${1:?informe a URL do hub de teste}
USR=${2:?informe o usuário administrador}
SEN=${3:?informe a senha}
T=$(mktemp -d)
echo "== 1. HTTP sem redirecionamento para HTTPS"
curl -s -o /dev/null -D - "$B/login.html" | grep -iE "^HTTP|^location|^strict-transport" ; echo "(sem Location = não redireciona; sem Strict-Transport-Security)"
ss -ltn 2>/dev/null | grep -E ":443 " | head -2
echo "== 2. CORS: pedido de outra origem"
curl -s -o /dev/null -D - -X OPTIONS -H "Origin: https://site-malicioso.example" -H "Access-Control-Request-Method: POST" "$B/auth/login" | grep -iE "^HTTP|access-control"
curl -s -o /dev/null -D - -H "Origin: https://site-malicioso.example" "$B/auth/csrf" | grep -iE "^HTTP|access-control"
echo "== 4. Cookies"
curl -s -c "$T/c" -D "$T/h" "$B/auth/csrf" >/dev/null; grep -i "^set-cookie" "$T/h"
X=$(awk '$6=="XSRF-TOKEN"{print $7}' "$T/c")
curl -s -b "$T/c" -c "$T/c" -D "$T/h2" -H "X-XSRF-TOKEN: $X" -H 'Content-Type: application/json' -d "{\"usuario\":\"$USR\",\"senha\":\"$SEN\"}" "$B/auth/login" -o /dev/null
grep -i "^set-cookie" "$T/h2"
echo "== 14. Cabeçalhos de segurança (página e API)"
curl -s -o /dev/null -D - -b "$T/c" "$B/" | grep -iE "content-security|x-frame|x-content-type|referrer-policy|strict-transport|permissions-policy|cache-control|x-xss"
curl -s -o /dev/null -D - -b "$T/c" "$B/hub/empresas" | grep -iE "x-content-type|cache-control|content-type"
echo "== 13. CSRF: POST autenticado sem o token"
curl -s -b "$T/c" -H 'Content-Type: application/json' -d '{}' -w " -> HTTP %{http_code}\n" "$B/admin/usuarios"
echo "== 7. Logout invalida a sessão"
cp "$T/c" "$T/antiga"
curl -s -b "$T/c" -c "$T/c" -H "X-XSRF-TOKEN: $(awk '$6=="XSRF-TOKEN"{print $7}' "$T/c")" -X POST -o /dev/null -w "logout HTTP %{http_code}\n" "$B/auth/logout"
curl -s -b "$T/antiga" -o /dev/null -w "cookie antigo depois do logout: HTTP %{http_code}\n" "$B/hub/empresas"
echo "== 16. Erros: 404, 405, 415, corpo inválido, caminho estranho"
curl -s -b "$T/c" "$B/nao-existe" -w " -> %{http_code}\n" | head -c 300; echo
curl -s "$B/error" -w " -> %{http_code}\n" | head -c 300; echo
curl -s -X DELETE "$B/auth/login" -w " -> %{http_code}\n" | head -c 300; echo
curl -s "$B/..%2f..%2fetc%2fpasswd" -w " -> %{http_code}\n" | head -c 200; echo
curl -s "$B/hub/../../etc/passwd" --path-as-is -w " -> %{http_code}\n" | head -c 200; echo
echo "== 15. Upload: tamanho máximo (multipart) – 310 MB num arquivo"
head -c 310000000 /dev/zero > "$T/g.bin"
curl -s -c "$T/c3" "$B/auth/csrf" >/dev/null; X3=$(awk '$6=="XSRF-TOKEN"{print $7}' "$T/c3")
curl -s -b "$T/c3" -c "$T/c3" -H "X-XSRF-TOKEN: $X3" -H 'Content-Type: application/json' -d "{\"usuario\":\"$USR\",\"senha\":\"$SEN\"}" "$B/auth/login" -o /dev/null
X3=$(awk '$6=="XSRF-TOKEN"{print $7}' "$T/c3")
curl -s -b "$T/c3" -H "X-XSRF-TOKEN: $X3" -F "arquivos=@$T/g.bin;filename=g.xml" "$B/hub/lote/classificacao" -w " -> %{http_code}\n" | head -c 300; echo
echo "== 15b. Logo: SVG e arquivo falso"
printf '<svg xmlns="http://www.w3.org/2000/svg"><script>alert(1)</script></svg>' > "$T/l.svg"
curl -s -b "$T/c3" -H "X-XSRF-TOKEN: $X3" -F "arquivo=@$T/l.svg;type=image/png;filename=l.png" "$B/admin/marca/logo" -w " -> %{http_code}\n" | head -c 300; echo
echo "== Endpoints públicos sem login"
for p in /saude /auth/estado /marca /marca/logo /hub/status /hub/empresas /admin/usuarios /proxy/rg/calculadora/dados-abertos/versao /actuator /actuator/health /h2-console /swagger-ui.html /v3/api-docs; do
  printf "%-45s %s\n" "$p" "$(curl -s -o /dev/null -w '%{http_code}' "$B$p")"
done
rm -rf "$T"
