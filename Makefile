# Variables
PACKAGE_NAME = com.example.calibreboxnew
PACKAGE_NAME_TEST = com.example.calibreboxnew.test
MAIN_ACTIVITY = com.example.calibreboxnew.MainActivity
ADB = adb
GRADLEW = ./gradlew
BUILD_TYPE = assembleDebug
APK_PATH = app/build/outputs/apk/debug/app-debug.apk
OUTPUT_NAME = unsigned-app.apk
AVD_NAME ?= test
EMULATOR_SDK = $(shell brew --prefix)/share/android-commandlinetools

# Scoped to emulate so gradle builds don't pick up (and download into) the brew SDK
emulate: export ANDROID_HOME = $(EMULATOR_SDK)
emulate: export ANDROID_SDK_ROOT = $(EMULATOR_SDK)
emulate: export PATH := $(EMULATOR_SDK)/cmdline-tools/latest/bin:$(EMULATOR_SDK)/platform-tools:$(EMULATOR_SDK)/emulator:$(PATH)

.PHONY: all help clean build copy-apk bump emulate

# Default target
all: build copy-apk

## help: Show available commands
help:
	@echo "Usage: make [target]"
	@echo ""
	@echo "Targets:"
	@fgrep -h "##" $(MAKEFILE_LIST) | fgrep -v fgrep | sed -e 's/\\$$//' | sed -e 's/##//'

## clean: Remove build artifacts
clean:
	@echo "Cleaning project..."
	$(GRADLEW) clean

## build: Compile the app and generate the debug APK (unsigned)
## Note: This will generate a debug APK, not a release APK.
build:
	@echo "Building APK..."
	rm -f $(OUTPUT_NAME)
	$(GRADLEW) $(BUILD_TYPE)

## copy-apk: Moves the APK to the root directory for easy access
copy-apk:
	@echo "Copying APK to root..."
	cp $(APK_PATH) $(OUTPUT_NAME)
	@echo "Build successful: $(OUTPUT_NAME)"

## lint: Run static analysis
lint:
	$(GRADLEW) lint

## install: Install the generated APK to a connected device
install: copy-apk
	@echo "Installing APK..."
	$(ADB) install -r $(OUTPUT_NAME)

## run: Install and launch the app on a connected device
run: install
	@echo "Launching $(PACKAGE_NAME)..."
	$(ADB) shell am start -n $(PACKAGE_NAME)/$(MAIN_ACTIVITY)
	@echo "Launch successful."

bump:
	@echo "Bump version and upload..."
	bash ./bump ${version}

## logcat: View real-time logs from the app
logcat:
	$(ADB) logcat --pid=$$($(ADB) shell pidof -s $(PACKAGE_NAME_TEST))

## emulate: Launch the app in an Android emulator
# sdkmanager "platform-tools" "emulator" "system-images;android-34;google_apis;x86_64"
# avdmanager create avd -n test -k "system-images;android-34;google_apis;x86_64"
emulate:
	@echo "Launching emulator..."
	@nohup emulator -avd $(AVD_NAME) >/tmp/emulator.log 2>&1 &
	@echo "Waiting for emulator to boot..."
	$(ADB) wait-for-device
	@until [ "$$($(ADB) shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; do sleep 2; done
	@echo "Installing and launching app on emulator..."
	$(MAKE) run
