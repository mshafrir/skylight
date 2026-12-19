# Deploy renewed certificates to the Bravia

The timer runs on the Linux host or container that stores the renewed certificate.
If you already renew a dedicated TV certificate with a DNS challenge, use the
deployment steps below with that certificate's paths.

## Issue and renew with Caddy

1. Install Caddy with the Cloudflare DNS provider. Place the DNS API token in a
   root-readable `/etc/caddy/cloudflare.env` as `CLOUDFLARE_API_TOKEN`.
2. Copy [the certificate-only Caddy configuration](skylight-certificate.json) to
   `/etc/caddy/skylight-certificate.json`. Replace both example names with the TV's
   certificate hostname. Add a local DNS record for that hostname pointing to the TV.
3. Install and enable [the certificate-only service](caddy-skylight-certificate.service).
   It obtains and renews the certificate through Let's Encrypt using a DNS challenge
   and opens no HTTP or HTTPS listener. Use the resulting chain and key to provision
   the TV before enabling deployment.

## Deploy renewed certificates

Install ADB, OpenSSL, and curl. The Bravia must remain reachable over ADB from that
host. The Bravia checks a separate ADB key for this job. Approve that key once on
the TV and select **Always allow from this computer**.

1. Create the `skylight-deploy` system user and group with home directory
   `/var/lib/skylight-certificate-deploy`. Set the home and its `.android` directory
   to mode `0700`. Generate an ADB key in that directory as the service user.
2. Install `renew-bravia-certificate.sh` as
   `/usr/local/libexec/renew-bravia-certificate`. Install the systemd units under
   `/etc/systemd/system/`. Replace the two example `LoadCredential` source paths in the
   service with the actual Caddy paths to the full chain and private key.
3. Create `/etc/skylight-certificate-deploy.conf` with the values for this deployment:

   ```ini
   BRAVIA_ADB_TARGET=bravia.example.invalid:5555
   BRAVIA_HTTPS_HOST=skylight-bridge.example.invalid
   BRAVIA_HTTPS_PORT=8788
   ```

4. Run the service after the Bravia is already serving the certificate Caddy
   currently has. This seeds the rollback identity. Verify the dedicated ADB key
   is authorized and enable the timer.

The two `LoadCredential` inputs are copied into the service's private runtime
directory by systemd. The last verified PKCS#12 file is kept under its private
state directory. The job leaves a stopped bridge stopped. Use
`journalctl -u skylight-certificate-deploy.service` to see deployment results.

Limit the TV's ADB port to the deployment host on the LAN. If ADB is disabled, the
bridge still serves its current certificate over HTTPS. Turn ADB back on before
deployment is due. The [Home Assistant alerts](../../homeassistant/skylight_alerts.yaml)
can warn if the certificate actually served by the TV is nearing expiry.
