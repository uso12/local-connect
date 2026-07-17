# Keep readable stack traces in release crash logs.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# The V4 protocol and BLE payloads are hand-written codecs (no reflection); library-specific
# rules ship inside the AndroidX / play-services AARs, so no extra keeps are needed here yet.
