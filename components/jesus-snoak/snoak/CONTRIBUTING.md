# Contributing to Snoak

Snoak is a sandboxed Python-syntax interpreter written in Java 21. Thanks for considering a contribution!

## Getting started (5 minutes)
See the [Quickstart](README.md#quickstart-5-minutes) in the README: clone, `mvn -q compile`, then run a script
through `com.snoak.py.Main`.

## Development
- `mvn test` runs the Java test suite; `mvn -f build/pom.xml test` also builds and tests the Scala module.
- Keep changes sandboxed: scripts must never gain file, reflection or uncontrolled network access, and every new
  loop or growing collection needs a `Limits`-checked bound (see `Interpreter.tick()` and the `LimitError` call
  sites for examples).
- Match the existing style: small, focused methods, `PyException` (not raw exceptions) for script-facing errors,
  and tests colocated under `src/test/java/com/snoak/py/`.
- Run `mvn -q compile` and the relevant tests before opening a PR; CI (`.github/workflows/ci.yml`) also runs on
  Ubuntu, Windows and macOS plus a non-English-locale check.

## Good first issues
Issues labelled [`good first issue`](https://github.com/0200134/snoak/labels/good%20first%20issue) are scoped to be
self-contained and don't require deep interpreter internals knowledge. Comment on an issue before starting so work
isn't duplicated.

## Pull requests
Describe the behavior change, list new/updated tests, and note any new `Limits`/config knobs. Small, incremental
PRs are preferred over large ones.
