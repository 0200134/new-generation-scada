JESUS_SNOAK := components/jesus-snoak
FLYING_PENGUIN := components/flying-penguin
QUARTZ := components/quartz-crab-runtimes
QUARTZ_LIB := $(abspath $(QUARTZ)/lib)

.PHONY: all init test test-java test-quartz test-flying-penguin test-native-quartz \
	build-simulation test-simulation run-simulation

SIMULATION_CYCLES ?= 1

all: test

init:
	git submodule update --init --recursive

test: init
	$(MAKE) test-java
	$(MAKE) test-quartz
	$(MAKE) test-flying-penguin
	$(MAKE) test-simulation

test-java:
	mvn -f $(JESUS_SNOAK)/pom.xml test

test-quartz:
	cd $(QUARTZ) && gprbuild -P bytecode_vm.gpr && ./bin/test_bytecode_vm

test-flying-penguin:
	$(MAKE) -C $(FLYING_PENGUIN) test

test-native-quartz:
	$(MAKE) -C $(QUARTZ) jni
	cd $(JESUS_SNOAK) && mvn -pl snoak -Dquartz.native.tests=true \
		-DargLine="-Djava.library.path=$(QUARTZ_LIB)" test

build-simulation:
	cargo build --manifest-path simulation/policy/Cargo.toml
	$(MAKE) -C $(QUARTZ) jni

test-simulation: build-simulation
	cargo test --manifest-path simulation/policy/Cargo.toml
	mvn -pl simulation -am -Dtest=SimulationTest -Dsurefire.failIfNoSpecifiedTests=false test

run-simulation: build-simulation
	@test -n "$(SIMULATION_AUDIT_PATH)" || { echo "SIMULATION_AUDIT_PATH is required" >&2; exit 1; }
	mvn -pl simulation -am -DskipTests package
	java -Djava.library.path="$(QUARTZ_LIB)" \
		-Dscada.policy.path="$(abspath simulation/policy/target/debug/scada-policy)" \
		-Dscada.audit.path="$(SIMULATION_AUDIT_PATH)" \
		-cp "simulation/target/classes:simulation/target/dependency/*" \
		com.scada.simulation.SimulationMain $(SIMULATION_CYCLES)
