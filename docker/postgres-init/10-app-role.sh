#!/bin/sh
# Creates the restricted role the bot serves as. The bot role (POSTGRES_USER) owns the schema and migrates; this one
# only gets data access, which the bot grants itself at every start. Safe to run again: it also resets the password.
set -eu

psql -v ON_ERROR_STOP=1 -v app_password="$BOT_APP_PASSWORD" --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" <<'SQL'
SELECT 'CREATE ROLE bot_app LOGIN' WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'bot_app') \gexec
ALTER ROLE bot_app WITH LOGIN NOSUPERUSER PASSWORD :'app_password';
SQL
