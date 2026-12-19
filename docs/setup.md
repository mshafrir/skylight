# Hardware and deployment

## Signal path

Home Assistant sends authenticated HTTP requests to Skylight Bridge on an Android
TV. The TV talks to the XIAO over USB. The XIAO communicates with the nearby skylight
over 2.4 GHz io-homecontrol. This setup was tested on a Sony BRAVIA 4K VH21 (Android
12) with the XIAO connected to a USB-A port. Place the TV and board within radio
range of the skylight.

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

| Board | State at handoff |
| --- | --- |
| LEFT | Flashed, paired to LEFT, authorized and assigned on the TV |
| RIGHT | Flashed, unpaired and unassigned |
| Spare | Untouched |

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

With the bridge running on the TV, expect `running: true`, port `8787`, and LEFT
`connected: true` with its assigned board's USB serial. Enable **Start on boot** to
restart the listener after a TV reboot when the board is connected and USB access is
available. You can also start the service from the app or with the
[ADB start command](../README.md#manage-with-adb).
A paired LEFT controller should return HTTP 200 and `paired: true` from the
authenticated `GET /left/status` endpoint. Status checks send no movement commands.

## Home Assistant handoff

In the [LEFT configuration](../homeassistant/velux_left_bravia.yaml), replace
`bravia.example.invalid` with the TV's LAN address or a hostname Home Assistant
can resolve. Keep the bridge bearer token in Home Assistant's `secrets.yaml`.

After the Home Assistant restart, `sensor.velux_left_skylight_position` reported
`0%`, while `cover.velux_left_skylight` remained `unknown` after a sensor refresh
and template reload. Physical LEFT open, stop, and close were verified through the
Bravia before Home Assistant was configured. Movement from the Home Assistant cover
and position updates after wall-switch use are still unverified.

The sensor polls every 300 seconds. The reported position is the last target sent
or heard by the board. There is no live motor position telemetry. Keep unattended
opening out of Home Assistant automations because of rain.
