# CarLink Navigator

Create a city-size extract (OSM XML) from OpenStreetMap, or convert an already
downloaded regional PBF with osmium:
```sh
osmium cat city.osm.pbf -o city.osm
python3 navigator/tools/pack.py city.osm city.carlink.zip
```
Copy the resulting ZIP to the phone. Select **Импорт офлайн-карты** in CarLink
and grant precise GPS access. Install an offline Russian TTS voice on the phone
for offline announcements. The package uses a local MapLibre GeoJSON source,
directed road graph and read-only SQLite address search. No map/geocoding or
routing server is required after import. One package is active at a time.
OpenStreetMap data © contributors, ODbL:
https://www.openstreetmap.org/copyright.

The 16 MiB map limit is intended for small extracts, not countries. The
routing graph is loaded on demand, released after route calculation, and
has a bounded search. Only simple node-based turn restrictions, static
access, one-way and approximate road speeds are supported at this stage.
Conditional access, via-way restrictions, lane guidance, road signs, traffic,
and live closures are not supported. Route guidance is experimental and
must not override traffic signs or road rules. GPS tracking and rerouting
require a valid location; offline voices depend on the device TTS engine.
No data is bundled or silently downloaded from public OSM tile servers.

Build:
```sh
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
cargo install cargo-ndk --version 3.5.4 --locked
sdkmanager "ndk;27.2.12479018"
cargo test --locked --manifest-path navigator/core/Cargo.toml
gradle :app:testDebugUnitTest :app:assembleDebug
```
