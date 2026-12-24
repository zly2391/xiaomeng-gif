# 项目自定义 ProGuard/R8 规则
# Activity、Service 等组件由 Manifest 引用，R8 会自动保留，无需手写 keep

# 保留行号，便于排查线上堆栈
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# JNI 方法名不能被混淆
-keepclasseswithmembernames class * {
    native <methods>;
}

# Parcelable CREATOR 字段由框架反射读取
-keep class * implements android.os.Parcelable {
    public static final android.os.Parcelable$Creator *;
}
