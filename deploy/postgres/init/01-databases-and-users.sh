#!/usr/bin/env bash
# Runs once, on first start with an empty data volume.
# Per service: <svc>_migrator owns the schema (Flyway), <svc>_app gets DML only,
# <svc>_reader gets SELECT only (invariant-checker).
set -euo pipefail

create_service_db() {
  local svc=$1 db=$2 migrator_pw=$3 app_pw=$4 reader_pw=$5
  psql -v ON_ERROR_STOP=1 --username postgres --dbname postgres \
       -v migrator="${svc}_migrator" -v app="${svc}_app" -v reader="${svc}_reader" -v db="$db" \
       -v migrator_pw="$migrator_pw" -v app_pw="$app_pw" -v reader_pw="$reader_pw" <<'SQL'
CREATE ROLE :"migrator" LOGIN PASSWORD :'migrator_pw';
CREATE ROLE :"app"      LOGIN PASSWORD :'app_pw';
CREATE ROLE :"reader"   LOGIN PASSWORD :'reader_pw';
CREATE DATABASE :"db" OWNER :"migrator";
REVOKE ALL ON DATABASE :"db" FROM PUBLIC;
GRANT CONNECT ON DATABASE :"db" TO :"migrator", :"app", :"reader";
SQL

  psql -v ON_ERROR_STOP=1 --username postgres --dbname "$db" \
       -v migrator="${svc}_migrator" -v app="${svc}_app" -v reader="${svc}_reader" <<'SQL'
REVOKE ALL ON SCHEMA public FROM PUBLIC;
ALTER SCHEMA public OWNER TO :"migrator";
GRANT USAGE ON SCHEMA public TO :"app", :"reader";
-- Tables Flyway creates later inherit these grants automatically.
ALTER DEFAULT PRIVILEGES FOR ROLE :"migrator" IN SCHEMA public
  GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO :"app";
ALTER DEFAULT PRIVILEGES FOR ROLE :"migrator" IN SCHEMA public
  GRANT USAGE, SELECT ON SEQUENCES TO :"app";
ALTER DEFAULT PRIVILEGES FOR ROLE :"migrator" IN SCHEMA public
  GRANT SELECT ON TABLES TO :"reader";
SQL
}

create_service_db order     orders_db    "$ORDER_DB_MIGRATOR_PASSWORD"     "$ORDER_DB_APP_PASSWORD"     "$ORDER_DB_READER_PASSWORD"
create_service_db inventory inventory_db "$INVENTORY_DB_MIGRATOR_PASSWORD" "$INVENTORY_DB_APP_PASSWORD" "$INVENTORY_DB_READER_PASSWORD"
create_service_db payment   payments_db  "$PAYMENT_DB_MIGRATOR_PASSWORD"   "$PAYMENT_DB_APP_PASSWORD"   "$PAYMENT_DB_READER_PASSWORD"
