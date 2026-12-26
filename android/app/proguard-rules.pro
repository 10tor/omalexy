# Keep Omalexy reflection/serialization entry points safe under R8.
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# ZXing embedded barcode scanner
-keep class com.journeyapps.barcodescanner.** { *; }
-keep class com.google.zxing.** { *; }
