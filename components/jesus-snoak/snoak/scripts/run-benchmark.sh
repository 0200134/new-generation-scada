#!/bin/sh
set -eu

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/../.." && pwd)
ITERATIONS=${1:-200}

cd "$ROOT"
printf 'benchmark report\n'
printf 'date_utc: '
date -u '+%Y-%m-%dT%H:%M:%SZ'
printf 'git_revision: '
git rev-parse HEAD
printf 'worktree_status:\n'
git status --short
printf 'system: '
uname -a
printf '\njava version:\n'
java -version 2>&1
printf '\nmaven version:\n'
mvn -version
printf '\ncommand: java -cp snoak/target/classes com.snoak.py.Benchmark %s\n' "$ITERATIONS"
mvn -B -ntp -pl snoak -am -DskipTests package
java -cp snoak/target/classes com.snoak.py.Benchmark "$ITERATIONS"
