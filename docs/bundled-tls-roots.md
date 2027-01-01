# Bundled TLS roots: provenance and refresh

The app bundles the Mozilla root CA certificate set as a PEM asset at
`app/src/main/assets/cacert.pem` and builds its TLS trust manager from it
(`data/Tls.kt`), paired with the Conscrypt security provider installed at
app startup.

## Why both are needed

The app's minSdk is 24 (Android 7.0). Android 7 has two independent TLS
gaps against a modern server:

1. Its platform TLS stack cannot negotiate current ECDSA server
   certificates. The server's edge certificate renewed as ECDSA P-384 on
   2026-12-31 and every connection from Android 7 died during the
   handshake, before any HTTP request was sent. Conscrypt
   (`org.conscrypt:conscrypt-android`) replaces the TLS implementation
   for the whole process and fixes this part.
2. Its platform root store lacks the current generation of root CAs (for
   example ISRG Root X1), so even with Conscrypt, certificate validation
   fails. The trust manager must therefore come from the bundled roots,
   not the platform store.

Both are wired in `data/Tls.kt`, gated by Android version: on API 29 and
above nothing is applied (the platform TLS stack and platform root store
stay exactly as they are, so modern devices are unaffected beyond APK
size); below API 29, `install()` inserts Conscrypt at the top of the
provider list and builds the trust manager from the asset, before any
network code runs in `Application.onCreate`.

The app talks HTTPS two ways, and both get the bundled factory:

- The OkHttp clients (Settings' connection probes, the agent send
  client, the sync engine's CouchDB client) call `Tls.configure()` on
  their builder, which is a no-op when the bundle was not installed.
- Everything riding HttpsURLConnection (the music server API in
  `MusicServerClient`: manifest, art, downloads, audio streaming, plus
  the player's stream data source) uses the process default socket
  factory that `install()` sets.

OkHttp's default hostname verification is touched nowhere, and
HttpsURLConnection's default hostname verifier is untouched too; nothing
anywhere accepts all certificates or names. If the setup fails below
API 29, startup continues on the platform stack.

## Where the bundle comes from

`cacert.pem` is the curl project's packaging of the Mozilla root CA set,
downloaded from:

    https://curl.se/ca/cacert.pem

It is generated weekly from Mozilla's NSS `certdata.txt` (the same source
Firefox uses). Each download has a published SHA-256 beside it:

    https://curl.se/ca/cacert.pem.sha256

Always verify the hash before committing the asset. The installed asset
is the verified bundle stripped to bare certificate blocks: the Mozilla
header comment would make the JVM certificate factory read the file as a
PKCS#7 structure and yield zero certificates (Android's parser tolerates
it, the JVM's does not, and the unit test parses the asset on the JVM).
The `cacert.pem.sha256` sidecar pins the upstream bundle the asset came
from, not the stripped file.

## How to refresh (mechanical)

Run the script; it downloads, hash-verifies against the publisher's
file, strips the bundle, and installs the asset and sidecar, failing
without installing anything if the checksum disagrees:

    ./scripts/refresh-mozilla-roots.sh

Then:

1. Review the diff (certificates added and removed).
2. Add a row to the table below (date, bundle provenance, cert count,
   upstream bundle hash).
3. `./gradlew testDebugUnitTest`: the `TlsTest` unit test parses the
   asset and asserts it still carries the current generation of roots
   (ISRG Root X1, the Google Trust Services roots); an empty, truncated,
   or stale asset fails there.
4. Release as usual.

## Refresh history

| Date       | Bundle                      | Certs | SHA-256 (first 12) |
|------------|-----------------------------|-------|--------------------|
| 2027-01-01 | Mozilla as of 2026-12-03    | 113   | e356a5219f23       |
