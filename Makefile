BREW         := $(shell brew --prefix 2>/dev/null)
export JAVA_HOME    ?= $(BREW)/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
export ANDROID_HOME ?= $(BREW)/share/android-commandlinetools
# Without --no-metrics the CLI reports each command it runs to Google.
ANDROID      := $(BREW)/bin/android --no-metrics --sdk=$(ANDROID_HOME)
BUILD_TOOLS  := 37.0.0
SDK_PACKAGES := platforms/android-37.2 build-tools/$(BUILD_TOOLS)
DEBUG_KEY    := $(HOME)/.android/debug.keystore
GRADLE       := ./gradlew --quiet
GENERATED    := api/src/main/kotlin

# No Gradle daemon in CI, here or in the scripts: each job's machine goes with
# the job.
ifdef CI
export GRADLE_OPTS := -Dorg.gradle.daemon=false $(GRADLE_OPTS)
endif

.DEFAULT_GOAL := help
.PHONY: help deps server-deps generate spec build run sim sims-up sims-down screenshot test test-unit test-e2e style lint drift format release upload deploy clean

help: ## Print this target list
	@grep -hE '^[a-z0-9-]+:.*##' $(MAKEFILE_LIST) | awk 'BEGIN {FS = ":.*## "}; {printf "  %-16s %s\n", $$1, $$2}'

# Without Homebrew, JAVA_HOME and ANDROID_HOME name a JDK and an SDK that are
# already there, and Gradle fetches the SDK packages that SDK lacks.
deps: ## Install a JDK and the Android SDK, generate the API client
ifneq ($(BREW),)
	brew list --formula openjdk@21 >/dev/null 2>&1 || brew install openjdk@21
	brew list --cask android-commandlinetools >/dev/null 2>&1 || brew install --cask android-commandlinetools
	$(ANDROID) sdk install $(SDK_PACKAGES)
endif
	$(MAKE) --no-print-directory generate

# Without Homebrew, Go and ffmpeg at their latest stable releases are already
# on PATH.
server-deps: ## Install Go and ffmpeg, which build and run the server for test-e2e
	command -v go >/dev/null || brew install go
	command -v ffmpeg >/dev/null || brew install ffmpeg

spec: ## Replace openapi.yaml with the one from server release VERSION, and regenerate (make spec VERSION=0.20.0)
	@[ -n "$(VERSION)" ] || { echo "usage: make spec VERSION=<server version>" >&2; exit 64; }
	curl --fail --silent --show-error --location --output openapi.yaml.new \
		"https://raw.githubusercontent.com/legitimate-enterprises/rabbit-ears/v$(VERSION)/server/api/openapi.yaml"
	mv openapi.yaml.new openapi.yaml
	$(MAKE) --no-print-directory generate

generate: ## Regenerate api/src/main/kotlin from openapi.yaml
	$(GRADLE) :api:openApiGenerate
	rm -rf $(GENERATED)
	cp -R api/build/openapi/src/main/kotlin $(GENERATED)

drift: ## Fail if the generated API client is stale against the spec
	@$(GRADLE) :api:openApiGenerate
	@diff -r -q api/build/openapi/src/main/kotlin $(GENERATED) >/dev/null || \
		{ echo "$(GENERATED) is stale; run make generate" >&2; exit 1; }

build: ## Unsigned debug APK in app/build/outputs/apk/debug
	$(GRADLE) :app:assembleDebug

# A device refuses the unsigned APK, so a copy is signed with the debug key
# Android Studio would use. Gradle rebuilds only what the checkout changed.
build/app-debug.apk: build $(DEBUG_KEY)
	$(ANDROID_HOME)/build-tools/$(BUILD_TOOLS)/apksigner sign --ks $(DEBUG_KEY) --ks-pass pass:android \
		--out $@ app/build/outputs/apk/debug/app-debug-unsigned.apk

run: build/app-debug.apk ## Install the debug build on the running emulator or attached device, and open it
	$(ANDROID) run --apks=build/app-debug.apk

# Not part of deps: no CI job needs an emulator.
sim: build/app-debug.apk ## Install the debug build on every emulator, starting stopped ones for it and stopping them after
	$(ANDROID) sdk install emulator
	ANDROID="$(ANDROID)" ADB="$(ANDROID_HOME)/platform-tools/adb" scripts/sim.sh build/app-debug.apk

sims-up: ## Start every configured emulator with a window, leaving running ones alone
	@set -eu; \
	avds=$$($(ANDROID) emulator list); \
	[ -n "$$avds" ] || { echo "error: no Android Virtual Device exists" >&2; exit 1; }; \
	printf '%s\n' "$$avds" | while IFS= read -r avd; do \
		running=; \
		serials=$$("$(ANDROID_HOME)/platform-tools/adb" devices | awk '$$1 ~ /^emulator-/ && $$2 == "device" { print $$1 }'); \
		for serial in $$serials; do \
			name=$$("$(ANDROID_HOME)/platform-tools/adb" -s "$$serial" emu avd name | head -n 1 | tr -d '\r'); \
			if [ "$$name" = "$$avd" ]; then running=1; break; fi; \
		done; \
		if [ -z "$$running" ]; then $(ANDROID) emulator start "$$avd"; fi; \
	done

sims-down: ## Stop every running Android emulator
	@set -eu; \
	serials=$$("$(ANDROID_HOME)/platform-tools/adb" devices | awk '$$1 ~ /^emulator-/ { print $$1 }'); \
	for serial in $$serials; do $(ANDROID) emulator stop "$$serial"; done

$(DEBUG_KEY):
	mkdir -p $(@D)
	$(JAVA_HOME)/bin/keytool -genkeypair -keystore $@ -storepass android -keypass android \
		-alias androiddebugkey -keyalg RSA -validity 10000 -dname "CN=Android Debug,O=Android,C=US"

screenshot: ## Save the screen of the running emulator or attached device under screenshots/, and print the path
	@mkdir -p screenshots
	@f=screenshots/$$(date +%Y%m%d-%H%M%S).png && $(ANDROID) screen capture --output=$$f >/dev/null && echo $$f

test: style lint build test-unit test-e2e ## Every gate CI enforces

test-unit: ## JVM unit tests, no emulator; the release scripts against fakes of Gradle and Google, and the release notes
	$(GRADLE) :app:testDebugUnitTest --rerun
	scripts/release-test.sh
	scripts/release-notes-test.sh

test-e2e: server-deps ## A movie downloaded from a throwaway server at openapi.yaml's version, resumed and decoded; a replica synced from it
	scripts/downloads-e2e.sh

style: ## ktfmt in checking mode
	$(GRADLE) :app:ktfmtCheck

format: ## ktfmt in place
	$(GRADLE) :app:ktfmtFormat

lint: drift ## Android lint and API client drift
	$(GRADLE) :app:lintDebug

release: ## CI only, on a v* tag: build the signed APK and put its versionCode on Closed testing
	ANDROID_BUILD_TOOLS="$(ANDROID_HOME)/build-tools/$(BUILD_TOOLS)" scripts/release.sh promote

upload: ## CI only, on main: build the signed App Bundle and send it to Internal testing
	ANDROID_BUILD_TOOLS="$(ANDROID_HOME)/build-tools/$(BUILD_TOOLS)" scripts/release.sh upload

deploy: ## Tag origin/main v<version> once CI is green there, and push the tag
	scripts/cut-release.sh --yes

clean: ## Remove build products, the server's source and Gradle's project cache
	rm -rf build app/build api/build .gradle .kotlin
