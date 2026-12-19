#!/usr/bin/env bash
set -euo pipefail

case "$(uname -s)" in
    MINGW*|UCRT*|MSYS*) ;;
    *) echo "Run this script in an MSYS2 shell on Windows." >&2; exit 1 ;;
esac

root=$(cd "$(dirname "$0")/.." && pwd)
mode=${1:-test}
if [[ $# -gt 1 ]]; then
    echo "Usage: $0 [test|run|kernel]" >&2
    exit 1
fi

if [[ "$mode" == kernel ]]; then
    : "${ELF_CC:?Set ELF_CC to an x86-64 ELF GCC with Ada support}"
    : "${ELF_LD:?Set ELF_LD to the matching x86-64 ELF linker}"
    make -C "$root/components/flying-penguin" test "CC=$ELF_CC" "LD=$ELF_LD"
    exit 0
fi
if [[ "$mode" != test && "$mode" != run ]]; then
    echo "Usage: $0 [test|run|kernel]" >&2
    exit 1
fi
if [[ "$mode" == run && -z "${SIMULATION_AUDIT_PATH:-}" ]]; then
    echo "SIMULATION_AUDIT_PATH is required." >&2
    exit 1
fi

: "${JAVA_HOME:?Set JAVA_HOME to a Windows JDK 21 installation}"
java_home=$(cygpath -m "$JAVA_HOME")
export JAVA_HOME
JAVA_HOME=$(cygpath -u "$JAVA_HOME")
root_win=$(cygpath -m "$root")
native_dir="$root/components/quartz-crab-runtimes/lib"
native_win="$root_win/components/quartz-crab-runtimes/lib"
export PATH="$native_dir:$PATH"

cd "$root"
cargo build --manifest-path simulation/policy/Cargo.toml
(
    cd components/quartz-crab-runtimes
    gprbuild -P quartz_jni.gpr
    MSYS2_ARG_CONV_EXCL='*' gcc -std=c11 -Wall -Wextra -Werror -shared \
        -I"$java_home/include" -I"$java_home/include/win32" \
        jni/quartz_jni.c -Llib -lquartz_core -o lib/quartz_jni.dll
)

if [[ "$mode" == test ]]; then
    cargo test --manifest-path simulation/policy/Cargo.toml
    (
        cd components/quartz-crab-runtimes
        gprbuild -P bytecode_vm.gpr
        ./bin/test_bytecode_vm.exe
    )
    (
        cd components/jesus-snoak
        gprbuild -P verification/ada-spark/verify.gpr
        ./verification/ada-spark/bin/verify_main.exe
    )
    MSYS2_ARG_CONV_EXCL='*' mvn -B -f components/jesus-snoak/pom.xml \
        "-DargLine=-Djava.library.path=\"$native_win\"" -Dquartz.native.tests=true test
    MSYS2_ARG_CONV_EXCL='*' mvn -B -pl simulation -am \
        "-Dquartz.library.path=$native_win" -Dtest=SimulationTest \
        -Dsurefire.failIfNoSpecifiedTests=false test
else
    MSYS2_ARG_CONV_EXCL='*' mvn -B -pl simulation -am -DskipTests package
    audit_win=$(cygpath -m "$SIMULATION_AUDIT_PATH")
    MSYS2_ARG_CONV_EXCL='*' "$JAVA_HOME/bin/java.exe" \
        "-Djava.library.path=$native_win" \
        "-Dscada.policy.path=$root_win/simulation/policy/target/debug/scada-policy.exe" \
        "-Dscada.audit.path=$audit_win" \
        -cp "$root_win/simulation/target/classes;$root_win/simulation/target/dependency/*" \
        com.scada.simulation.SimulationMain "${SIMULATION_CYCLES:-1}"
fi
