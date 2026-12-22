# The native code of pdfium finds these classes and their members by name.
-keep class com.shockwave.pdfium.** { *; }

# Conscrypt can work with classes inside some Android versions. They are not on the build path.
-dontwarn com.android.org.conscrypt.**
-dontwarn org.apache.harmony.xnet.provider.jsse.**
