# Hardware and deployment

## Signal path

Home Assistant sends authenticated HTTPS requests directly to Skylight Bridge on
an Android TV. Each assigned XIAO connects to the TV over USB and controls its
nearby skylight over 2.4 GHz io-homecontrol. The two-board setup was tested on a
Sony BRAVIA 4K VH21 running Android 12 with the XIAOs connected to its USB-A ports.
Place the TV and boards within radio range of the skylights.

In the HTTPS deployment, local DNS points the certificate hostname to the TV.
Caddy can issue and renew that certificate through a DNS challenge from a separate
Proxmox container. Home Assistant reaches the TV directly. The deployment timer
uses ADB only when a certificate needs installing. A computer used to set up the
bridge can be shut down during normal operation.

Each skylight has its own VELUX KLI 311 wall switch. These are the US 2.4 GHz models
(FCC ID XSG831641). The LEFT wall switch still worked after the bridge was tested.

## XIAO configuration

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
| LEFT | Authorized for USB on the TV and assigned to LEFT |
| RIGHT | Authorized for USB on the TV and assigned to RIGHT |
| Spare | Unassigned |

Both controllers share the same USB vendor and product IDs. The app binds LEFT and
RIGHT by **USB serial number**, so moving a board to another USB port cannot swap its
logical assignment. If Android asks for USB permission after reconnecting a board,
approve the TV's prompt before checking the assignment.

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

Enable **Start on boot** to restart the listener after a TV reboot when a board
is connected and USB access is available. You can also start the service from the
app or with the [ADB start command](../README.md#manage-with-adb).

Check `GET /health` with the bearer token for listener and board availability.
An authenticated `GET /left/status` or `GET /right/status` should return HTTP
200 and `paired: true` for the corresponding controller. These checks send no
movement commands.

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
| The HTTPS health request returns `401` with a configured token | Check the bearer token and Home Assistant secret. If the token was rotated, update the secret and restart Home Assistant. |
| Health reports `degraded` or a status request returns `503` | Check the slot in the TV app, reseat the USB data cable, and approve Android's USB prompt if shown. |
| Both slots report connected but a skylight does not move | Confirm the intended board is assigned to that slot and the TV is within radio range. A healthy bridge confirms USB access. |
| Caddy has a new certificate but Home Assistant still sees the old one | Check the [certificate deployment timer and ADB authorization](../deploy/caddy/README.md#verify-and-recover). |
