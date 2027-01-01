# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-keep class okhttp3.** { *; }
-keep interface okhttp3.** { *; }

# Keep Gemini protocol data models clean
-keep class com.motarjama.app.gemini.** { *; }
