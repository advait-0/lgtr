# LGTR

<p align="center">
  <img src="docs/screenshots/logo.png" alt="LGTR" width="160">
</p>

Looks Good To Remote is an independent wireless remote for LG NetCast TVs from about 2009–2014.

The phone and the TV stay on the same Wi-Fi. The app finds the set, pairs with the 6-digit code the TV shows, and then sends keys over the NetCast remote connection.

## Features

- Find the TV on your Wi-Fi, or type its address if you already know it.
- Keep the real remote on the table. Power, directions, volume, channels, Back, Home, Mute, Exit, Input, and Settings are all here.
- Enter a channel on the number pad, and use the red, green, yellow, and blue keys the way the TV shows them.
- Rewind, pause, play, stop, and skip ahead.
- Drag a finger across the trackpad to move the pointer, and tap to click.
- When the TV asks you to type, type away with the on screen keyboard.
- Use a bright theme during the day and a dark theme at night.

## Screenshots

| Home | Remote |
| --- | --- |
| ![Home, with a saved TV, reconnect, forget, search, and an address button](docs/screenshots/home.png) | ![Remote, with the direction pad, transport keys, and trackpad](docs/screenshots/remote.png) |

## License

GNU General Public License v3. Copyright (C) 2026 Advait Dhamorikar.

You may sell copies. If you distribute the app, including a paid copy, you must offer the source of that version under GPLv3 and keep the copyright and author attribution.

## Build

Install JDK 17 and the Android SDK, then:

```
./gradlew assembleRelease
```

The release APK is minified. This project signs it with the debug key so it can be installed directly.
