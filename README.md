# New Generation SCADA

An integration workspace for three experimental projects:

- **flying-penguin** — a freestanding Ada/Rust x86-64 kernel prototype with a
  simulation-only SCADA command policy.
- **Jesus-Snoak** — a Java 21 watchdog and sandboxed interpreter platform.
- **quartz-crab-runtimes** — an Ada/SPARK bounded bytecode runtime, with an
  optional JNI bridge used by Jesus-Snoak.

The root `Makefile` coordinates each project's existing build and tests.
`flying-penguin` and `quartz-crab-runtimes` are pinned Git submodules.
Jesus-Snoak is vendored at the revision listed in
[`components/jesus-snoak/UPSTREAM_REVISION`](components/jesus-snoak/UPSTREAM_REVISION);
its original licenses and notices are retained. Git cannot represent that
upstream's SHA-1 history as a submodule in this SHA-256 repository.

## Safety and scope

This repository is for isolated development and simulation on a physical
server. It does not provide a production SCADA deployment, live PLC/RTU
protocols, or hardware control. Do not connect it to operational equipment.
The established simulator build runs on a Linux host: it uses the
flying-penguin **Rust policy library**, not its booted kernel. The freestanding
kernel cannot run the Java application. Windows options are described below.

The simulator connects a Snoak script's setpoint to the Rust authorization
policy and, if permitted, to a Quartz JNI calculation. The result changes only
an in-memory virtual plant. The policy context uses simulated boolean inputs;
it is not real operator authentication, freshness checking, or independent
interlock evidence.

The J.E.S.U.S watchdog polls a read-only HTTP health endpoint bound to
`127.0.0.1` on an ephemeral port. After three failed probes, the recovery
adapter checks the faulted plant is zeroed, tests policy allow/deny decisions
and checks a Quartz calculation before restoring it. These checks are not
system integrity verification. The adapter never scans, kills, or restarts
operating-system processes. The virtual fault is an in-memory health
failure, not a process crash. The demo invokes the watchdog's polling method
synchronously rather than running its scheduled service. No automatic replay
of the previous setpoint occurs after recovery. Quartz executes trusted fixed
bytecode in a child JVM; this is not an OS security sandbox.

The simulator requires an explicit local audit file. It records command and
recovery stages and coarse error categories, not script contents or secrets.
Records are flushed to the filesystem and retained across simulator restarts;
an audit write failure faults the virtual plant and blocks further operations
until restart. A started or approved operation without a final record has an
unknown outcome. Only one cooperating simulator may hold the file lock; an
incomplete line, invalid sequence or unresolved operation prevents startup.
While running, the simulator also checks the log's SHA-256 digest, size, file
identity where supported, and POSIX permissions where supported before each
record and watchdog poll. A detected change faults only the virtual plant and
blocks commands and recovery. Each check reads the entire log, so its cost
grows with the file. Changes between checks that are subsequently restored,
or races with a write, may not be detected.
An operator must inspect and preserve the log before using a new audit file.
If a flush fails after writing a complete line, the line alone cannot establish
whether the operation succeeded. This local file is not tamper-proof, does not
provide independent archival or guaranteed power-loss durability, and is not a
production audit system. Its digest is held only in process memory, so a valid
log modified while the simulator is stopped cannot be authenticated on restart.
Protect, monitor and back it up separately.

Optional simulation-only defenses:

- Set `SCADA_POLICY_REFUSE_TRACED=1` to make the Rust policy process reject
  execution when Linux `/proc/self/status` reports a tracer. An unavailable or
  malformed status is an error. This is disabled by default, is not supported
  on other platforms, and can interfere with legitimate debugging and
  monitoring. It is not a security boundary or proof of integrity.
- Build `cargo build --release --manifest-path simulation/policy/Cargo.toml` to
  strip release symbols from the policy executable. The regular simulation
  targets use the debug build; stripping does not encrypt strings or prevent
  reverse engineering.
