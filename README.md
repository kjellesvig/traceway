# Traceway

Android-app som sporer hvilke gater du har kjørt, for eksempel for å planlegge Street View-opptak.
Trykk **Start**, kjør, trykk **Stopp**. Gatene du har kjørt tegnes grønne på kartet og blir liggende
mellom turene, slik at du ser hva som gjenstår.

## Funksjoner

- Start/Stopp-knapp, sporing i forgrunnstjeneste (fortsetter med låst skjerm)
- OpenStreetMap-kart via [osmdroid](https://github.com/osmdroid/osmdroid), ingen API-nøkkel
- Grønne spor med bredde omtrent som en gate, uansett zoomnivå
- Filtrerer bort unøyaktige GPS-punkter (> 25 m) og hopp (> 400 m)
- Distanse for turen og totalt
- Eksport av alle spor som GPX
- Ingen konto, ingen sky: sporene lagres bare på telefonen

## Bygg

Krever JDK 17+ og Android SDK (platform 35).

```sh
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

## Tips

Strømsparing på enkelte telefoner (Samsung, Xiaomi m.fl.) kan stoppe sporingen i bakgrunnen.
Sett batteribruk for Traceway til «Ubegrenset».

## Lisens

MIT, se [LICENSE](LICENSE). Kartdata © OpenStreetMap-bidragsytere.
