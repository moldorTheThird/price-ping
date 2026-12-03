# Price Ping

Copyright 2026 the Price Ping authors. Licensed under the PolyForm Noncommercial License 1.0.0.

## Third-party notices

Price Ping's own code and documentation are under the [PolyForm Noncommercial License 1.0.0](LICENSE). The items below are not covered by it.

## Libraries (downloaded by Gradle, not copied into this repository)

| Library | Licence |
|---|---|
| AndroidX (Compose, Activity, Core, Lifecycle, Navigation, WorkManager, DataStore, Room) | Apache-2.0 |
| Kotlin and kotlinx.coroutines | Apache-2.0 |
| OkHttp | Apache-2.0 |
| jsoup | MIT |
| org.json (desktop lab only) | Public domain |
| JUnit 4 (tests only) | EPL-1.0 |
| Robolectric (tests only) | MIT |

The Gradle wrapper (`gradlew`, `gradle/wrapper/`) is Apache-2.0.

## Review wording model

`app/src/main/java/com/dealhunter/app/engine/TextModel.kt` holds weights for about 1,100 words and phrases, fitted on the data sets
below. The data sets themselves are not in this repository.

| Data set | Licence |
|---|---|
| Flowerly "modern-fake-reviews" and "-glm" (2026) | CC-BY-4.0 (attribution: Flowerly) |
| GESIS "Human and AI deception in online reviews" (Netze et al., 2026) | MIT |
| Salminen et al. 2022, "Creating and detecting fake reviews of online products" | Licence of the data set not confirmed |
| Ott et al. 2011 / 2013 deceptive opinion spam corpus | Reported inconsistently (CC BY-NC-SA by some sources, CC0 by one mirror); not confirmed |

If you need certainty, for example for commercial use, check the last two with their authors, or refit the model without them
(`lab reviewfit`) before relying on it.

## Store names and pages

Store names and trademarks belong to their owners. This project is not affiliated with or endorsed by any of them. The app reads
public web pages on the user's own device; whoever runs or distributes it is responsible for following each site's terms. Saved copies
of store pages are deliberately not part of this repository.
