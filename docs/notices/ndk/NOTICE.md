# Android NDK runtime notices

Navigation: [documentation index](../../DOCUMENTATION.zh-CN.md) · [license overview](../../CREDITS.zh-CN.md)

The ARM64 Debug APK inspected for this audit contains `libc++_shared.so`. Its `libdirect-rime.so` also links the NDK's `libunwind.a` and `libclang_rt.builtins-aarch64-android.a`, as recorded by the native link audit. These runtime components come from Android NDK `28.0.13004108`.

The accompanying [LLVM NDK NOTICE](NOTICE-LLVM-NDK-28.0.13004108.txt) is copied byte-for-byte from `toolchains/llvm/prebuilt/linux-x86_64/NOTICE` in that NDK. It includes the LLVM Apache License with LLVM Exceptions and the libc++/libc++abi dual-license notices. The APK includes this notice at `assets/bundled/project-licenses/NOTICE-LLVM-NDK-28.0.13004108.txt`; this declaration is for runtime code present in the APK, not every NDK build tool.
