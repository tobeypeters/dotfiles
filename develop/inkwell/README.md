# Inkwell

Needs JDK 17 and the Android SDK (platform 36).

The Gradle wrapper is not included. Open the folder in Android Studio, or with Gradle 8.13+ installed run once:

    gradle wrapper --gradle-version 8.13

Then:

    ./gradlew installDebug      # build and install on a connected tablet
    ./gradlew assembleDebug     # APK in app/build/outputs/apk/debug/
    ./gradlew bundleRelease     # release bundle (configure signing first)

TXT chapters start at lines like "Chapter 1", "Part Two", "Prologue" or "# Title".
Imported EPUBs become plain text: formatting, images and covers are not kept.
Change the applicationId before publishing.
