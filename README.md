# Traceway

An Android app that tracks which streets you have driven, for example to plan Street View recording.
Tap **Start**, drive, tap **Stop**. The streets you have driven are drawn green on the map and stay there
between trips, so you can see what is left.

## Features

- Projects (e.g. one per town), each with its own tracks and distance
- Start/Stop button; tracking runs in a foreground service (keeps going with the screen locked)
- OpenStreetMap map via [osmdroid](https://github.com/osmdroid/osmdroid), no API key needed
- Green tracks drawn about half a street wide and slightly transparent at any zoom level, with arrows showing the direction driven
- Filters out inaccurate GPS fixes (> 25 m) and jumps (> 400 m)
- Heading-up mode: a compass button turns the map so the driving direction is always up, like a car GPS
- Distance for the current trip and in total
- Export a project's tracks as GPX
- No account, no cloud: tracks are stored only on the phone

The app's interface is in Norwegian.

## Build

Requires JDK 17+ and the Android SDK (platform 35).

```sh
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

## Tips

Battery optimization on some phones (Samsung, Xiaomi and others) can stop tracking in the background.
Set Traceway's battery usage to "Unrestricted".

## License

MIT, see [LICENSE](LICENSE). Map data © OpenStreetMap contributors.
