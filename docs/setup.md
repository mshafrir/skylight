# Hardware and deployment

## Signal path

Home Assistant sends authenticated HTTP or HTTPS requests to Skylight Bridge on
an Android TV. The app sends serial commands over USB to the XIAO assigned to the
requested role.

For skylights, each controller sends commands over 2.4 GHz io-homecontrol. The
two-board setup was tested on a Sony BRAVIA 4K VH21 running Android 12 with the
XIAOs connected to its USB-A ports.
Place the TV and boards within radio range of the skylights.

In the HTTPS deployment, local DNS points the certificate hostname to the TV.
Caddy can issue and renew that certificate through a DNS challenge from a separate
Proxmox container. Home Assistant reaches the TV directly. The deployment timer
uses ADB only when a certificate needs installing. A computer used to set up the
bridge can be shut down during normal operation.

Each skylight has its own VELUX KLI 311 wall switch. These are the US 2.4 GHz models
(FCC ID XSG831641). The LEFT wall switch still worked after the bridge was tested.

## Skylight controller boards

The boards are **Seeed Studio XIAO MG24 (plain, non-Sense)** with a Silicon Labs
**EFR32MG24B220F1536IM48**. The USB debug probe can report a name containing
“(Sense)” even on these boards. The build targeted that exact part, and the
controllers were flashed over USB-C using the onboard CMSIS-DAP debug interface.

The installed controller firmware exposes a USB CDC ACM serial interface as
`2886:0062`. Skylight Bridge uses **115200 baud, 8 data bits, no parity, one stop bit**
and asserts DTR. It requests status with `velux skylight status` and reads the JSON
response. Each controller uses its **skylight** slot. The blind slot is unused.

| Board | Assignment in the tested setup |
| --- | --- |
| LEFT | Authorized for USB on the TV and assigned to **Left skylight** |
| RIGHT | Authorized for USB on the TV and assigned to **Right skylight** |
| Spare | Unassigned |

Both controllers share the same USB vendor and product IDs. The app binds each
role by **USB serial number**. If Android asks for USB permission after reconnecting
a board, approve the TV's prompt to restore its saved role.

## Printer light on Google TV Streamer

The printer light was tested on a Google TV Streamer (4K) running Android 14. A
powered USB-C hub connected the Streamer to the XIAO MG24 with a USB data cable.
The XIAO runs the [A1 status light sketch](../firmware/A1StatusLight/A1StatusLight.ino)
and is assigned to **Printer light**. The sketch uses the same USB serial settings
as the skylight controllers. It receives a single status letter followed by a
newline and echoes the letter after accepting it.

The Bambu Lab integration supplies the printer's state to Home Assistant. The
[printer-light automation](../README.md#bambu-a1-status-light) forwards the state to
the Streamer on changes and every five seconds. The XIAO flashes three times after
about 14 seconds without a fresh update. The computer used to install the app can
be shut down once the automation and bridge are running.

For wireless ADB on the Streamer, enable **Wireless debugging** in Developer
options. Select **Pair device with pairing code** and use the port in the pairing
dialog. After pairing, connect using the separate port shown on the main Wireless
debugging screen.

```sh
adb pair STREAMER_IP:PAIRING_PORT
adb connect STREAMER_IP:DEBUGGING_PORT
adb -s STREAMER_IP:DEBUGGING_PORT install -r app/build/outputs/apk/debug/app-debug.apk
```

Open Skylight Bridge from Apps and check the version in the bottom-right corner.
After an update, select **Start bridge** if the app shows **Bridge stopped**. Use the
same signing key for updates so Android can keep the existing app data.

## Verify the installed bridge

Connect to the TV from a machine on the LAN with authorized ADB access.
Replace `bravia.example.invalid` with the TV's LAN address or hostname.

```sh
adb connect bravia.example.invalid:5555
adb -s bravia.example.invalid:5555 shell am broadcast \
  -n local.skylight.bridge/.BridgeAdminReceiver \
  -a local.skylight.bridge.MANAGE --es command status
```

With the bridge running, expect `running: true` and `connected: true` for each
assigned slot. An HTTPS-only configuration reports `https_port: 8788` and
`http_enabled: false`. The general `port` field identifies the optional HTTP
listener, even when that listener is disabled.

Enable **Start on boot** to restart the listener after a TV reboot when at least
one assigned board is present and Android has already granted USB access. If the
bridge is stopped, check USB permission and start it in the app or with the
[ADB start command](../README.md#manage-with-adb).

Check `GET /health` with the bearer token for listener and board availability.
An authenticated `GET /left/status` or `GET /right/status` should return HTTP
200 and `paired: true` for the corresponding controller. These checks send no
movement commands.

For the printer light, check the Home Assistant automation traces and confirm
the LED matches the printer state. A POST to `/printer/status/{state}` returns
HTTP 204 after the board acknowledges it.

## Home Assistant handoff

Use the [Home Assistant YAML example](../homeassistant/velux_left_bravia.yaml) and
[setup instructions](../README.md#home-assistant-yaml) to configure the health
sensor, position sensors, and covers. Keep the bridge bearer token in Home
Assistant's `secrets.yaml`. With HTTPS enabled, every resource and command URL uses
the same certificate hostname and port. The LEFT and RIGHT requests use separate
paths.

In the tested HTTPS deployment, Home Assistant resolved the certificate hostname
to the TV, verified the certificate, and received HTTP 200 from health and both
status endpoints. After HTTP was disabled, the health sensor reported `healthy`
and both position sensors still refreshed. These checks verify connectivity and
the positions reported by the boards.

Position sensors poll every 300 seconds. They report the last target sent or heard
by each board. Confirm actual travel at the skylight during setup, and keep
unattended opening out of Home Assistant automations because of rain.

### Troubleshoot a failed update

| Symptom | Check |
| --- | --- |
| Home Assistant reports `unavailable` | Confirm the TV is reachable. Check the certificate hostname from Home Assistant's network and confirm it resolves to the TV. Check the served certificate and the bridge listener. |
| An authenticated request returns `401` | Check the bearer token and Home Assistant secret. After rotating the token, update the secret and reload the affected Home Assistant configuration. |
| Health reports `degraded` or a status request returns `503` | Check the slot in the TV app, reseat the USB data cable, and approve Android's USB prompt if shown. |
| Printer light repeats three short flashes | Check that Skylight shows **Bridge running**, the XIAO is connected as **Printer light**, and the Home Assistant automation is succeeding. The same pattern appears when Home Assistant reports the printer offline. |
| Both slots report connected but a skylight does not move | Confirm the intended board is assigned to that slot and the TV is within radio range. A healthy bridge confirms USB access. |
| Caddy has a new certificate but Home Assistant still sees the old one | Check the [certificate deployment timer and ADB authorization](../deploy/caddy/README.md#verify-and-recover). |
