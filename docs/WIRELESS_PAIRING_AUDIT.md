# Wireless pairing and maintenance audit

## Scope

This document records the implementation constraints for the Android 11/13
phone-to-phone workflow. It is deliberately separate from the upstream
README until the feature is implemented and tested.

## Existing architecture

- The Android app is Java with XML layouts and a MainActivity-centred connection flow.
- ADB is a bundled native executable (libadb.so) launched through AdbHelper;
  its local server uses port 5137.
- The current app is an ADB host/client. It can issue adb pair against a
  target's _adb-tls-pairing._tcp endpoint, then adb connect to the target's
  separate _adb-tls-connect._tcp endpoint.
- scrcpy remains the transport/control layer after ADB authorizes the target.
- The manifest now declares CHANGE_WIFI_MULTICAST_STATE, needed when the
  app acquires a multicast lock for mDNS discovery.

## Critical protocol distinction

Android Wireless debugging's QR workflow is not equivalent to generating a
QR code containing an IP address. The QR payload identifies an ADB pairing
service and carries a short-lived pairing secret. A working QR host flow also
needs the corresponding pairing service/protocol endpoint and mDNS
advertisement. Simply rendering WIFI:T:ADB;S:...;P:...;; without implementing
that endpoint would create a QR that cannot pair anything.

The existing adb pair HOST:PORT CODE command is the client-side pairing path.
It does not, by itself, turn this app into the QR pairing host that the target
phone scans. This is the main architectural gap to solve before UI wiring.

## Implementation status (first QR build)\n\nThe first implementation is now present on the feature branch. It uses the Android ADB wireless pairing protocol through Ernest-su/adb v0.4.0, generates the AOSP-compatible QR payload, discovers the pairing and connection services through NSD/mDNS, and then reconnects through the bundled native ADB client. A custom key provider reads the existing native ADB RSA private key so pairing and the subsequent native ADB connection use the same identity. The debug build has a separate application ID and ADB/scrcpy local ports so it can coexist with the upstream app. JVM parser tests and an ARM64 debug APK build passed in GitHub Actions. Physical Android 11/13 pairing and scrcpy control are still pending device validation.\n\n## Planned implementation sequence

1. Keep USB and the existing manual IP/port path working.
2. Introduce a small wireless-pairing component with explicit lifecycle,
   cancellation, timeout, and state reporting.
3. Implement the QR pairing host protocol and advertise the pairing service
   using Android NSD/mDNS. Use a reviewed ADB pairing implementation rather
   than inventing cryptography.
4. Generate a standards-compatible WIFI:T:ADB;S:<service>;P:<secret>;; QR
   only while the pairing service is alive. Use a cryptographically secure
   random secret and expire it on stop, timeout, or successful pairing.
5. Discover the target's TLS connection service after pairing; do not reuse
   the pairing port as the connection port.
6. Hand the resulting host/port to the existing ADB/scrcpy connection flow.
7. Test both directions and both OS versions: Android 11 and Android 13.
8. Add unit tests for parsing/state transitions and CI builds before producing
   a user-testable APK.

## Security requirements

- Never log QR secrets, pairing passwords, private ADB keys, or pairing codes.
- Do not persist QR pairing secrets.
- Keep ADB private-key storage private to the app and exclude it from cloud
  backup before changing its storage path.
- Stop NSD discovery/advertisement and release multicast locks on every exit
  path, including Activity recreation and errors.
- Treat discovered mDNS service names, addresses, and ports as untrusted input.
- Do not silently fall back from TLS wireless debugging to legacy TCP/5555.

## UI direction

Add a dedicated "Conexión inalámbrica" entry near the existing address field.
The screen should offer:
- "Mostrar QR" as the primary host-side flow;
- a manual pairing-code path as a fallback;
- a visible pairing countdown/state and a cancel action;
- a separate "Conectar por IP y puerto" legacy path;
- clear errors that distinguish discovery, pairing, TLS connection, and
  scrcpy startup.

Keep the current dark blue/charcoal visual language and native XML views.
Avoid adding a Compose/Material redesign or unrelated runtime dependencies.

## Current known maintenance findings

- AdbHelper.parseCommandArgs previously treated single and double quotes as
  interchangeable, did not preserve empty quoted arguments, and did not
  support escaped characters. This branch replaces it with a small parser
  and adds regression tests.
- ExecUtil contains process waits that need bounded execution and stream
  draining. Changes should be isolated and tested because ADB server startup,
  pairing, and terminal commands have different expected lifetimes.
- The current workflow is manual-only. A separate verification workflow is
  added for pull requests and feature branches; it runs JVM tests and builds
  a debug APK.
