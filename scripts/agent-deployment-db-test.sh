#!/usr/bin/env bash
set -euo pipefail

# An isolated temporary cluster; never uses application database credentials or URLs.
for task_command in initdb pg_ctl python3; do
    command -v "$task_command" >/dev/null || { printf 'Missing command: %s\n' "$task_command" >&2; exit 1; }
done
task_repo_root=$(cd "$(dirname "$0")/.." && pwd)
task_pg_dir=$(mktemp -d /tmp/agent-deploy-pg.XXXXXX)
task_pg_port=$(python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1]); s.close()')
cleanup() {
    if [[ -f "$task_pg_dir/data/postmaster.pid" ]]; then
        pg_ctl -D "$task_pg_dir/data" -m immediate -w stop >/dev/null 2>&1 || true
    fi
}
trap cleanup EXIT
initdb -D "$task_pg_dir/data" -A trust -U agent_test --no-locale --encoding=UTF8 > "$task_pg_dir/init.log" 2>&1
pg_ctl -D "$task_pg_dir/data" -l "$task_pg_dir/server.log" -o "-h 127.0.0.1 -p $task_pg_port -k $task_pg_dir" -w start >/dev/null
cd "$task_repo_root"
AGENT_DEPLOYMENT_TEST_DB_URL="jdbc:postgresql://127.0.0.1:$task_pg_port/postgres" ./mvnw -q -Dtest=AgentDeploymentRequestDatabaseTest test
