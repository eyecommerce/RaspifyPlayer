# Media3, OkHttp and Coil ship their own consumer rules.
# Keep the session service and artwork provider referenced from the manifest (R8 keeps manifest classes already).
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
