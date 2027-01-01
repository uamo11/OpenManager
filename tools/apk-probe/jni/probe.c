/* The smallest JNI library: loading it is the test (straight from the APK, uncompressed). */
int JNI_OnLoad(void *vm, void *reserved) {
    (void) vm;
    (void) reserved;
    return 0x00010006; /* JNI_VERSION_1_6 */
}
