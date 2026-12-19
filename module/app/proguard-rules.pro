-keep class dev.gclean.module.GcleanModule { *; }
-keep class dev.gclean.** { *; }
# API 100 注解式 Hooker 发现依赖 @XposedHooker / @BeforeInvocation / @AfterInvocation
-keepattributes RuntimeVisibleAnnotations
-keep class dev.gclean.module.compat.XposedCompat$AnnotatedHooker { *; }
-keep class dev.gclean.module.compat.XposedCompat$NamedHooker { *; }
