#!/bin/sh
set -eu

cd "$(dirname "$0")/.."
umask 077
env_dir=.env.compose

if [ -f "$env_dir/backend.env" ] && [ -f "$env_dir/postgres.env" ]; then
    printf '%s\n' 'Using the existing .env.compose files.'
    exit 0
fi

db_password=$(openssl rand -hex 32)
jwt_secret=$(openssl rand -base64 32)
demo_password=$(openssl rand -hex 24)

if ! mkdir "$env_dir"; then
    printf '%s\n' 'Could not create .env.compose. Check for an incomplete local setup.' >&2
    exit 1
fi

cat > "$env_dir/postgres.env" <<EOF_POSTGRES
POSTGRES_PASSWORD=$db_password
EOF_POSTGRES

cat > "$env_dir/backend.env" <<EOF_BACKEND
DB_PASSWORD=$db_password
JWT_SECRET=$jwt_secret
DEMO_ACCOUNT_PASSWORD=$demo_password
EOF_BACKEND

printf '%s\n' 'Created .env.compose/backend.env and .env.compose/postgres.env.'
