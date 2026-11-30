# commons-compress references optional codec libraries that Zen Read does not ship: zstd and
# XZ (ZIP methods 93 and 95, which ZipComicSource refuses before they are reached), Brotli,
# LZMA and the like. Without these rules R8 stops on the missing classes.
-dontwarn com.github.luben.zstd.**
-dontwarn org.tukaani.xz.**
-dontwarn org.brotli.dec.**
