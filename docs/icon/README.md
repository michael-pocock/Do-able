# Do-able icon (option A: house with a tick)

- Colours: blue #1F5FBF, white mark; dark-theme mark #5A93E8.
- `doable-mark.svg` – the mark alone (master for any new sizes).
- `doable-app-icon.svg` – full-bleed 108x108 adaptive icon artwork.
- `doable-app-icon-round-512.png` – preview as a phone shows it.

Where the files go:
- Home Assistant (2026.3+): `custom_components/doable/brand/` – icon.png (256), icon@2x.png (512), dark_icon.png, dark_icon@2x.png. HA picks them up automatically.
- Android: `android/app/src/main/res/` – adaptive icon (foreground, monochrome, background colour) in `mipmap-anydpi-v26`. Requires minSdk 26+, so no legacy PNG mipmaps are needed. In AndroidManifest.xml: `android:icon="@mipmap/ic_launcher"` and `android:roundIcon="@mipmap/ic_launcher_round"`.
