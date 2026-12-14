# The pinned Gecko parent associates its browser window with this package-private session ID.
-keepclassmembers class org.mozilla.geckoview.GeckoSession {
    java.lang.String getId();
    org.mozilla.geckoview.GeckoRuntime getRuntime();
}

# A23 discovers this public Kit boundary by its exact class and method signature.
-keep,allowoptimization class org.lemma.browser.shell.ManualTabView {
    public boolean openCompanionHandoff(java.lang.String, byte[]);
}
