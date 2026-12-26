# Keep annotations and Bluetooth hidden-API reflection used by WatchBridgeService.
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keepclassmembers class * extends android.bluetooth.BluetoothProfile {
    public boolean connect(android.bluetooth.BluetoothDevice);
}
