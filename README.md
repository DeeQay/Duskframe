<p align="center">
  <img src="docs/icon.svg" width="128" alt="Duskframe icon: a sunset that fades into black">
</p>

<h1 align="center">Duskframe</h1>

<p align="center">
  <b>Turn your favourite photo into a wallpaper where the person stands out and everything else fades into the dark.</b>
</p>

<p align="center">
  Android 13 or newer · No account · No ads · No internet permission
</p>

---

Most photos make busy wallpapers. The background fights with your clock and icons, and the crop often cuts people off.

Duskframe finds the person in your photo, frames them properly and lets the edges fade softly into black, white or any colour you like. It takes a few taps, and you can fine-tune everything if you want to.

## What you can do

- **Get a good crop without effort.** New photos are framed around the faces in them. Small faces in the background, like a picture on the wall, are ignored.
- **Fade the edges.** Add an oval or round vignette in any colour, and choose how big, strong and soft it is.
- **Blur the surroundings.** The blur can follow the vignette or have its own size.
- **Keep people bright and sharp.** Protect the person from the vignette, the blur or both.
- **Edit person and background separately.** Darken only the background, or brighten only the person.
- **Replace the background** with a single colour.
- **Start from a preset**, then turn its intensity up or down.
- **Change your mind.** Up to 100 undo steps, and your edits are still there when you reopen the photo.

## Your first wallpaper

1. Tap **Pick photo**, or share a picture to the app from your gallery.
2. Open **Presets** and tap a look you like.
3. Adjust it in the other tabs if you want.
4. Open **Apply wallpaper** and choose home screen, lock screen or both.

There you can also save the picture to your gallery or share it.

## Presets

| Preset | What it looks like |
| --- | --- |
| **Classic Oval** | A strong black oval around your subject |
| **Soft Fade** | A gentle fade to black |
| **Spotlight** | A tight, dark frame with all attention on the centre |
| **Dreamy** | A light vignette with soft blur |
| **Clean Blur** | Blurred surroundings, no dark edges |
| **White Fade** | A bright photo that fades to white |
| **Isolate** | The person on a black background |
| **Dim background** | A darker, less colourful background |

**None** takes you back to a neutral look, and **My edit** brings back your own last edit of that photo.

You can save your own presets and share them as a file. That file contains only the settings, never your photo. Is there a look you always use? Set it as your **Default Look** and every new photo starts with it.

## Handy gestures

| To do this | Do that |
| --- | --- |
| See the original photo | Hold the empty area next to the photo |
| Move or zoom the crop | Drag or pinch the photo in **Crop** |
| Move or resize the effect | Drag or pinch the photo in **Vignette** or **Blur** |
| See what counts as the person | Hold the photo in **Adjust** |
| Reset a slider | Tap its number |
| Type an exact value | Hold its number |

## Your photos stay yours

- **The app can't go online.** It has no internet permission, so it can't upload your photos.
- **Faces and people are detected on your phone.**
- **You choose the photos.** The app only gets the pictures you pick or share, not your whole gallery.
- **No location in the result.** Saved and shared pictures don't contain the location or camera data of the original.

## Good to know

- **First use:** Google Play services may download a small detection module once. Until it's ready, the app uses a simpler built-in one.
- **No person found?** Crop, vignette, blur and general adjustments still work. **Isolate**, **Dim background** and everything else that needs a person has no effect or is switched off.
- **Wallpaper format:** To set a wallpaper directly, use the portrait crop that matches your screen, usually 9:20. The formats 9:16, 4:5, 1:1 and Original are for saving and sharing.
- **Uninstalling deletes your projects.** Save finished pictures to your gallery first. Android's backup covers only your presets and settings.
- **Name:** On your phone the app is still called "Vignette Wall", its earlier name. Saved pictures are in `Pictures/Vignette Wall`.
- The app is in English and follows your light or dark theme.

## Install

There is no ready-made download yet. For now you need to build the app yourself, as described below.

---

# For developers

Duskframe is a native Android app written in Kotlin with Jetpack Compose and Material 3. The preview and the final picture are rendered on the GPU with AGSL shaders.

## Build

You need:

- JDK 21 (the version this was tested with)
- Android SDK with platform 36.1, found through `ANDROID_HOME` or a `local.properties` file
- On Windows: Git Bash, because the repository has no `gradlew.bat`

```bash
git clone https://github.com/DeeQay/duskframe.git
cd duskframe

# Create a debug key once. The build expects it in the project folder.
keytool -genkeypair -keystore debug.keystore -alias androiddebugkey \
  -storepass android -keypass android -keyalg RSA -keysize 2048 \
  -validity 10000 -dname "CN=Android Debug,O=Android,C=US"

./gradlew assembleDebug
```

The APK is then at `app/build/outputs/apk/debug/app-debug.apk` and is about 180 MB. Install it on a connected phone:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Release builds need your own signing key, set through `KEYSTORE_PATH`, `STORE_PASSWORD` and `KEY_PASSWORD`.

## Tests

```bash
./gradlew testDebugUnitTest
```

There are 160 unit tests. Run them on Linux, because some of them currently fail on Windows.

The app can also test itself on a real phone. **Settings > Diagnostics** runs 35 checks for rendering, crop, import, export, detection, speed and memory, and creates a report you can copy.

## How it works

1. **Import:** The photo is copied into a private project folder.
2. **Detection:** ML Kit finds faces and creates a mask of the person. If Google's subject segmentation isn't available, the app falls back to the bundled selfie segmentation.
3. **Face filter:** Faces that are much smaller than the main face are dropped, with stricter limits for faces outside the mask.
4. **Smart crop:** The crop is centred on the remaining faces, or on the mask if there are none.
5. **Rendering:** The live preview and the export are both drawn with AGSL shaders (`RuntimeShader`). A second renderer in plain Kotlin serves as a reference to check the GPU result.
6. **Export:** The picture is rendered at full output size. If memory runs out, it is rendered at half resolution and scaled up.

## Code overview

Everything is in `app/src/main/java/com/example/`:

| Package | Purpose |
| --- | --- |
| `ui` | Compose screens, components and view models |
| `model` | Edit settings, presets and project data |
| `renderer` | GPU rendering with AGSL |
| `math` | Crop geometry, undo history and reference renderer |
| `vision` | Face detection, masks and face filter |
| `imaging` | Decoding and preparing photos |
| `export` | Wallpaper, gallery and sharing |
| `data` | Projects, presets and settings on disk |
| `diagnostics` | Self-tests and local crash log |

**Storage:** Each project is a folder with the source photo, JSON files, masks and a thumbnail. User presets are stored as JSON and settings in Preferences DataStore. Shared presets are JSON files ending in `.vwpreset`.

**Main versions:** Kotlin 2.4.21, Android Gradle Plugin 9.1.1, Gradle 9.3.1, min SDK 33, target SDK 36, ML Kit Face Detection 16.1.7, Subject Segmentation 16.0.0-beta1, Selfie Segmentation 16.0.0-beta6.
