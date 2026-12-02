# The page calls these by name through window.MelodixNative.
-keepclassmembers class io.github.inoshmatheesha.melodix.JsBridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes JavascriptInterface

# JNI: node_bridge.cpp binds to these exact class and method names.
-keep class io.github.inoshmatheesha.melodix.NodeBridge {
    native <methods>;
}
