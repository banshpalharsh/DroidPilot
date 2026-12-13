#!/bin/bash
# Offline type-check of DroidPilot's non-Compose Kotlin against android-35 android.jar + stubs.
# Requires: Gradle 8.x install at /opt/gradle (for its bundled kotlinc) and an android-35 android.jar at the path below.
L=/opt/gradle/lib; S=$(dirname "$0")/../android/app/src/main/java/dev/droidpilot
CP=$(ls $L/kotlin-compiler-embeddable-*.jar $L/kotlin-stdlib-2*.jar $L/kotlin-reflect-*.jar $L/kotlin-script-runtime-*.jar $L/kotlin-daemon-embeddable-*.jar $L/trove4j*.jar $L/annotations-24*.jar $L/kotlinx-coroutines-core-jvm*.jar | tr '\n' ':')
FILES="$S/DroidPilotApp.kt $(ls $S/core/*.kt) $S/agent/Policy.kt $S/agent/ToolCatalog.kt $S/agent/ToolResult.kt $S/agent/ConfirmationManager.kt $S/agent/ToolExecutor.kt $S/agent/AgentService.kt $S/relay/RelayClient.kt $(ls $S/a11y/*.kt) $(ls $S/capture/*.kt) $S/device/DeviceTools.kt $S/browser/BrowserEngine.kt $S/browser/BrowserTools.kt $S/files/FileTools.kt $(find $(dirname "$0")/stubs -name '*.kt')"
rm -rf /tmp/ktand && mkdir /tmp/ktand
java -Xmx2g -cp "$CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 \
  -cp "/home/claude/sdkjar/aosp-android-jar/android-35/android.jar:$L/kotlin-stdlib-2.0.21.jar:$(ls $L/kotlinx-coroutines-core-jvm*.jar)" \
  -d /tmp/ktand $FILES 2>&1 | grep -v "^Picked up"
echo "exit=${PIPESTATUS[0]}"
