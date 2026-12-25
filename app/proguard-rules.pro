# The app itself has nothing reflective; default Android + Compose rules are enough for it.

# ML Kit (text recognition) wires its parts together through component registrars found in the
# manifest and created by reflection; R8 full mode otherwise strips what they hand out.
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_** { *; }
-keep class com.google.firebase.components.** { *; }
