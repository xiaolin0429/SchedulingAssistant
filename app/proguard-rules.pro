# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

# Gson needs the declared collection types and JSON names in backups.
-keepattributes Signature,RuntimeVisibleAnnotations,AnnotationDefault
-keep,allowobfuscation class com.schedule.assistant.model.BackupData {
    @com.google.gson.annotations.SerializedName <fields>;
}
-keepclassmembers,allowobfuscation class com.schedule.assistant.data.entity.** {
    @com.google.gson.annotations.SerializedName <fields>;
}
-keep,allowobfuscation class com.schedule.assistant.data.entity.ScheduleRule {
    public <init>();
    @com.google.gson.annotations.SerializedName <fields>;
}
-keepclassmembers enum com.schedule.assistant.data.entity.ScheduleRule$Kind { *; }

# Room instantiates its generated database implementation by reflection.
-keepclassmembers class com.schedule.assistant.data.AppDatabase_Impl {
    public <init>();
}
