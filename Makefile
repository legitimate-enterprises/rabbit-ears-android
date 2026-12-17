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
.PHONY: help deps server-deps generate spec build run sim sims-up sims-down screenshots screenshots-phone screenshots-tablet screenshots-tv screenshots-auto test test-unit test-e2e style checks android-lint lint drift format release amazon amazon-status upload listing deploy clean

help: ## Print this target list
	@grep -hE '^[a-z0-9-]+:.*##' $(MAKEFILE_LIST) | awk 'BEGIN {FS = ":.*## "}; {printf "  %-16s %s\n", $$1, $$2}'

# Without Homebrew, JAVA_HOME and ANDROID_HOME name a JDK and an SDK that are
# already there, and Gradle fetches the SDK packages that SDK lacks.
deps: ## Install a JDK, the Android SDK, ruff and shellcheck
ifneq ($(BREW),)
	brew list --formula openjdk@21 >/dev/null 2>&1 || brew install openjdk@21
	brew list --cask android-commandlinetools >/dev/null 2>&1 || brew install --cask android-commandlinetools
	$(ANDROID) sdk install $(SDK_PACKAGES)
	command -v ruff >/dev/null || brew install ruff
	command -v shellcheck >/dev/null || brew install shellcheck
else
	command -v ruff >/dev/null || pipx install ruff
	command -v shellcheck >/dev/null || sudo apt-get install -y shellcheck
endif

# Without Homebrew, Go and ffmpeg at their latest stable releases are already
# on PATH.
server-deps: ## Install Go and ffmpeg, which build and run the server for test-e2e
	command -v go >/dev/null || brew install go
	command -v ffmpeg >/dev/null || brew install ffmpeg

spec: ## Replace openapi.yaml with the one from server release VERSION, and regenerate (make spec VERSION=0.20.0)
	@[ -n "$(VERSION)" ] || { echo "usage: make spec VERSION=<server version>" >&2; exit 64; }
	curl --fail --silent --show-error --location --output openapi.yaml.new \
		"https://raw.githubusercontent.com/rabbitears-media/server/v$(VERSION)/server/api/openapi.yaml"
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

# The emulators each store size is shot on; started for the run and stopped after when stopped.
PHONE_AVD  ?= medium_phone
TABLET_AVD ?= medium_tablet
TV_AVD     ?= google_tv
SHOTS_ENV  := ADB="$(ANDROID_HOME)/platform-tools/adb" ANDROID="$(ANDROID)" \
	DHU="$(ANDROID_HOME)/extras/google/auto/desktop-head-unit" PHONE_AVD="$(PHONE_AVD)" TABLET_AVD="$(TABLET_AVD)" TV_AVD="$(TV_AVD)"

screenshots: screenshots-phone screenshots-tablet screenshots-tv ## Refresh screenshots/{phone,tablet,tv}/ from the demo server; Android Auto runs only from its own target
	@echo "screenshots-auto runs only as make screenshots-auto: it opens the head unit's window"

screenshots-phone: build/app-debug.apk ## Refresh screenshots/phone/ on the PHONE_AVD emulator
	$(SHOTS_ENV) scripts/screenshots.py phone build/app-debug.apk

screenshots-tablet: build/app-debug.apk ## Refresh screenshots/tablet/ on the TABLET_AVD emulator
	$(SHOTS_ENV) scripts/screenshots.py tablet build/app-debug.apk

screenshots-tv: build/app-debug.apk ## Refresh screenshots/tv/ on the TV_AVD emulator, driven by remote keys
	$(SHOTS_ENV) scripts/screenshots.py tv build/app-debug.apk

# A build of its own application id, so it installs beside the Play app and never replaces it.
# Phony, as build is, so Gradle decides what the checkout changed.
.PHONY: build/app-screenshots.apk
build/app-screenshots.apk: $(DEBUG_KEY)
	$(GRADLE) :app:assembleScreenshots
	$(ANDROID_HOME)/build-tools/$(BUILD_TOOLS)/apksigner sign --ks $(DEBUG_KEY) --ks-pass pass:android \
		--out $@ app/build/outputs/apk/screenshots/app-screenshots-unsigned.apk

screenshots-auto: build/app-screenshots.apk ## Refresh screenshots/auto/ through the desktop head unit, on an attached phone running Android Auto's head unit server
	$(SHOTS_ENV) scripts/screenshots.py auto build/app-screenshots.apk

test: style lint build test-unit test-e2e ## Every gate CI enforces

test-unit: ## JVM unit tests, no emulator; the release scripts against fakes of Gradle, Google and Amazon, the release notes, and the screenshot script's checks
	$(GRADLE) :app:testDebugUnitTest --rerun
	scripts/release-test.sh
	scripts/amazon-release-test.sh
	scripts/release-notes-test.sh
	scripts/store-listing-test.sh
	cd scripts && python3 -m unittest -q screenshots_test

test-e2e: server-deps ## A movie downloaded from a throwaway server at openapi.yaml's version, resumed and decoded; a replica synced from it
	scripts/downloads-e2e.sh

style: ## ktfmt and ruff format in checking mode
	$(GRADLE) :app:ktfmtCheck
	ruff format --check scripts

format: ## ktfmt and ruff format in place
	$(GRADLE) :app:ktfmtFormat
	ruff format scripts

checks: style drift ## ktfmt, ruff, shellcheck and API client drift: every linter but Android lint
	ruff check scripts
	shellcheck -x gradlew scripts/*.sh

android-lint: ## Android lint
	$(GRADLE) :app:lintDebug

lint: checks android-lint ## Every linter

release: ## CI only, on a v* tag: build the signed APK and put its versionCode on Closed testing
	ANDROID_BUILD_TOOLS="$(ANDROID_HOME)/build-tools/$(BUILD_TOOLS)" scripts/release.sh promote

listing: ## By hand, in its own Play review (a tag's release already does this): replace the store listing's screenshots with screenshots/{phone,tablet,tv}/, and its TV banner with assets/google-play/tv-banner.png, where they differ
	scripts/store-listing.sh

amazon: ## CI only, on a v* tag: submit the release APK's versionCode for Amazon Appstore review unless an edit is open (make amazon APK=build/rabbit-ears-android-<tag>.apk)
	scripts/amazon-release.sh submit "$(APK)"

amazon-status: ## Print Amazon Appstore's open edit and live edit with their versionCodes, changing nothing; needs AMAZON_APPSTORE_CLIENT_ID and _SECRET
	scripts/amazon-release.sh status

upload: ## CI only, on main: build the signed App Bundle and send it to Internal testing
	ANDROID_BUILD_TOOLS="$(ANDROID_HOME)/build-tools/$(BUILD_TOOLS)" scripts/release.sh upload

deploy: ## Tag origin/main v<version> once CI is green there, and push the tag
	scripts/cut-release.sh --yes

clean: ## Remove build products, the server's source and Gradle's project cache
	rm -rf build app/build api/build .gradle .kotlin
