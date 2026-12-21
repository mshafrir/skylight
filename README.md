# Skylight Bridge

<img src="docs/skylight-bridge-icon.png" alt="Skylight Bridge app icon" width="96" height="96">

Skylight Bridge is an Android TV app that forwards authenticated Home Assistant
requests to Seeed XIAO MG24 boards over USB. Two roles control Velux skylights and
a third displays Bambu A1 print status on the board's orange LED. Assign the roles
you use in the TV app. Skylight saves each assignment by USB serial number.

See [Hardware and deployment](docs/setup.md) for the exact XIAO model, board
assignments, signal path, and Home Assistant handoff.

## Setup on the TV

1. Install the signed APK and open **Skylight Bridge** from Apps. The app version
   appears in the bottom-right corner.
2. Plug in your boards. Under **Connected XIAOs**, select **Authorize USB** on each
   board that needs permission. Android reveals its serial number after approval.
3. Select **Assign role** on each board and choose **Left skylight**, **Right skylight**,
   or **Printer light**. A skylight board must be paired with its skylight before it
   can send motion commands.
4. Select **Start bridge**. Note the bridge address and use **Access token** to view the
   credential. Keep the token private.

Use **Manage role** to change or remove an assignment while the bridge is stopped.
When a board is unplugged, its role stays under **Saved assignments**. It regains
that role when it reconnects with USB permission, even on a different port.

Turn on **Start on boot** to start the bridge after a TV reboot. At boot, Android
must see at least one assigned board with USB permission. If the bridge is stopped,
open the app, authorize the board if prompted, and select **Start bridge**. Check
the bridge again after installing an app update. USB and network availability with
the screen off depend on the TV's standby settings.

Open **Manage role → Check firmware version** for an assigned skylight board to read its
RAIL version and build timestamp. The check can run while the bridge is active
and sends no movement commands. The build timestamp describes the firmware
image on the board, and the RAIL version identifies the radio library.

## Home Assistant connection

