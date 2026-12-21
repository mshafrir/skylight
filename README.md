# Skylight Bridge

<img src="docs/skylight-bridge-icon.png" alt="Skylight Bridge app icon" width="96" height="96">

A Kotlin Android TV app with a Jetpack Compose and TV Material 3 interface that accepts authenticated local HTTP or HTTPS requests and sends them to two
Seeed XIAO MG24 boards running the Velux firmware. Assign each connected board a role
in the TV app. Assignments are saved by USB serial number. The app exchanges commands with the existing
firmware over USB at 115200 8N1. An optional third XIAO displays Bambu A1 print status
on its onboard LED.

See [Hardware and deployment](docs/setup.md) for the exact XIAO model, board
assignments, signal path, and Home Assistant handoff.

## Setup on the TV

1. Install the signed APK and open **Skylight Bridge** from Apps.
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

The bridge uses a foreground service. Turn on **Start on boot** if you want the bridge
to start after a TV reboot. It starts only if Android can see at least one assigned
board and has already granted the app USB access. If the board needs permission again,
open the app to authorize it and select **Start bridge**. Boot startup only starts the
listener. The TV's standby policy determines whether USB and Wi-Fi stay
available with the screen off.

Open **Manage role → Check firmware version** for an assigned skylight board to read its
RAIL version and build timestamp. The check can run while the bridge is active
and sends no movement commands. The build timestamp describes the firmware
image on the board, and the RAIL version identifies the radio library.

## Home Assistant connection

Use the displayed address from Home Assistant or a computer on the same LAN. The bridge
starts with HTTP on port 8787. It can serve [HTTPS directly on the TV](#https-on-the-tv)
on port 8788 after you install a certificate. Both listeners require the bearer token.
Keep the endpoint on your LAN and avoid forwarding either port to the internet.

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
| POST | `/printer/status/{state}` | Set the printer light to `idle`, `active`, `paused`, `finished`, `error`, or `unknown`. Returns 204 after the XIAO acknowledges it. |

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

## Bambu A1 status light

1. Flash [the printer light sketch](firmware/A1StatusLight/A1StatusLight.ino) onto a
   dedicated XIAO MG24 using the Silicon Labs Arduino core with the protocol stack
   set to **None**. Skip this if the board already runs the A1 status light sketch.
2. Connect the XIAO to the TV device with a USB data cable. On a Google TV
   Streamer (4K), connect a compatible USB-C hub with power delivery to the
   Streamer, then connect its power adapter and the XIAO to the hub.
3. In Skylight Bridge, stop the bridge if running. Find the XIAO under **Connected XIAOs**,
   authorize it, and use **Assign role → Printer light**. Select **Start bridge**.
4. Copy [the Home Assistant package](homeassistant/bambu_a1_light.yaml) into your
   configured packages directory. Replace the three example entity IDs in both
   the trigger and template with your printer's Print Status, Print Error, and
   Online entities. Add these entries to Home Assistant's `secrets.yaml` using the
   Streamer's bridge address and Skylight access token, then check the configuration
   and restart Home Assistant.

   ```yaml
   skylight_printer_status_url: "https://streamer.example.invalid:8788/printer/status/{{ light_state }}"
   skylight_printer_authorization: "Bearer YOUR_SKYLIGHT_ACCESS_TOKEN"
   ```

Home Assistant sends updates on state changes and every five seconds. The XIAO
shows no status after about 14 seconds without an update. The TV's standby settings
determine whether the bridge can receive heartbeats while the display is off.

| LED pattern | Printer status |
| --- | --- |
| Off | Idle |
| Solid | Preparing or printing |
| Two short flashes | Paused |
| One long flash | Finished |
| Rapid flashing | Print error or failed print |
| Three short flashes | Offline or no status |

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

# Save assignments together. Omit any slot to keep its current assignment.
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
`velux_bravia_authorization` in Home Assistant and restart Home Assistant to load it.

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
