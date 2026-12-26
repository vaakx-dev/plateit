# plate<img src="docs/portion.svg" alt="it" width="40" align="absmiddle">

An offline food diary for Android. Your diary stays on your phone. No account or subscription needed.

<p>
  <img src="docs/screenshots/today.png" width="31%" alt="Today’s meals and calories in the example diary">
  <img src="docs/screenshots/nutrition.png" width="32%" alt="Calories by meal">
  <img src="docs/screenshots/weight.png" width="32%" alt="Weight over the example week">
</p>

## What you can do

- Choose from common Australian foods or save your own foods and meals. For recipes, use the cooked weight to work out each portion.
- Scan barcodes, search by voice or take a photo of a nutrition label for reference. Online barcode lookup through Open Food Facts is optional.
- Plan meals for the week, see a breakdown of your nutrients and read weekly reports.
- Track weight and measurements on graphs. Set meal and measurement reminders on your phone.
- Sync with Health Connect if you like. Lock the diary with your phone’s PIN, fingerprint or face unlock.
- Import your MyFitnessPal history and move your diary between phones with a password-encrypted backup.

## Install

On Android 8 or newer, [download the test APK](https://github.com/vaakx-dev/plateit/releases/download/v0.1.0/plateit-v0.1.0-debug.apk), open it and tap **Install**.

This is a debug build for testing. Choose **Explore an example week** to try it without entering personal information. Back up your diary before uninstalling.

## Updates

In **About**, choose **Release** for everyday use or **Dev** to try new changes early, and install updates right in the app.

## Build

With JDK 21 and Android SDK 37.2 installed, run `./gradlew assembleDebug` (Windows: `.\gradlew.bat assembleDebug`). The APK is in `app/build/outputs/apk/debug/`.

## Food data

The built-in catalogue is adapted from the [Australian Food Composition Database, Release 3](https://www.foodstandards.gov.au/science-data/food-nutrient-databases/afcd/data-files) by Food Standards Australia New Zealand (FSANZ). The [FSANZ licence](https://www.foodstandards.gov.au/science-data/monitoringnutrients/afcd/datauserlicenceagreement) is based on CC BY-SA 3.0 Australia. See [changes and limitations](app/src/main/assets/AFCD.txt).

## License

No licence has been granted for reuse of the app’s source code.
