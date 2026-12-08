.PHONY: check format test test-cpp test-kt build build-sill deploy deploy-release host bench

check:
	./scripts/check.sh

format:
	./scripts/format.sh

test: test-cpp test-kt

test-cpp:
	cmake -S client/app/src/main/jni/tests -B /tmp/vfd-host-tests -DENABLE_SANITIZERS=ON
	cmake --build /tmp/vfd-host-tests
	ctest --test-dir /tmp/vfd-host-tests --output-on-failure

test-kt:
	bash -c 'source ./scripts/_env.sh && JAVA_HOME="$$(resolve_java_home)" ./client/gradlew -p client testDebugUnitTest'

build:
	bash -c 'source ./scripts/_env.sh && JAVA_HOME="$$(resolve_java_home)" ./client/gradlew -p client assembleDebug assembleRelease'

build-sill:
	./scripts/build-sill.sh

deploy:
	./scripts/deploy-flow.sh

deploy-release:
	./scripts/deploy-flow.sh --release

host:
	./scripts/start-host-usb.sh --profile balanced --auto-launch

bench:
	./scripts/bench-flow.sh