Use the displayed address from Home Assistant or a computer on the same LAN. The bridge
starts with HTTP on port 8787. It can serve [HTTPS directly on the TV](#https-on-the-tv)
on port 8788 after you install a certificate. Both listeners require the bearer token.
Keep the endpoint on your LAN and avoid forwarding either port to the internet.

Start with the health endpoint. It works with either type of board.

```sh
curl --fail-with-body --header "Authorization: Bearer $SKYLIGHT_TOKEN" \
  "$SKYLIGHT_URL/health"
```

For skylight status and movement, use the path for the assigned role. Include the
authorization header with every request.

| Method | Path | Function |
| --- | --- | --- |
| GET | `/health` | Report uptime, assigned USB slot readiness, and the last USB error |
| GET | `/{left,right}/status` | Report paired state and last target position |
| POST | `/{left,right}/open` | Open |
| POST | `/{left,right}/stop` | Stop |
| POST | `/{left,right}/close` | Close |
| POST | `/{left,right}/position/50` | Request 50% open. Accepts integers 0–100. |
| POST | `/printer/status/{state}` | Set the printer light to `idle`, `active`, `paused`, `finished`, `error`, or `unknown`. Returns 204 after the XIAO acknowledges it. |

A successful motion response confirms that the board processed the request. Confirm physical
travel at the skylight during setup. Position is the last target the board sent or heard.
Missing boards return HTTP 503. USB and serial failures return HTTP 502 or 504.
Responses include the event, action, position, and paired state.

The health endpoint checks USB access without sending a serial or radio command.
It reports `healthy: true` when at least one board is assigned and every assigned
board is connected and authorized. The Home Assistant health sensor polls every
30 seconds and becomes unavailable if it cannot reach the bridge. Verify skylight
movement separately at the motor.

Open **Recent events** on the TV to see up to 60 boot, service, USB availability,
and command error events. The log survives app restarts and contains no access
tokens or board serial numbers.

## Bambu A1 status light

1. Flash [the printer light sketch](firmware/A1StatusLight/A1StatusLight.ino) onto a
   dedicated XIAO MG24 using the Silicon Labs Arduino core with the protocol stack
   set to **None**. Skip this if the board already runs the A1 status light sketch.
2. Connect the XIAO to the TV device with a USB data cable. On a Google TV
   Streamer (4K), connect a compatible USB-C hub with power delivery to the
   Streamer, then connect its power adapter and the XIAO to the hub. See
   [Wireless ADB and installation](docs/setup.md#printer-light-on-google-tv-streamer).
3. In Skylight Bridge, stop the bridge if running. Find the XIAO under **Connected XIAOs**,
   authorize it, and use **Assign role → Printer light**. Select **Start bridge**.
4. Replace the three example entity IDs in both the trigger and template in
   [the Home Assistant example](homeassistant/bambu_a1_light.yaml) with your printer's
   **Print Status**, **Print Error**, and **Online** entity IDs.
5. Install the example as a package or merge it into your existing configuration
   as described below.

### Configure Home Assistant

If you use packages, save the example in your configured packages directory. To use
the File Editor with separate YAML files, add the `skylight_printer_status` entry under
the `rest_command:` mapping in `configuration.yaml` or its included file. Add the
`rest_command:` heading once if needed. Append the automation list item starting at
`- id: skylight_bambu_a1_status_light` to `automations.yaml`, aligned with the existing
list items. If both sections live in `configuration.yaml`, merge each entry under its
existing section heading.

Add these entries to `secrets.yaml`. Use the address displayed by Skylight on the
Streamer, followed by `/printer/status/{{ light_state }}`. The example uses the
default LAN HTTP listener. For HTTPS, use the certificate hostname and port 8788.

```yaml
skylight_printer_status_url: "http://streamer.example.invalid:8787/printer/status/{{ light_state }}"
skylight_printer_authorization: "Bearer YOUR_SKYLIGHT_ACCESS_TOKEN"
```

Use **Developer Tools → YAML → Check configuration**, then run `rest_command.reload`
and `automation.reload` from **Developer Tools → Actions**. If you are enabling
packages for the first time, restart Home Assistant after checking the configuration.
Confirm **Send Bambu A1 status to the printer light** is enabled and check its traces
for successful runs. You can assign the automation to an area in its settings.

Home Assistant sends updates on state changes and every five seconds. A successful
request returns HTTP 204 after the board acknowledges the status. The XIAO shows no
status after about 14 seconds without an update.

| LED pattern | Printer status |
| --- | --- |
| Off | Idle |
| Solid | Preparing or printing |
| Two short flashes | Paused |
| One long flash | Finished |
| Rapid flashing | Print error or failed print |
| Three short flashes | Offline or no status |

## Build and test

The app uses Kotlin, Jetpack Compose, and TV Material 3. Build it with Java 17 or
newer and Android SDK 37.1.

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

# Save assignments together after stopping the bridge. Omit any role to keep its assignment.
adb shell am broadcast -n local.skylight.bridge/.BridgeAdminReceiver \
  -a local.skylight.bridge.MANAGE --es command configure \
  --es left LEFT_USB_SERIAL --es right RIGHT_USB_SERIAL --es printer PRINTER_USB_SERIAL

# Request USB access if Android has not granted it. Use the integer ID from status.
adb shell am broadcast -n local.skylight.bridge/.BridgeAdminReceiver \
  -a local.skylight.bridge.MANAGE --es command authorize --ei device_id USB_DEVICE_ID

# Start as a foreground service without opening the app.
adb shell am start-foreground-service -n local.skylight.bridge/.BridgeService \
  -a local.skylight.bridge.START

# Stop without opening the app.
adb shell am stopservice -n local.skylight.bridge/.BridgeService

# Forget one assignment after stopping the bridge. Choose left, right, or printer.
adb shell am broadcast -n local.skylight.bridge/.BridgeAdminReceiver \
  -a local.skylight.bridge.MANAGE --es command unassign --es side right

# Allow one source address. Replace the example with the IP the TV sees for Home Assistant.
adb shell am broadcast -n local.skylight.bridge/.BridgeAdminReceiver \
  -a local.skylight.bridge.MANAGE --es command restrict_client --es address 192.0.2.10

# Clear the IP restriction while keeping bearer authentication.
adb shell am broadcast -n local.skylight.bridge/.BridgeAdminReceiver \
  -a local.skylight.bridge.MANAGE --es command restrict_client --es address any
```

The broadcast prints JSON in `data` with result code 0 for success or 1 for an invalid
request. To read the existing Home Assistant access token, use `--es command token`
with the same broadcast. Only that explicit command includes the credential in its output.
To rotate it, use **Access token → Rotate token** on the TV or use
`--es command rotate_token`. New requests reject the old token immediately. Update
the authorization secret for each Home Assistant client that uses that bridge, such
as `velux_bravia_authorization` or `skylight_printer_authorization`. Reload the affected
Home Assistant configuration and check that updates resume.

The IP restriction takes effect immediately and is off by default. Use a stable source IP
for Home Assistant, and check the bridge health sensor after applying it. If Home Assistant
connects through a proxy or NAT, the TV checks the socket peer's address.

Use `status` after starting to confirm that the foreground service actually started.
Android can still require a system USB permission prompt for a board. Its USB serial
number may remain hidden until you accept that prompt. USB management commands do not
send skylight movement commands.

## HTTPS on the TV

Obtain a server certificate for a dedicated DNS name that resolves to the TV and that
your client trusts. A publicly trusted certificate obtained with an ACME DNS challenge
works with Home Assistant's existing REST configuration. Keep certificate verification
enabled. A private CA works for clients configured to trust that CA.

Create a PKCS#12 bundle with the full chain and private key, then send it to the TV
over authorized ADB. The bundle uses an empty password for import, so create it in a
private directory. Android stores the installed identity in app-private storage.

```sh
umask 077
openssl pkcs12 -export -inkey privkey.pem -in fullchain.pem -out identity.p12 -passout pass:
adb shell -T content write --uri content://local.skylight.bridge.tls/identity < identity.p12
adb shell am broadcast -n local.skylight.bridge/.BridgeAdminReceiver \
  -a local.skylight.bridge.MANAGE --es command install_tls
```

If the TV rejects the bundle, regenerate it with
`-keypbe PBE-SHA1-3DES -certpbe PBE-SHA1-3DES -macalg sha1` for older Android PKCS#12
readers. These options affect the local import file only.

After the broadcast succeeds, remove the temporary bundle and stop and start the bridge.
Check `https://YOUR_TV_HOSTNAME:8788/health` with the same bearer token. Point Home
Assistant's sensor and command URLs to HTTPS and check that the sensors update before
disabling HTTP:

```sh
adb shell am broadcast -n local.skylight.bridge/.BridgeAdminReceiver \
  -a local.skylight.bridge.MANAGE --es command http --ez enabled false
```

The setting takes effect after another stop and start. Use `--ez enabled true` and
restart the bridge to re-enable HTTP. Repeat the identity import and bridge restart
when the certificate renews.

The [Caddy certificate setup and deployment timer](deploy/caddy/) can automate that import using a
dedicated ADB key. It verifies the new certificate, restarts only the bridge when
the certificate changes, and keeps a private copy of the last verified identity
for rollback.

## Home Assistant YAML

See [the LEFT skylight configuration](homeassistant/velux_left_bravia.yaml) for
the bridge health sensor, REST position sensor, motion command, and template cover. Merge these entries
into the corresponding sections in `configuration.yaml`. Store the bridge token
as `velux_bravia_authorization: "Bearer YOUR_TOKEN"` in `secrets.yaml`.

Replace `bravia.example.invalid` in the health, position, and motion URLs with the TV's
LAN hostname. If you configured HTTPS, use the certificate's DNS name and port 8788.
For a second skylight, duplicate the position sensor, motion command, and cover with
distinct entity and unique IDs. Use `/right/` for all of its requests.

### Alerts

1. In Home Assistant, add the **Certificate Expiry** integration for the TV's HTTPS
   hostname and port 8788. Use the entity it creates to monitor the certificate the TV
   serves.
2. Append [the alert automations](homeassistant/skylight_alerts.yaml) to your existing
   automations file. Replace the example certificate sensor and notification action
   with your own entity and Companion App service.
3. Check the Home Assistant configuration and reload automations. The expiry reminder
   runs at 9 a.m. local time during the final 14 days. The health alert fires after a
   degraded or unavailable bridge persists for five minutes.

To verify phone delivery, open **Developer Tools → Actions** in Home Assistant and run
the same `notify.mobile_app_…` action with a test title and message. Confirm it arrives
on the intended phone. Check that the Certificate Expiry sensor shows the TV's current
expiry and the bridge health sensor reports `healthy`.
