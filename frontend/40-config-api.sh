#!/bin/sh
set -eu
# A URL de configuracao e publica, nao e uma credencial.
url="${API_URL:-http://localhost:8080}"
if ! printf '%s\n' "$url" | grep -Eq '^https?://[A-Za-z0-9.-]+(:[0-9]+)?/?$'; then
  echo 'API_URL deve ser a origem HTTP(S) do Gateway, sem caminho.' >&2
  exit 1
fi
printf "window.APP_CONFIG = { apiUrl: '%s' };\n" "${url%/}" > /usr/share/nginx/html/config.js
