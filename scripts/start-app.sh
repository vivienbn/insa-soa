#!/usr/bin/env bash
# =============================================================================
#  Lancement complet de l'application e-commerce — WINDOWS (Git Bash)
#
#  RabbitMQ dans Docker,
#  les 6 services Spring Boot en jars sur la machine (bases H2 en mémoire).
#
#  Usage (depuis n'importe quel dossier) :
#    ./scripts/start-app.sh                 démarre tout
#    ./scripts/start-app.sh start --build   recompile (mvn package) avant de démarrer
#    ./scripts/start-app.sh start --force   démarre même si la mémoire libre semble insuffisante
#    ./scripts/start-app.sh status          état de chaque composant
#    ./scripts/start-app.sh stop            arrête les services et les conteneurs
#
#  Journaux : logs/<service>.log à la racine du projet.
#  Jumeau pour WSL : scripts/start-app-wsl.sh
# =============================================================================
set -uo pipefail

SELF="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/$(basename "${BASH_SOURCE[0]}")"
PROJECT_DIR="$(dirname "$(dirname "$SELF")")"
cd "$PROJECT_DIR" || exit 1
LOG_DIR="$PROJECT_DIR/logs"

# Options JVM légères : 6 JVM tiennent dans ~1,5 Go
JAVA_OPTS="${JAVA_OPTS:--Xms32m -Xmx256m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:ReservedCodeCacheSize=48m -Xss512k}"
TIMEOUT="${TIMEOUT:-180}"   # secondes d'attente maximale par étape

# nom:port, dans l'ordre de démarrage
SERVICES="config-server:8888 discovery-server:8761 customer-service:8083 inventory-service:8082 order-service:8081 api-gateway:8080"
JAR_PATTERN='(config-server|discovery-server|customer-service|inventory-service|order-service|api-gateway)-1\.0\.0\.jar'

# ---------------------------------------------------------------- utilitaires
info() { printf '\033[1;34m==>\033[0m %s\n' "$*"; }
ok()   { printf '\033[1;32m ✔ \033[0m %s\n' "$*"; }
warn() { printf '\033[1;33m ! \033[0m %s\n' "$*"; }
die()  { printf '\033[1;31m ✘ \033[0m %s\n' "$*" >&2; exit 1; }

http_code() { curl -s -o /dev/null -m 3 -w '%{http_code}' "$1" 2>/dev/null; }

# wait_for <libellé> <url> [code attendu]
wait_for() {
  local label="$1" url="$2" expected="${3:-200}" start=$SECONDS
  printf '    attente de %-20s' "$label"
  until [ "$(http_code "$url")" = "$expected" ]; do
    if (( SECONDS - start > TIMEOUT )); then
      printf ' \033[1;31mÉCHEC\033[0m\n'
      return 1
    fi
    printf '.'; sleep 2
  done
  printf ' \033[1;32mOK\033[0m (%ss)\n' "$(( SECONDS - start ))"
}

# Chemin utilisable par java.exe (Windows) pour la configuration du config-server
config_location() { echo "file:$(pwd -W)/config-server/src/main/resources/configurations/"; }

# Liste « PID nom » des java.exe qui exécutent un jar du projet (et eux seuls :
# le serveur Java de l'IDE ou d'autres applications ne sont jamais touchés)
list_project_jvms() {
  powershell.exe -NoProfile -Command \
    "Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | ForEach-Object { if (\$_.CommandLine -match '$JAR_PATTERN') { '{0} {1}' -f \$_.ProcessId, \$Matches[1] } }" \
    2>/dev/null | tr -d '\r'
}

