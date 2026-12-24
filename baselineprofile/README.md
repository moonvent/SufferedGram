# Baseline profiles and performance benchmarks

Run these commands from the project root when the signed-in Android 16 phone is unlocked. Use the same debug keystore that signed the installed release. The chat list should be long enough to scroll, and its first two chats should have messages. The first chat should have enough history for several flings.

On a fresh install, accept the first-launch disclaimer by hand before running either journey. Both journeys expect an accepted install.

Generate both profiles first, then run the benchmarks. The plugin saves `baseline-prof.txt` and `startup-prof.txt` under `app/src/release/generated/baselineProfiles/`. The startup rules cover launch through the initial chat list. The baseline rules also cover scrolling and opening chats. Normal release builds reuse the saved profiles.

```sh
./gradlew :app:generateReleaseBaselineProfile -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true
./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true
```

The benchmarks compare `CompilationMode.None()` with `Partial(BaselineProfileMode.Require)` for cold startup, chat-list scrolling and feed scrolling. Both modes use the same optimized APK and DEX layout. The comparison measures ART precompilation with that layout held constant. Find results and Perfetto traces under `baselineprofile/build/outputs/`.

AGP 9.5.3 reads the leave-installed property from Gradle project options. Its connected test task passes the inverse as the uninstall-after-run setting. The project also disables uninstalling incompatible APKs. Both target APKs use `com.murbenchik.sufferedgram`, the same version code as release and the same debug signing configuration. On API 34 and higher, Macrobenchmark 1.5.0 resets compiled code and clears ART profiles in place. The tests leave the last target APK installed and normal feed viewing can mark messages read.

To rebuild and inspect the Compose compiler stability report locally, run `./gradlew :app:compileReleaseKotlin --rerun -PcomposeReports`. The output is under `app/build/compose-reports/`.
