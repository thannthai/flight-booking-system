#!/bin/sh
set -eu

config=/etc/nginx/conf.d/default.conf
if grep -qF 'proxy_pass http://skyway_backends;' "$config"; then
    exit 0
fi

grep -qF 'proxy_pass http://backend:8080;' "$config"
grep -qF 'proxy_next_upstream off;' "$config"

# Keep the base server block. No URI suffix preserves the original path and query.
# Without non_idempotent, nginx can retry a POST only before sending it upstream.
sed -i \
    -e 's|proxy_pass http://backend:8080;|proxy_pass http://skyway_backends;|' \
    -e 's|proxy_next_upstream off;|proxy_connect_timeout 1s;\n        proxy_next_upstream error timeout;\n        proxy_next_upstream_tries 2;\n        include /etc/nginx/scale-verification/*.conf;|' \
    "$config"
