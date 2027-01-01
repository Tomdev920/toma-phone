# org.json و okhttp بيتعاملوا بالانعكاس جزئيًا — بنسيب أسماؤهم
-keep class org.json.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**
-keepclassmembers class * { @androidx.compose.runtime.Composable <methods>; }