- Set `JAVA_TOOL_OPTIONS=-Dscada.simulation.decoy=true` when running the
  simulation to enable `/.well-known/scada-decoy` on its existing loopback-only
  health server. It logs accesses and returns 404 after 250 ms, with at most
  four delayed requests; excess requests receive 429. It does not expose a
  fake vulnerability, change the plant, or integrate with Snoak's REST IDS.
  Leave it disabled except for controlled experiments.

## Security design direction

The long-term goal is an offline-capable control environment with separate
internet monitoring, authenticated access, an industrial DMZ, a control
network, and independent physical safety systems. An internet-facing
compromise must not grant control-network access. Outbound-only telemetry
requires an independently enforced and verified boundary; a software
convention alone is not evidence of one.

Loss of internet or external authentication must not silently authorize
control actions. Recovery should verify system integrity before restoring
service, and emergency-stop and protective functions must remain independent
of this software and its networks. These are design goals, **not implemented
security guarantees**: the current simulator does not model these network
zones, authentication, ransomware containment, or physical safety systems.

## Requirements

Install the prerequisites documented by each component. The combined test
suite requires GNU Make, Rust/Cargo, GNAT, GPRbuild, Maven, Java 21, and the
GRUB/xorriso/QEMU tools used by the kernel's boot smoke test.

## Build and test

Clone this repository and initialize its submodules:

```sh
git submodule update --init --recursive
```

### Windows

**WSL2:** Use a Linux distribution inside WSL2, initialize the submodules there,
and follow the Linux commands below. Install the Linux prerequisites listed
above, including the Rust `x86_64-unknown-none` target. Keep the checkout and
audit file on the WSL filesystem; do not point at live control equipment.

**Native Windows (experimental, not yet validated):** In an x86-64 MSYS2
MinGW shell, use a Windows JDK 21, Maven, Rust's GNU toolchain, GCC with Ada
support, GPRbuild, GNU make, Python and QEMU. Set `JAVA_HOME` to the Windows
JDK. The JNI and Ada compilers must target the same Windows architecture and
runtime. Initialize submodules, then run:

```sh
bash scripts/windows-msys2.sh test
SIMULATION_AUDIT_PATH="$HOME/scada-audit.log" bash scripts/windows-msys2.sh run
```

For the kernel, install an x86-64 ELF GCC **with Ada support**, its matching
ELF linker, Rust's `x86_64-unknown-none` target, GRUB i386-pc tools and
xorriso, all usable from the same shell. Use a separate Windows checkout or
clean build outputs when switching host toolchains:

```sh
ELF_CC=x86_64-elf-gcc ELF_LD=x86_64-elf-ld bash scripts/windows-msys2.sh kernel
```

The Windows entry points and their toolchain availability have not been tested
on a Windows host. The Windows CI job is configured to cover only the Rust
policy and Snoak Java tests, not the Ada/JNI bridge, simulator or kernel. A
native end-to-end Windows run is required before treating those paths as
supported.

Run all component tests:

```sh
make test
```

The root also offers `make test-java`, `make test-quartz`, and
`make test-flying-penguin` for individual components. To build Quartz's native
library and run Jesus-Snoak's optional JNI integration tests:

```sh
make test-native-quartz
```

Run the combined virtual plant tests or run the simulation:

```sh
make test-simulation
make run-simulation SIMULATION_AUDIT_PATH=/path/to/simulation-audit.log
```

The simulation runs one command/fault/recovery cycle by default. To run a
bounded repeated-cycle exercise, use for example:

```sh
make run-simulation SIMULATION_CYCLES=100 SIMULATION_AUDIT_PATH=/path/to/simulation-audit.log
```

The exercise reports elapsed time, average and maximum simulated recovery
latency, and sampled JVM heap use. It stops on the first failure. It is not
proof of long-duration stability: a separate soak test should also observe
CPU, memory outside the JVM heap, process counts, and sustained failures.
See each component's README for its detailed limitations.
