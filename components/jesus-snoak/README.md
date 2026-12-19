# Jesus-Snoak

High-assurance integrated platform combining:

- [`snoak/`](snoak): sandboxed Python-syntax interpreter in Java 21 (error prevention), from https://github.com/0200134/snoak
- [`jesus-system/`](jesus-system): J.E.S.U.S fault detection and recovery, integrated on Java 21, from https://github.com/0200134/Jesus_system
- [Electrical eGov Resilience](https://github.com/0200134/electrical-egov-reseilence): public-sector-focused research into infrastructure resilience, monitoring, and simulation.

Each subdirectory keeps its own README, build and license; full commit history of both is preserved.

Status: integrated development stage. Snoak execution and J.E.S.U.S watchdog recovery are connected; the platform is not certified for operational deployment.

## Unified build

Run both modules and the combined integration tests from the repository root:

```bash
mvn test
```

## Public-sector focus and readiness

Electrical eGov Resilience prioritizes public institutions as a research and
evaluation audience. This is a project direction, not a claim of certification
or production readiness. Use isolated simulations and non-production systems;
do not connect this software to or use it to control operational electrical
infrastructure.

Any institution-authorized pilot requires the institution's security and
operations review, private-network-only access through an approved TLS and
authentication gateway, least-privilege service accounts, auditable log
retention, and human authorization for recovery actions. These are deployment
requirements, not features this project currently guarantees. In particular,
the watchdog automatically terminates and relaunches matching local processes
after repeated health-check failures (three by default); it does not implement
a human-approval gate. Do not point it at production or public-sector workloads
until that behavior has been reviewed and the institution has approved suitable
controls.

## Keep the watchdog running on a Linux VM

For a persistent deployment, use a VM such as Google Compute Engine rather than
Cloud Run: the watchdog needs a long-lived process and access to the target
process on the same host. The included
[`systemd` unit](jesus-system/deploy/jesus-watchdog.service) restarts it after
failure and starts it again after a VM reboot.

Build the executable JAR from the repository root:

```bash
mvn -pl jesus-system -am -DskipTests package
```

On an Ubuntu 24.04 VM, create the service account and install the files. From
your local checkout, copy the JAR and unit file to the VM
(replace `USER@VM` with the VM's SSH destination):

```bash
scp jesus-system/target/jesus-watchdog-agent-1.0.0-exec.jar USER@VM:/tmp/jesus-watchdog-agent.jar
scp jesus-system/deploy/jesus-watchdog.service USER@VM:/tmp/jesus-watchdog.service
```

Then run on the VM:

```bash
sudo apt-get update
sudo apt-get install -y openjdk-21-jre-headless
sudo useradd --system --home /opt/jesus-watchdog --shell /usr/sbin/nologin jesus-watchdog
sudo install -d -o jesus-watchdog -g jesus-watchdog /opt/jesus-watchdog
sudo install -o jesus-watchdog -g jesus-watchdog /tmp/jesus-watchdog-agent.jar /opt/jesus-watchdog/jesus-watchdog-agent.jar
sudo install -m 0644 /tmp/jesus-watchdog.service /etc/systemd/system/jesus-watchdog.service
sudo install -d -m 0750 -o root -g jesus-watchdog /etc/jesus-watchdog
sudo install -m 0640 -o root -g jesus-watchdog /dev/null /etc/jesus-watchdog/jesus-watchdog.env
sudoedit /etc/jesus-watchdog/jesus-watchdog.env
sudo systemctl daemon-reload
```

Set strong, unique values for both keys in the environment file (generate each
with `openssl rand -hex 32`); `/python/run` accepts requests without
authentication if `SNOAK_API_KEY` is empty:

```ini
SNOAK_API_KEY=<random-secret>
JESUS_WATCHDOG_MANUAL_CONTROL_TOKEN=<different-random-secret>
JESUS_PYTHON_CONTROL_ENABLED=false
```

Then enable the service:

```bash
sudo systemctl enable --now jesus-watchdog
sudo systemctl status jesus-watchdog
sudo journalctl -u jesus-watchdog -f
```

The service listens on port `9090`. For institutional use, do not expose this
port directly to the internet: allow only required internal networks and put
the service behind the institution-approved TLS/authentication gateway. The
default watchdog target is `localhost:8080`; run the monitored application on
the same VM under the `jesus-watchdog` account, and provide its Nix flake if
automatic resurrection is required. Running the watchdog alone without that
target will trigger repeated recovery attempts. This deployment setup does not
change the project's development-stage or certification status.

The J.E.S.U.S application also embeds Snoak and exposes script host functions:

- `jesus_status()` - latest watchdog vitals
- `jesus_targets()` - matching process PIDs
- `jesus_eject(reason)` - opt-in destructive recovery

Script-driven ejection is disabled by default. Enable it explicitly with
`JESUS_PYTHON_CONTROL_ENABLED=true` and protect `/python/run` with
`SNOAK_API_KEY`.

## Optional Quartz side engine

`com.snoak.py.QuartzEngine` provides an opt-in JNI interface to the separately
built `quartz-crab-runtimes` integer-bytecode prototype. It is not a JVM
implementation, class-file loader, or Snoak sandbox; it does not expose
bytecode execution to scripts or HTTP. JNI loads and executes in a short-lived
child JVM so native crashes and hangs do not take down or indefinitely block the
calling JVM. The worker is terminated after five seconds, and its stdout protocol
is size-limited. This is process isolation only: the worker retains the caller's
OS identity and permissions, so it is not an OS security sandbox. Only load it
for trusted bytecode in environments where native code is permitted.

On Linux, build the native library in a checkout of
`0200134/quartz-crab-runtimes` with `make jni` (GNAT, GPRbuild, a C compiler,
and a JDK are required). Then put its `lib` directory on `java.library.path`,
call `QuartzEngine.load()`, and use `execute(byte[])`. Missing libraries and
native errors are reported explicitly. To run the optional integration test:

```bash
mvn -pl snoak -Dquartz.native.tests=true \
  -DargLine="-Djava.library.path=/absolute/path/to/quartz-crab-runtimes/lib" test
```

`com.snoak.py.XaiSimulator.run(path, timeout)` can separately launch a trusted
build of `0200134/xai_ada` and collect its combined textual output and exit
code. The runner enforces a five-minute maximum and a 64 KiB output limit.
It is a simulation-only integration, not an aircraft control interface; it is
not exposed to scripts or HTTP.

## Ada/SPARK validation

`verification/ada-spark/` contains an independent SPARK-compatible validation
model for Snoak execution-result limits and J.E.S.U.S recovery reports and
resurrection-guard transitions. Its executable runs representative positive
and negative checks; the integrated workflow builds and runs it alongside the
Java test suite. This checks the declared contracts and modeled invariants, not
formal correctness of the Java implementations themselves. Build and run it
locally with GNAT and GPRbuild:

```bash
gprbuild -P verification/ada-spark/verify.gpr
verification/ada-spark/bin/verify_main
```

## Research and reproducibility

See [research directions](docs/RESEARCH.md) for implementation-grounded study
ideas and limitations, and [benchmarking instructions](docs/BENCHMARKING.md)
for repeatable Snoak measurements. Citation metadata is provided in
[`CITATION.cff`](CITATION.cff).