stop_pid() { taskkill //PID "$1" //F >/dev/null 2>&1; }

# Mémoire virtuelle (commit) libre, en Mo
free_memory_mb() {
  powershell.exe -NoProfile -Command "[int]((Get-CimInstance Win32_OperatingSystem).FreeVirtualMemory/1KB)" 2>/dev/null | tr -d '\r'
}

# ---------------------------------------------------------------- vérifications
check_prerequisites() {
  command -v java   >/dev/null || die "java introuvable : installez un JDK 17+ et ajoutez-le au PATH."
  command -v curl   >/dev/null || die "curl introuvable."
  command -v docker >/dev/null || die "docker introuvable : installez Docker Desktop."
  docker info >/dev/null 2>&1  || die "Docker ne répond pas : lancez Docker Desktop et réessayez."
}

build_if_needed() {
  local force="$1" missing=0 entry name
  for entry in $SERVICES; do
    name="${entry%%:*}"
    [ -f "$name/target/$name-1.0.0.jar" ] || missing=1
  done
  if [ "$force" = 1 ] || [ "$missing" = 1 ]; then
    command -v mvn >/dev/null || die "mvn introuvable (nécessaire pour compiler)."
    info "Compilation (mvn clean package -DskipTests)…"
    mvn -q clean package -DskipTests || die "La compilation a échoué."
    ok "Jars construits"
  fi
}

# ---------------------------------------------------------------- démarrage
start_java() {   # start_java <nom> [VAR=valeur…]
  local name="$1"; shift
  # shellcheck disable=SC2086
  env "$@" nohup java $JAVA_OPTS -jar "$name/target/$name-1.0.0.jar" > "$LOG_DIR/$name.log" 2>&1 &
}

fail_start() {
  warn "$1 n'a pas démarré à temps. Dernières lignes de logs/$1.log :"
  tail -n 25 "$LOG_DIR/$1.log" 2>/dev/null
  warn "Pour tout arrêter : ./scripts/start-app.sh stop"
  exit 1
}

do_start() {
  local build=0 force=0 arg
  for arg in "$@"; do
    case "$arg" in
      --build)  build=1 ;;
      --force)  force=1 ;;
      *) die "Option inconnue : $arg" ;;
    esac
  done

  check_prerequisites

  # Refuse de lancer des doublons
  local entry name port busy=""
  for entry in $SERVICES; do
    name="${entry%%:*}"; port="${entry##*:}"
    [ "$(http_code "http://localhost:$port/actuator/health")" != "000" ] && busy="$busy $name($port)"
  done
  [ -n "$busy" ] && die "Déjà en cours d'exécution :$busy. Lancez d'abord : ./scripts/start-app.sh stop"

  # Il faut ~1,5 Go pour les 6 JVM, plus ~0,5 Go pour RabbitMQ
  local need=2000 free
  free="$(free_memory_mb)"
  if [ -n "$free" ] && [ "$free" -lt "$need" ]; then
    warn "Mémoire libre : ${free} Mo, il en faut environ ${need} Mo."
    warn "Fermez des applications gourmandes (jeux, navigateurs, autres conteneurs Docker…)."
    [ "$force" = 1 ] || die "Démarrage annulé (ajoutez --force pour essayer quand même)."
  fi

  build_if_needed "$build"
  mkdir -p "$LOG_DIR"; rm -f "$LOG_DIR"/*.log

  info "Infrastructure Docker"
  docker compose up -d rabbitmq || die "docker compose a échoué."
  local start=$SECONDS
  printf '    attente de %-20s' "rabbitmq"
  until [ "$(docker inspect -f '{{.State.Health.Status}}' "$(docker compose ps -q rabbitmq)" 2>/dev/null)" = "healthy" ]; do
    (( SECONDS - start > TIMEOUT )) && { printf ' ÉCHEC\n'; die "RabbitMQ n'est pas prêt."; }
    printf '.'; sleep 2
  done
  printf ' \033[1;32mOK\033[0m (%ss)\n' "$(( SECONDS - start ))"

  info "Config Server et annuaire Eureka"
  start_java config-server "CONFIG_NATIVE_LOCATIONS=$(config_location)"
  wait_for config-server http://localhost:8888/actuator/health || fail_start config-server
  start_java discovery-server
  wait_for discovery-server http://localhost:8761/actuator/health || fail_start discovery-server

  info "Services métier"
  # un par un : le pic de mémoire au démarrage d'une JVM est bien plus élevé qu'en régime établi
  start_java customer-service
  wait_for customer-service  http://localhost:8083/actuator/health || fail_start customer-service
  start_java inventory-service
  wait_for inventory-service http://localhost:8082/actuator/health || fail_start inventory-service
  start_java order-service
  wait_for order-service     http://localhost:8081/actuator/health || fail_start order-service

  info "API Gateway + frontend"
  start_java api-gateway
  wait_for api-gateway http://localhost:8080/actuator/health || fail_start api-gateway

  info "Découverte des services par la gateway (Eureka)"
  local probe=http://localhost:8080/api/inventory/products
  wait_for "routes /api/*" "$probe" || warn "La gateway ne voit pas encore les services ; réessayez dans 30 s."

  echo
  ok "Application démarrée"
  cat <<EOF

    Frontend ............ http://localhost:8080
    Eureka .............. http://localhost:8761
    Config Server ....... http://localhost:8888/order-service/default
    RabbitMQ ............ http://localhost:15672   (ecommerce / ecommerce)
    Journaux ............ logs/<service>.log
    Arrêt ............... ./scripts/start-app.sh stop

EOF
}

# ---------------------------------------------------------------- arrêt / état
do_stop() {
  info "Arrêt des services Spring"
  local pid name found=0
  while read -r pid name; do
    [ -z "$pid" ] && continue
    stop_pid "$pid" && ok "$name (PID $pid)"; found=1
  done < <(list_project_jvms)
  [ "$found" = 0 ] && ok "aucun service Spring en cours d'exécution"

  info "Arrêt des conteneurs"
  docker compose stop rabbitmq >/dev/null 2>&1 && ok "rabbitmq"
  ok "Tout est arrêté (les volumes de données sont conservés)."
}

do_status() {
  local entry name port code
  for entry in $SERVICES; do
    name="${entry%%:*}"; port="${entry##*:}"
    code=$(http_code "http://localhost:$port/actuator/health")
    if [ "$code" = 200 ]; then ok "$(printf '%-18s :%s' "$name" "$port")"
    else warn "$(printf '%-18s :%s  arrêté' "$name" "$port")"; fi
  done
  if [ "$(http_code http://localhost:15672)" = 200 ]; then ok "$(printf '%-18s :%s' rabbitmq 15672)"
  else warn "$(printf '%-18s :%s  arrêté' rabbitmq 15672)"; fi
}

# ---------------------------------------------------------------- point d'entrée
cmd="${1:-start}"
case "$cmd" in
  start)  shift || true; do_start "$@" ;;
  --*)    do_start "$@" ;;
  stop)   do_stop ;;
  status) do_status ;;
  restart) shift; do_stop; do_start "$@" ;;
  *) sed -n '2,17p' "$SELF"; exit 1 ;;
esac
