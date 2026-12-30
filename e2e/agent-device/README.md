# agent-device pilot

A UI regression check for #19230 that runs on an Android emulator with
[agent-device](https://agent-device.dev/). Replays use no AI model, and nothing contacts a real
Planet server: the app is pointed at an unreachable address, so it registers a member offline.

## Run it

Needs Node 22.12+, `adb` on the PATH and one running emulator with a phone-sized screen
(developed on Android 13, 360x640dp).

```bash
npm i -g agent-device@0.22.21
agent-device plugins add @agent-device/replay
./gradlew assembleDefaultDebug
e2e/agent-device/seed.sh app/build/outputs/apk/default/debug/app-default-debug.apk
agent-device test e2e/agent-device/edit-achievements.ad --platform android --timeout 300000
```

`seed.sh` uninstalls the app first, which wipes its data. Run it before every replay.

## Writing more checks

- Selectors need the full ID: `id="org.ole.planet.myplanet:id/btn_update"`.
- `--settle` works on the command line but not inside `.ad` files. Use `wait` instead.
- Off-screen elements count as absent. Scroll to the area before using `is absent`.
- Run a new check against a build that still has the bug, to prove that it can fail.
