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
The simulator runs on a Linux host: it uses the flying-penguin **Rust policy
library**, not its booted kernel. The freestanding kernel cannot run the Java
application.

The simulator connects a Snoak script's setpoint to the Rust authorization
policy and, if permitted, to a Quartz JNI calculation. The result changes only
an in-memory virtual plant. The policy context uses simulated boolean inputs;
it is not real operator authentication, freshness checking, or independent
interlock evidence.

The J.E.S.U.S watchdog polls a read-only HTTP health endpoint bound to
`127.0.0.1` on an ephemeral port. On three failed probes it resets the virtual
plant to zero; its simulation-specific recovery adapter never scans, kills, or
restarts operating-system processes. The virtual fault is an in-memory health
failure, not a process crash. The demo invokes the watchdog's polling method
synchronously rather than running its scheduled service. No automatic replay
of the previous setpoint occurs after recovery. Quartz executes trusted fixed
bytecode in a child JVM; this is not an OS security sandbox.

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
make run-simulation
```

The simulation runs one command/fault/recovery cycle by default. To run a
bounded repeated-cycle exercise, use for example:

```sh
make run-simulation SIMULATION_CYCLES=100
```

The exercise reports elapsed time, average and maximum simulated recovery
latency, and sampled JVM heap use. It stops on the first failure. It is not
proof of long-duration stability: a separate soak test should also observe
CPU, memory outside the JVM heap, process counts, and sustained failures.
See each component's README for its detailed limitations.
