#!/usr/bin/env bash
#
# Code Atlas launcher: scan a repository and read the results from a simple menu.
#
#   ./atlas.sh                 open the interactive menu
#   ./atlas.sh scan <repo>     scan a repository and write the HTML report
#   ./atlas.sh onboard         write the onboarding report of the last scan
#   ./atlas.sh explore         open the read-only explorer (search and browse)
#   ./atlas.sh explore-stop    stop the explorer
#   ./atlas.sh start           serve the report at http://127.0.0.1:<port>
#   ./atlas.sh stop            stop the report server
#   ./atlas.sh status          show the jar, the last scan and the server
#   ./atlas.sh orient|lineage|graph [arg]   query the last scan
#   ./atlas.sh build           compile the jar (only in a copy of the source)
#   ./atlas.sh --<option> ...  give all arguments to atlas.jar, for example
#                              ./atlas.sh --hardened scan <repo>
#
# Needs Java 21 or newer. The script looks in JAVA_HOME first, then on PATH.
# Only "build" needs Maven. Works offline and listens only on 127.0.0.1.

set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ATLAS_HOME="$SCRIPT_DIR"
# A download has atlas.jar next to this script. A copy of the source has it in the build folder.
JAR="$ATLAS_HOME/atlas.jar"
[[ -f "$JAR" ]] || JAR="$ATLAS_HOME/atlas-cli/target/atlas.jar"
JAVA=""
JAVA_FROM_PATH=""
REPORT_DIR="$ATLAS_HOME/atlas-report"
STATE_DIR="$ATLAS_HOME/.atlas-run"
PID_FILE="$STATE_DIR/server.pid"
REPO_FILE="$STATE_DIR/last-repo"
UI_PID_FILE="$STATE_DIR/explorer.pid"
PORT="${ATLAS_PORT:-8137}"
UI_PORT="${ATLAS_UI_PORT:-8138}"
mkdir -p "$STATE_DIR"

log()  { printf '%s\n' "$*"; }
ok()   { printf '  \033[32m✓\033[0m %s\n' "$*"; }
warn() { printf '  \033[33m!\033[0m %s\n' "$*"; }
err()  { printf '  \033[31m✗ %s\033[0m\n' "$*" >&2; }

have() { command -v "$1" >/dev/null 2>&1; }

is_source() { [[ -f "$ATLAS_HOME/pom.xml" ]]; }

# --- Java ------------------------------------------------------------------
# Prints the main version of a Java program, for example 21. Java 8 calls itself 1.8.
java_version() {
  "$1" -version 2>&1 | sed -n -E 's/.*version "(1\.)?([0-9]+).*/\2/p' | head -n 1
}

# Finds Java 21 or newer: first in JAVA_HOME, then on PATH.
need_java() {
  [[ -n "$JAVA" ]] && return 0
  local found="" place program version
  for place in JAVA_HOME PATH; do
    if [[ "$place" == JAVA_HOME ]]; then
      [[ -n "${JAVA_HOME:-}" ]] || continue
      program="${JAVA_HOME%/}/bin/java"
      if [[ ! -x "$program" ]]; then
        found="$found       Found JAVA_HOME is $JAVA_HOME, but there is no Java in it"$'\n'
        continue
      fi
    else
      program="$(command -v java 2>/dev/null)" || continue
    fi
    version="$(java_version "$program")"
    if [[ -n "$version" && "$version" -ge 21 ]]; then
      JAVA="$program"
      [[ "$place" == PATH ]] && JAVA_FROM_PATH=1
      return 0
    fi
    if [[ -n "$version" ]]; then found="$found       Found Java $version from $place: $program"$'\n'
    else found="$found       Found a Java that does not start from $place: $program"$'\n'; fi
  done
  err "Code Atlas needs Java 21 or newer."
  {
    if [[ -n "$found" ]]; then printf '%s' "$found"
    else log "       This computer has no Java in JAVA_HOME or on PATH."; fi
    log "       Install a JDK, version 21 or newer. For example:"
    log "         Ubuntu or Debian:  sudo apt install openjdk-21-jdk"
    log "         Red Hat or Fedora: sudo dnf install java-21-openjdk-devel"
    log "         macOS:             brew install --cask microsoft-openjdk@21"
    log "         or download it from https://learn.microsoft.com/java/openjdk/download"
    log "       Then open a new terminal and try again."
    log "       If you have Java 21 already, set JAVA_HOME to its folder. For example:"
    log "         export JAVA_HOME=/usr/lib/jvm/java-21-openjdk"
  } >&2
  return 1
}

# --- build -----------------------------------------------------------------
do_build() {
  is_source || { ok "This download is ready to use. There is nothing to build."; return 0; }
  need_java || return 1
  have mvn || { err "Maven (mvn) not found - needed only to build."; return 1; }
  log "Building Code Atlas (mvn clean install)..."
  # Maven also prefers JAVA_HOME. If that Java is too old, let Maven use the one on PATH.
  if ( cd "$ATLAS_HOME" && { [[ -z "$JAVA_FROM_PATH" ]] || unset JAVA_HOME; } && mvn -q clean install ); then
    ok "Built: $JAR"
  else
    err "Build failed."; return 1
  fi
}

