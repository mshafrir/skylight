#!/usr/bin/env bash
set -euo pipefail
umask 077

: "${BRAVIA_ADB_TARGET:?Set the Bravia ADB host and port}"
: "${BRAVIA_HTTPS_HOST:?Set the hostname on the Bravia certificate}"
: "${BRAVIA_HTTPS_PORT:?Set the Bravia HTTPS port}"
: "${CREDENTIALS_DIRECTORY:?Run with systemd certificate credentials}"
: "${STATE_DIRECTORY:?Run with a private systemd state directory}"
: "${RUNTIME_DIRECTORY:?Run with a private systemd runtime directory}"

mode=${1:-}
case "$mode" in
    ""|--reapply) ;;
    *) printf 'Unsupported certificate deployment option.\n' >&2; exit 2 ;;
esac

cert="$CREDENTIALS_DIRECTORY/server.crt"
key="$CREDENTIALS_DIRECTORY/server.key"
candidate="$RUNTIME_DIRECTORY/candidate.p12"
previous="$STATE_DIRECTORY/last-good.p12"
service=local.skylight.bridge/.BridgeService
receiver=local.skylight.bridge/.BridgeAdminReceiver
adb=(timeout 15 adb -P 5038)
device=("${adb[@]}" -s "$BRAVIA_ADB_TARGET")
server_started=false

trap '
    rm -f "$candidate"
    if "$server_started"; then
        "${adb[@]}" kill-server >/dev/null 2>&1 || true
    fi
' EXIT

openssl verify -purpose sslserver -verify_hostname "$BRAVIA_HTTPS_HOST" \
    -untrusted "$cert" "$cert" >/dev/null
openssl x509 -checkend 86400 -noout -in "$cert" >/dev/null
if ! cmp -s <(openssl x509 -in "$cert" -pubkey -noout) <(openssl pkey -in "$key" -pubout); then
    printf 'The certificate and private key do not match.\n' >&2
    exit 1
fi

expected="$(openssl x509 -noout -sha256 -fingerprint -in "$cert")"
openssl pkcs12 -export -inkey "$key" -in "$cert" -keypbe PBE-SHA1-3DES \
    -certpbe PBE-SHA1-3DES -macalg sha1 -passout pass: -out "$candidate"

served_fingerprint() {
    timeout 8 openssl s_client -connect "$BRAVIA_HTTPS_HOST:$BRAVIA_HTTPS_PORT" \
        -servername "$BRAVIA_HTTPS_HOST" -verify_hostname "$BRAVIA_HTTPS_HOST" \
        -verify_return_error </dev/null 2>/dev/null | openssl x509 -noout -sha256 -fingerprint
}

https_ready() {
    local code
    code="$(curl --noproxy '*' --silent --show-error --max-time 5 --proto '=https' \
        --output /dev/null --write-out '%{http_code}' \
        "https://$BRAVIA_HTTPS_HOST:$BRAVIA_HTTPS_PORT/health")" && [[ "$code" == 401 ]]
}

remember_identity() {
    install -m 600 "$candidate" "$previous.next"
    mv -f "$previous.next" "$previous"
}

admin() {
    local output
    output="$("${device[@]}" shell am broadcast -n "$receiver" \
        -a local.skylight.bridge.MANAGE --es command "$1")" || return
    if [[ "$output" != *"Broadcast completed: result=0"* ]]; then
        printf 'Bridge management rejected %s.\n' "$1" >&2
        return 1
    fi
    printf '%s\n' "$output"
}

install_identity() {
    "${device[@]}" shell -T content write \
        --uri content://local.skylight.bridge.tls/identity < "$1" || return
    admin install_tls >/dev/null
}

restart_bridge() {
    "${device[@]}" shell am stopservice -n "$service" >/dev/null 2>&1 || true
    sleep 1
    "${device[@]}" shell am start-foreground-service -n "$service" \
        -a local.skylight.bridge.START >/dev/null
}

live="$(served_fingerprint 2>/dev/null || true)"
if [[ "$live" == "$expected" ]] && https_ready; then
    remember_identity
    if [[ -z "$mode" ]]; then
        printf 'Bravia already serves the current certificate.\n'
        exit 0
    fi
fi
if [[ ! -s "$previous" ]]; then
    printf 'No verified certificate is available for rollback.\n' >&2
    exit 1
fi

"${adb[@]}" start-server >/dev/null
server_started=true
"${adb[@]}" connect "$BRAVIA_ADB_TARGET" >/dev/null
if [[ "$("${device[@]}" get-state 2>/dev/null)" != device ]]; then
    printf 'Bravia ADB is unavailable or awaiting approval.\n' >&2
    exit 1
fi
status="$(admin status)"
if [[ "$status" != *'"running":true'* ]]; then
    printf 'The bridge was stopped. Leaving it stopped.\n'
    exit 0
fi

if ! install_identity "$candidate"; then
    printf 'The renewed certificate could not be staged or imported.\n' >&2
    exit 1
fi
if restart_bridge; then
    for _ in {1..8}; do
        if [[ "$(served_fingerprint 2>/dev/null || true)" == "$expected" ]] && https_ready; then
            remember_identity
            printf 'Installed and verified the renewed Bravia certificate.\n'
            exit 0
        fi
        sleep 2
    done
fi

printf 'The renewed certificate failed live verification. Restoring the previous certificate.\n' >&2
if ! install_identity "$previous" || ! restart_bridge; then
    printf 'Could not restore the previous certificate.\n' >&2
fi
exit 1
