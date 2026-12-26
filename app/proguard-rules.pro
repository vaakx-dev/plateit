-keepattributes Signature,InnerClasses,EnclosingMethod
-keepattributes *Annotation*
-keep class plateit.Diary { *; }
-keep class plateit.Food { *; }
-keep class plateit.Entry { *; }
-keep class plateit.Portion { *; }
-keep class plateit.Goal { *; }
-keep class plateit.Reading { *; }
-keep class plateit.ReminderRule { *; }
-keep class plateit.Manifest { *; }
-keep class plateit.Selection { *; }
-keep class plateit.Store$Header { *; }
-keepclassmembers class plateit.** {
    private <fields>;
}
