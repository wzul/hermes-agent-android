-keep class com.jcraft.jsch.** { *; }
-dontwarn org.slf4j.**

# JSch reaches into Bouncy Castle by class name; R8 cannot see those edges.
-dontwarn org.bouncycastle.**
-dontwarn com.jcraft.jsch.**
-keep class org.bouncycastle.jce.provider.BouncyCastleProvider { *; }
-keep class org.bouncycastle.jcajce.provider.** { *; }

# The controller parses JSON by key at runtime.
-keep class org.json.** { *; }
