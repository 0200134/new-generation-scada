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
The kernel prototype and Java watchdog are separate components; the root
build coordinates them but does not make them a single running service.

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

The optional JNI path executes the bounded Quartz prototype in a child JVM; it
is not an OS security sandbox. See each component's README for its detailed
limitations and build instructions.
