# ONNX Runtime is reached over JNI; keep its API and native entry points intact under R8.
-keep class ai.onnxruntime.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}
-dontwarn ai.onnxruntime.**
# Instantiated reflectively by the framework (layout inflation / manifest provider).
-keep public class * extends android.view.View {
    public <init>(android.content.Context, android.util.AttributeSet);
}
-keep public class app.cleanvoice.LocalFileProvider {
    public <init>();
}
-keep public class app.cleanvoice.CleanService {
    public <init>();
}
