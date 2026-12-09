# The pinned Gecko parent associates its browser window with this package-private session ID.
-keepclassmembers class org.mozilla.geckoview.GeckoSession {
    java.lang.String getId();
    org.mozilla.geckoview.GeckoRuntime getRuntime();
}
