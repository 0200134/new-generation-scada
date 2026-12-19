JESUS_SNOAK := components/jesus-snoak
FLYING_PENGUIN := components/flying-penguin
QUARTZ := components/quartz-crab-runtimes
QUARTZ_LIB := $(abspath $(QUARTZ)/lib)

.PHONY: all init test test-java test-quartz test-flying-penguin test-native-quartz

all: test

init:
	git submodule update --init --recursive

test: init
	$(MAKE) test-java
	$(MAKE) test-quartz
	$(MAKE) test-flying-penguin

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
