# ViloSub Pro release checklist

## P10-specific regression checks
- [ ] Stop during a partial audio frame; verify the tail is submitted before `session.close`.
- [ ] Verify final translated audio deltas play before `AudioTrack` release.
- [ ] Verify drain timeout does not block audio playback.
- [ ] Verify abrupt mobile WebSocket disconnect cancels the upstream session promptly.
- [ ] Verify all 13 realtime target languages match the backend allowlist.

## Automated gates
- [ ] GitHub Actions backend-tests passes.
- [ ] GitHub Actions android-build passes.
- [ ] Debug APK artifact can be downloaded from Actions.

## Device gates (must be tested on real Android devices)
- [ ] Android 10+ playback capture permission flow.
- [ ] Test allowed source app and source app that blocks playback capture.
- [ ] Confirm no audio is captured from calls/protected playback.
- [ ] Test foreground notification and stop action.
- [ ] Test overlay permission, app background/foreground, rotation.
- [ ] Test network loss, backend timeout, invalid token, provider quota.
- [ ] Measure speech-to-translation latency (p50/p95) in noisy and clean conditions.
- [ ] Verify TTS voices installed for all advertised target languages.
- [ ] Confirm battery, thermal and memory behavior over a 30-minute session.

## Production gates
- [ ] Use per-user auth rather than one shared bearer token.
- [ ] Add server-side rate limits and quota enforcement.
- [ ] Add account deletion and retention controls.
- [ ] Add privacy notice and explicit consent for sending audio to cloud.
- [ ] Sign release APK with a private keystore stored outside source control.
- [ ] Never commit API keys, signing keys, or user audio.


## P11 additional verification
- [ ] Verify Android queue overload behavior under throttled network on a physical device.
- [ ] Verify queued PCM is sent before `session.close` under packet delay.
- [ ] Verify no reconnect loop starts duplicate MediaProjection capture sessions.
- [ ] Confirm CI Android `assembleDebug` and `testDebugUnitTest` pass.


## P12 additional lifecycle checks
- [ ] Confirm explicit stop, MediaProjection revocation, read-loop error and service destruction all enter the same idempotent cleanup path.
- [ ] Verify AudioRecord.read exits before AudioRecord.release on a physical Android device.
- [ ] Verify notification and foreground-service behavior on Android 13–15.
- [ ] Verify repeated start/stop cycles do not leave a capture thread or foreground notification alive.


## P13 additional acceptance checks

- [ ] Start capture, stop it while PCM is being read, and confirm the final frame is published before pipeline drain.
- [ ] Repeatedly tap Start; confirm only one MediaProjection session and one AudioRecord reader exist.
- [ ] Deny microphone permission; confirm a clear message and no foreground service is started.
- [ ] Grant microphone permission; confirm the screen-capture consent prompt follows automatically.
- [ ] Revoke MediaProjection from Quick Settings; confirm the reader exits, resources release, and UI returns to stopped state.
- [ ] Stop while screen is locked; confirm no main-thread hang and no leaked foreground notification.
- [ ] Run `testDebugUnitTest` and `assembleDebug` on GitHub Actions before distributing an APK.
