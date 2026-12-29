#!/usr/bin/env bash
# Puts the Android image of Robolectric where Robolectric looks for it, before the tests start.
#
# Without the file Robolectric asks Maven Central for its 200 MB once, while the tests run. Maven Central answers
# some CI runners with 429 (too many requests), and then every test class that needs Android fails. This script
# waits and asks again, and it also asks the copy of Maven Central that Google keeps. The SHA-512 below is the one
# Maven Central publishes, so a file from either address is the same file or it is not used.
#
# The version belongs to Robolectric 4.16.1 and Android 15 (sdk = 35 in the tests). Change it together with
# Robolectric in android/app/build.gradle.kts. With an old version here the tests still run, and Robolectric
# downloads the new image by itself again.
set -euo pipefail

version="15-robolectric-13954326-i7"
sha512="5fc64ffccf4788154162686b3966ddd63abea8326542c465e2a7f0129fc92770d0e1e8ddcfabd7f1500e491ec02e3b4104b9e51b61fccd9cf08006c9dc02987c"
hosts=("https://repo1.maven.org/maven2" "https://maven-central.storage-download.googleapis.com/maven2")
read -ra waits <<< "${ROBOLECTRIC_IMAGE_WAITS:-0 20 60 120}"

path="org/robolectric/android-all-instrumented/$version/android-all-instrumented-$version.jar"
file="$HOME/.m2/repository/$path"

is_the_image() { [ -f "$1" ] && echo "$sha512  $1" | sha512sum --check --status; }

if is_the_image "$file"; then
  echo "The image is there: $file"
  exit 0
fi
mkdir -p "$(dirname "$file")"
for wait in "${waits[@]}"; do
  sleep "$wait"
  for host in "${hosts[@]}"; do
    if ! curl -fsSL --connect-timeout 20 --max-time 300 -o "$file.part" "$host/$path"; then
      echo "No file from $host"
    elif ! is_the_image "$file.part"; then
      echo "The file from $host has another SHA-512"
    else
      mv "$file.part" "$file"
      echo "The image came from $host"
      exit 0
    fi
    rm -f "$file.part"
  done
done
echo "Neither address gave the image" >&2
exit 1
