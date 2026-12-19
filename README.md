# Skylight Bridge

<img src="docs/skylight-bridge-icon.png" alt="Skylight Bridge app icon" width="96" height="96">

A Kotlin Android TV app with a Jetpack Compose and TV Material 3 interface that accepts authenticated local HTTP requests and sends them to two
Seeed XIAO MG24 boards running the Velux firmware. LEFT and RIGHT are bound to the USB
serial numbers reported by the boards. The app exchanges commands with the existing
firmware over USB at 115200 8N1.

See [Hardware and deployment](docs/setup.md) for the exact XIAO model, board
assignments, signal path, and Home Assistant handoff.

![Skylight Bridge on Android TV showing the LEFT and RIGHT USB board slots and bridge controls](docs/skylight-bridge-ui.png)

## Setup on the TV

1. Install the signed APK and open **Skylight Bridge** from Apps.
2. Connect only the LEFT board. Select **Assign USB** on LEFT, select the board and allow
   USB access. Verify LEFT shows **Connected**.
3. Plug in RIGHT and select its serial number under RIGHT. Allow USB access when prompted.
   RIGHT must already be paired with its skylight before it can send motion commands.
4. Select **Start bridge**. Note the bridge address and use **Access token** to view the
   credential. Keep the token private.

The bridge uses a foreground service. Turn on **Start on boot** if you want the bridge
to start after a TV reboot. It starts only if Android can see at least one assigned
board and has already granted the app USB access. If the board needs permission again,
open the app to authorize it and select **Start bridge**. Boot startup only starts the
listener. The TV's standby policy determines whether USB and Wi-Fi stay
available with the screen off.

Open **Manage USB → Check firmware version** for an assigned board to read its
RAIL version and build timestamp. The check can run while the bridge is active
and sends no movement commands. The build timestamp describes the firmware
image on the board, and the RAIL version identifies the radio library.

## Home Assistant connection

Use the displayed address from Home Assistant or a computer on the same LAN. The bridge
uses plain HTTP with a bearer token. Keep the endpoint on your trusted LAN.

Start by reading status.

```sh
curl --fail-with-body --header "Authorization: Bearer $SKYLIGHT_TOKEN" \
  "$SKYLIGHT_URL/left/status"
```

Replace `left` with `right` for the other endpoint. Add the authorization header to each
Home Assistant command and pin each cover to its path.

| Method | Path | Function |
| --- | --- | --- |
| GET | `/health` | Report uptime, assigned USB slot readiness, and the last USB error |
| GET | `/{left,right}/status` | Report paired state and last target position |
| POST | `/{left,right}/open` | Open |
| POST | `/{left,right}/stop` | Stop |
| POST | `/{left,right}/close` | Close |
| POST | `/{left,right}/position/50` | Request 50% open. Accepts integers 0–100. |

A successful motion response confirms that the board processed the request. Confirm physical
travel at the skylight during setup. Position is the last target the board sent or heard.
Missing boards return HTTP 503. USB and serial failures return HTTP 502 or 504.
Responses include the event, action, position, and paired state.

The health endpoint uses the same bearer token and checks USB access without sending
a serial or radio command. It returns `healthy: false` if an assigned board is
unavailable. The Home Assistant health sensor polls every 30 seconds and becomes
unavailable if the bridge cannot be reached. Healthy USB connectivity does not
confirm that the motor can receive radio commands.

Open **Recent events** on the TV to see up to 60 boot, service, USB availability,
and command error events. The log survives app restarts and contains no access
tokens or board serial numbers.

## Build and test

Use Java 17 or newer and Android SDK 37.1.

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug ktlintCheck
```

Run `./gradlew ktlintFormat` to format the Kotlin sources and Gradle scripts.

Run the AndroidX USB tests on a test emulator with
`ANDROID_SERIAL=emulator-5554 ./gradlew :app:connectedDebugAndroidTest`. Substitute
your emulator's serial. The tests simulate USB permission and unplugging and do
not require a physical board.

For a signed release, set `SKYLIGHT_KEYSTORE` to the path to a keystore with an alias named
`skylight-bridge`, and set `SKYLIGHT_STORE_PASSWORD`. Then run `./gradlew :app:assembleRelease`.
Use the same signing key for updates to a sideloaded install.

Open `SkylightBridgePreview` in `BridgeScreen.kt` for the 960 × 540 dp Compose preview.

## Manage with ADB

The management broadcast and service require Android's privileged `android.permission.DUMP`
permission, which Android grants to the authorized ADB shell. Always select the intended
TV with `adb -s <device>` when more than one device is connected.

```sh
# List bridge state, saved assignments, and attached XIAO device IDs.
adb shell am broadcast -n local.skylight.bridge/.BridgeAdminReceiver \
  -a local.skylight.bridge.MANAGE --es command status

# Enable startup after a reboot. Set enabled to false to turn it off.
adb shell am broadcast -n local.skylight.bridge/.BridgeAdminReceiver \
  -a local.skylight.bridge.MANAGE --es command boot --ez enabled true

# Save two assignments together. Either side may be omitted to keep its current assignment.
adb shell am broadcast -n local.skylight.bridge/.BridgeAdminReceiver \
  -a local.skylight.bridge.MANAGE --es command configure \
  --es left LEFT_USB_SERIAL --es right RIGHT_USB_SERIAL

# Request USB access if Android has not granted it. Use the integer ID from status.
adb shell am broadcast -n local.skylight.bridge/.BridgeAdminReceiver \
  -a local.skylight.bridge.MANAGE --es command authorize --ei device_id USB_DEVICE_ID

# Start as a foreground service without opening the app.
adb shell am start-foreground-service -n local.skylight.bridge/.BridgeService \
  -a local.skylight.bridge.START

# Stop without opening the app.
adb shell am stopservice -n local.skylight.bridge/.BridgeService

# Forget one assignment after stopping the bridge.
adb shell am broadcast -n local.skylight.bridge/.BridgeAdminReceiver \
  -a local.skylight.bridge.MANAGE --es command unassign --es side right
```

The broadcast prints JSON in `data` with result code 0 for success or 1 for an invalid
request. To read the existing Home Assistant access token, use `--es command token`
with the same broadcast. Only that explicit command includes the credential in its output.
Use `status` after starting to confirm that the foreground service actually started.
Android can still require a system USB permission prompt for a board. Its USB serial
number may remain hidden until you accept that prompt. USB management commands do not
send skylight movement commands.

## Home Assistant YAML

See [the LEFT skylight configuration](homeassistant/velux_left_bravia.yaml) for
the bridge health sensor, REST position sensor, motion command, and template cover. Merge these entries
into the corresponding sections in `configuration.yaml`. Store the bridge token
as `velux_bravia_authorization: "Bearer YOUR_TOKEN"` in `secrets.yaml`.

Replace `bravia.example.invalid` in both URLs with the TV's LAN address or a
hostname that Home Assistant can resolve. The LEFT position sensor has reported 0%
from the bridge. The template cover loaded but still showed `unknown` during
the last check.