ensure_jar() {
  need_java || return 1
  [[ -f "$JAR" ]] && return 0
  is_source || { err "atlas.jar is missing. Unpack the download again."; return 1; }
  warn "The runnable jar is not built yet - building now."
  do_build
}

# --- scan ------------------------------------------------------------------
save_repo() { printf '%s' "$1" > "$REPO_FILE"; }
last_repo() { [[ -f "$REPO_FILE" ]] && cat "$REPO_FILE" || printf ''; }

do_scan() {
  ensure_jar || return 1
  local repo="${1:-}"
  if [[ -z "$repo" ]]; then read -rp "  Path to the repository to scan: " repo; fi
  [[ -d "$repo" ]] || { err "Not a directory: $repo"; return 1; }
  repo="$(cd "$repo" && pwd)"
  case "$(cd "$ATLAS_HOME" && pwd -P)/" in
    "$(cd "$repo" && pwd -P | sed 's:/*$::')"/*)
      err "Code Atlas is in this repository, and it does not write into a repository. Move the folder of Code Atlas to another place."
      return 1;;
  esac
  if "$JAVA" -jar "$JAR" scan "$repo" --out "$REPORT_DIR"; then
    save_repo "$repo"
    ok "Report written: $REPORT_DIR/report.html"
    ok "Next: ./atlas.sh onboard, or ./atlas.sh explore"
  else
    err "Scan failed."; return 1
  fi
}

require_repo() {
  local repo; repo="$(last_repo)"
  [[ -n "$repo" ]] || { err "No repository scanned yet - run a scan first."; return 1; }
  printf '%s' "$repo"
}

# --- report server (start / stop) ------------------------------------------
# A state file has the process id and the start time. The system gives the id of a program that ended
# to another program, so the id alone does not prove that it is the program that this script started.
start_time() {
  if [[ -r "/proc/$1/stat" ]]; then
    local stat; stat="$(cat "/proc/$1/stat" 2>/dev/null)"
    # The name of the program is in parentheses and can have spaces. The start time is value 20 after it.
    set -- ${stat##*) }
    printf '%s' "${20:-}"
  else
    LC_ALL=C ps -p "$1" -o lstart= 2>/dev/null | sed 's/ //g'
  fi
}

save_process() { printf '%s %s' "$2" "$(start_time "$2")" > "$1"; }

is_running() {
  local pid="" started=""
  [[ -f "$1" ]] && read -r pid started < "$1"
  [[ -n "$started" ]] && kill -0 "$pid" 2>/dev/null && [[ "$(start_time "$pid")" == "$started" ]]
}

stop_saved() {
  local pid="" started=""
  [[ -f "$1" ]] && read -r pid started < "$1"
  if is_running "$1"; then
    kill "$pid" 2>/dev/null; sleep 1
    is_running "$1" && kill -9 "$pid" 2>/dev/null
    ok "$2 stopped."
  elif [[ -n "$pid" ]] && kill -0 "$pid" 2>/dev/null; then
    warn "Process $pid is not the one that Code Atlas started, so it was not stopped."
  else
    log "  $2 is not running."
  fi
  rm -f "$1"
}

# The same setting that atlas.jar uses. Only "true" and "1" turn hardened mode on.
refuse_in_hardened_mode() {
  case "${ATLAS_HARDENED:-}" in
    1|[Tt][Rr][Uu][Ee])
      err "$1 is disabled in hardened mode. Open the report file directly: $REPORT_DIR/report.html"; return 0;;
  esac
  return 1
}

open_url() {
  local url="$1"
  [[ -z "${ATLAS_NO_BROWSER:-}" ]] || return 0
  if have cmd.exe;  then cmd.exe /c start "" "$url" >/dev/null 2>&1 &
  elif have xdg-open; then xdg-open "$url" >/dev/null 2>&1 &
  elif have open;     then open "$url" >/dev/null 2>&1 &
  fi
}

do_start() {
  refuse_in_hardened_mode "The report server" && return 1
  [[ -f "$REPORT_DIR/report.html" ]] || { err "No report yet - run a scan first."; return 1; }
  local url="http://127.0.0.1:$PORT/report.html"
  if is_running "$PID_FILE"; then ok "Already serving: $url"; open_url "$url"; return 0; fi
  need_java || return 1
  # The web server of the JDK, the same one as the command "jwebserver".
  "$JAVA" -m jdk.httpserver -b 127.0.0.1 -p "$PORT" -d "$REPORT_DIR" >"$STATE_DIR/server.log" 2>&1 &
  save_process "$PID_FILE" "$!"
  sleep 1
  if is_running "$PID_FILE"; then ok "Report server started (loopback only): $url"; open_url "$url"
  else err "Server did not start; see $STATE_DIR/server.log"; rm -f "$PID_FILE"; return 1; fi
}

do_stop() { stop_saved "$PID_FILE" "Report server"; }

# --- queries ---------------------------------------------------------------
do_orient()  { ensure_jar || return 1; local r; r="$(require_repo)" || return 1; "$JAVA" -jar "$JAR" orient --repo "$r"; }

do_lineage() {
  ensure_jar || return 1; local r; r="$(require_repo)" || return 1
  local start="${1:-}"
  if [[ -z "$start" ]]; then read -rp "  Start (e.g. \"POST /customers\" or a stable id): " start; fi
  "$JAVA" -jar "$JAR" lineage "$start" --downstream --repo "$r"
}

do_graph() {
  ensure_jar || return 1; local r; r="$(require_repo)" || return 1
  local type="${1:-}"
  if [[ -z "$type" ]]; then read -rp "  Graph [dependency|call|dead-code|architecture]: " type; fi
  local outfile="$REPORT_DIR/graph-$type.svg"
  if "$JAVA" -jar "$JAR" graph --type "$type" --format svg --repo "$r" -o "$outfile"; then
    ok "Graph written: $outfile (view via the report server or open directly)"
  else
    err "The graph was not written."; return 1
  fi
}

do_explore() {
  refuse_in_hardened_mode "The explorer" && return 1
  ensure_jar || return 1; local r; r="$(require_repo)" || return 1
  if is_running "$UI_PID_FILE"; then
    ok "Explorer already running: http://127.0.0.1:$UI_PORT/"; open_url "http://127.0.0.1:$UI_PORT/"; return 0
  fi
  "$JAVA" -jar "$JAR" serve --repo "$r" --port "$UI_PORT" >"$STATE_DIR/explorer.log" 2>&1 &
  save_process "$UI_PID_FILE" "$!"
  sleep 2
  if is_running "$UI_PID_FILE"; then
    ok "Explorer (read-only, loopback only): http://127.0.0.1:$UI_PORT/"
    open_url "http://127.0.0.1:$UI_PORT/"
  else
    err "Explorer did not start; see $STATE_DIR/explorer.log"; rm -f "$UI_PID_FILE"; return 1
  fi
}

do_explore_stop() { stop_saved "$UI_PID_FILE" "Explorer"; }

do_onboard() {
  ensure_jar || return 1; local r; r="$(require_repo)" || return 1
  local out="$ATLAS_HOME/atlas-onboarding-report"
  if "$JAVA" -jar "$JAR" onboard "$r" --output "$out"; then
    ok "Onboarding package written: $out/onboarding-report.html"
  else
    err "Onboarding failed."; return 1
  fi
}

# --- status ----------------------------------------------------------------
do_status() {
  log "  Code Atlas status"
  if [[ -f "$JAR" ]]; then ok "jar: $JAR"
  elif is_source; then warn "jar not built (option 1)"
  else err "atlas.jar is missing. Unpack the download again."; fi
  local r; r="$(last_repo)"
  [[ -n "$r" ]] && ok "last scan: $r" || warn "no repository scanned yet (option 2)"
  if is_running "$PID_FILE"; then ok "report server: http://127.0.0.1:$PORT/report.html (running)"
  else log "  report server: stopped"; fi
}

# --- menu ------------------------------------------------------------------
menu() {
  while true; do
    printf '\n\033[1m==================  Code Atlas  ==================\033[0m\n'
    is_source && printf '  1) Build            compile the runnable jar\n'
    printf '  2) Scan a repository\n'
    printf '  3) Start report server   (view the HTML report)\n'
    printf '  4) Stop report server\n'
    printf '  5) Orient            "where do I start?"\n'
    printf '  6) Lineage           trace where data flows\n'
    printf '  7) Export a graph    (SVG)\n'
    printf '  8) Onboard           guided onboarding package\n'
    printf '  9) Explore           search + browse the model (read-only UI)\n'
    printf ' 10) Stop explorer\n'
    printf ' 11) Status\n'
    printf '  0) Quit\n'
    read -rp "  Choose: " choice
    case "$choice" in
      1) do_build;;
      2) do_scan;;
      3) do_start;;
      4) do_stop;;
      5) do_orient;;
      6) do_lineage;;
      7) do_graph;;
      8) do_onboard;;
      9) do_explore;;
      10) do_explore_stop;;
      11) do_status;;
      0) do_stop; do_explore_stop; log "  Goodbye."; exit 0;;
      *) err "Unknown option: $choice";;
    esac
  done
}

case "${1:-}" in
  -h|--help) ;;
  -*) ensure_jar || exit 1; exec "$JAVA" -jar "$JAR" "$@";;
esac
if [[ $# -gt 2 ]]; then
  err "Too many values. Put quotes around a path or a name that has a space."; exit 2
fi
case "${1:-menu}" in
  build)   do_build;;
  scan)    shift; do_scan "${1:-}";;
  start)   do_start;;
  stop)    do_stop;;
  status)  do_status;;
  orient)  do_orient;;
  lineage) shift; do_lineage "${1:-}";;
  graph)   shift; do_graph "${1:-}";;
  onboard) do_onboard;;
  explore) do_explore;;
  explore-stop) do_explore_stop;;
  menu|"") menu;;
  -h|--help|help)
    sed -n '3,20p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//';;
  *) err "Unknown action: $1 (try: build scan start stop status orient lineage graph onboard explore explore-stop)"; exit 2;;
esac
