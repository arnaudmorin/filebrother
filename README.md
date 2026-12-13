# FileBrother

A private file browser for your phone: a Go server shares a folder over TLS, and an
Android app browses, previews, downloads, uploads, shares and fuzzy-searches it.

## Server

Get `filebrother-server-<os>-<arch>` from the [latest release](../../releases/latest), then:

```sh
filebrother-server -root /srv/files -set-password   # set the password once
filebrother-server -root /srv/files                 # serve on :8080 (-addr to change)
```

It prints a certificate fingerprint at startup. Check it matches the one the app shows.
`-revoke-tokens` logs out every phone. Deleted files go to `<root>/.filebrother-trash/`.

## App

In [Obtainium](https://github.com/ImranR98/Obtainium), add this repository's URL.
Every push to `main` publishes a new signed release.

Then enter the server address and password, and trust the certificate.

## Build

```sh
make                       # server binaries + APK in dist/, built in Docker
make install RUN_NUMBER=N  # build the APK as version 1.0.N and install it over USB
```

The signing keystore is committed, so keep the repository private.

Bundles the [Nunito](https://fonts.google.com/specimen/Nunito) font (SIL OFL 1.1).
