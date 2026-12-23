# app/libs

## media3-decoder-flac-1.5.1.aar

Media3's FLAC decoder extension (LibflacAudioRenderer, backed by
libFLAC). Some devices ship no platform FLAC decoder at all (the
MediaPad's codec list has a FLAC encoder only); on those, Media3
leaves FLAC tracks unselected and plays them in silence. The app
enables extension renderers in its renderers factory, so this
decoder takes FLAC only when no platform decoder supports it.

Media3 does not publish this module to Maven, so the AAR is built
from source and checked in. Provenance:

- Media3 source: https://github.com/androidx/media at tag `1.5.1`
  (matches the media3 version in app/build.gradle.kts)
- libFLAC source: https://github.com/xiph/flac at tag `1.4.3`,
  cloned into `libraries/decoder_flac/src/main/jni/libflac`
  per that module's README
- Built with `./gradlew :lib-decoder-flac:assembleRelease`,
  NDK 27.2.12479018, ABIs restricted to arm64-v8a and x86_64
  (the module's defaultConfig ndkVersion/abiFilters adjusted for
  the local toolchain)

Rebuild the same way when the Media3 version changes, and replace
this file with the new AAR.
