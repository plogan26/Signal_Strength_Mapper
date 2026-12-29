# Signal Mapper

Records your cellular signal together with GPS while you travel, and shows it on a map, so you can see what the signal was at any point on your route.

Android 10 or newer. No Google Play Services. The map background needs a free CARTO key (see below). Trips stay on the phone, and the only network traffic is map tiles from CARTO.

## Build and install

You need [Android Studio](https://developer.android.com/studio).

1. Clone this repository or download and unzip it, then in Android Studio choose **File > Open** and pick the project folder.
2. **Set the Gradle JDK to JDK 21.** Gradle 8.7 can't run on JDK 25, which may be what your Android Studio uses by default.
   - Open **Settings > Build, Execution, Deployment > Build Tools > Gradle** (on a Mac, Settings is in the **Android Studio** menu).
   - Under **Gradle JDK**, pick a JDK 21. If there isn't one, choose **Download JDK...** and select version 21.
3. Let the Gradle sync finish. Accept if it offers to install Android SDK 34.
4. On the phone, turn on **Developer options > USB debugging**, plug it in, and press **Run**.

If Android Studio offers to upgrade the Android Gradle Plugin, decline. The versions here are chosen to work together.

### Build a debug APK

Choose **Build > Build APK(s)** (in some versions, **Build > Build App Bundle(s) / APK(s) > Build APK(s)**), then click **locate** in the message that appears. The file is `app/build/outputs/apk/debug/app-debug.apk`.

From a terminal, with JDK 21 as `JAVA_HOME`: `./gradlew assembleDebug` (`gradlew.bat assembleDebug` on Windows).

To install it, copy the APK to the phone and open it, allowing installs from that source when asked. Or run `adb install -r app-debug.apk`.

The project includes its own debug signing key, so an APK built on any computer can update an installed one and keep your trips. The key is not secret. Don't use it to publish the app.

## Add the map key

Since September 2026, CARTO sends an "API KEY REQUIRED" image instead of a map unless requests carry a key. Everything else in the app works without one, on a plain background.

1. In the app, tap the key icon at the top right, then **Get a key**. Or open <https://carto.com/basemaps/apikey/>.
2. Get the key from CARTO. It is free for non-commercial use up to 5 million map tiles a month.
3. Tap the key icon again, paste the key and press **Save**. The app checks it with CARTO and tells you if it works.

The key is stored only on the phone and sent only to CARTO.

## Before your first trip

**Samsung phones:** set the battery setting to Unrestricted, or the phone may stop the recording when the screen is off. Go to **Settings > Apps > Signal Mapper > Battery > Unrestricted**.

On any phone, turn off Battery Saver / Power saving while recording. It can pause GPS when the screen is off.

When asked for location, choose **While using the app** with **Precise** on. "Allow all the time" is not needed.

## Using it

- **Start / Stop** records one trip. You can leave the app or turn off the screen. The notification shows the current signal, network type and point count, and has its own Stop button.
- **The dropdown** picks what is shown: Today, Last 7 days, Last 30 days, All time, or one trip.
- **Tap the route** to see the signal at the nearest point.
- **Fit** zooms to everything shown.
- **CSV** shares the points shown as a spreadsheet file.
- **Delete** appears when a finished trip is selected.

## Tuning

All in `app/src/main/java/com/signalmapper/app/Tuning.kt`:

| Constant | Default | Meaning |
|---|---|---|
| `MIN_UPDATE_TIME_MS` | 5 s | Minimum time between points |
| `MIN_UPDATE_DISTANCE_M` | 15 m | Minimum movement between points |
| `MAX_ACCURACY_M` | 50 m | GPS fixes less accurate than this are discarded |
| `SIGNAL_POLL_MS` | 5 s | How often the signal is re-read |
| `BREAK_AFTER_MS` | 2 min | Longer gaps than this break the route line |
| `BREAK_AFTER_M` | 1 km | Longer jumps than this break the route line |
| `TAP_RADIUS_DP` | 40 dp | How close to the route a tap must be |
| `LINE_WIDTH_DP` | 5 dp | Route line width |
| `MAX_FIT_ZOOM` | 17 | Closest zoom used by Fit |

Colors and level names are in the `Level` list in `Model.kt`.

## Good to know

- **Nothing is saved while you stand still**, or where there is no GPS, such as in tunnels.
- **Network type is worked out from which radios report a signal**, because asking Android directly would need the phone permission. It can differ from the status bar icon, which on some carriers shows 5G when the phone is really on LTE.
- **On 5G NSA, dBm and level are from the LTE cell**, as with Android's own signal bars.
- **dBm is not comparable between network types.** -100 dBm is fair on LTE but poor on 3G, so the level (color) is the better guide.
- **With two SIMs**, the one used for mobile data when you press Start is recorded.
- **An interrupted recording** (phone restarted, app killed) keeps its points, but you have to press Start again.
- **Uninstalling the app deletes all trips.** They are not backed up, so export a CSV first.
- **Map tiles** are from [CARTO](https://carto.com/basemaps), with data from OpenStreetMap contributors. CARTO's [terms](https://carto.com/legal/basemap-terms/) apply, with a lower free limit for commercial use.
