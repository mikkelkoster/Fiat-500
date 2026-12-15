# R8 rules for the release build. The libraries (kotlinx.serialization, OkHttp, Play Billing,
# Maps) ship their own consumer rules; these cover Klar's own reflection-free code paths.

# @Serializable classes in :core are read back from settings saved by older versions: keep their
# generated serializers and companions.
-keepclassmembers @kotlinx.serialization.Serializable class dk.koster.klar.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class dk.koster.klar.**$$serializer { *; }

# Stack traces in Play's crash reports stay readable with the mapping file R8 writes.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
