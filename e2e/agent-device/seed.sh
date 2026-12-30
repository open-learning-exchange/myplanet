#!/usr/bin/env bash
# Install a debug APK on a running emulator and give it a clean, offline starting state.
# The server address is deliberately unreachable (loopback on the device), so registration
# takes the app's offline path and no real Planet server is ever contacted.
set -euo pipefail
APK="${1:?usage: seed.sh <debug.apk>}"
PKG=org.ole.planet.myplanet
adb="${ADB:-adb}"
URL=http://127.0.0.1:9

"$adb" uninstall "$PKG" >/dev/null 2>&1 || true
"$adb" install -r -g "$APK"
"$adb" shell "run-as $PKG sh -c 'mkdir -p shared_prefs && cat > shared_prefs/OLE_PLANET.xml'" <<XML
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <boolean name="firstLaunch" value="true" />
    <boolean name="autoSync" value="false" />
    <string name="serverProtocol">http://</string>
    <string name="serverURL">$URL</string>
    <string name="couchdbURL">$URL</string>
    <string name="serverPin">0000</string>
    <string name="url_Scheme">http</string>
    <string name="url_Host">127.0.0.1</string>
    <string name="planetCode">pilot</string>
    <string name="parentCode">pilot</string>
</map>
XML
"$adb" shell "run-as $PKG cat shared_prefs/OLE_PLANET.xml" | grep -q "$URL"
echo "seeded $PKG from $APK"
