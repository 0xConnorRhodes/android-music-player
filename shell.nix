# Build shell for the rare case of building outside the release
# script (which enters its own pinned shell): JDK 17 plus the SDK
# matching compileSdk / buildToolsVersion in app/build.gradle.kts.
# Enter with `nix-shell`.
{ pkgs ? import <nixpkgs> {
    config.allowUnfree = true;
    config.android_sdk.accept_license = true;
  } }:
let
  androidSdk = pkgs.androidenv.composeAndroidPackages {
    platformVersions = [ "35" ];
    buildToolsVersions = [ "35.0.0" ];
    platformToolsVersion = "37.0.0";
    includeEmulator = false;
    includeSystemImages = false;
  };
in
pkgs.mkShell {
  buildInputs = [
    pkgs.jdk17
    androidSdk.androidsdk
  ];
  JAVA_HOME = "${pkgs.jdk17}";
  ANDROID_HOME = "${androidSdk.androidsdk}/libexec/android-sdk";
  ANDROID_SDK_ROOT = "${androidSdk.androidsdk}/libexec/android-sdk";
}
