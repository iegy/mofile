
# ArchiveTools reads this field to correct the library's checksum of multi-part RAR files.
-keepclassmembers class com.github.junrar.Archive { com.github.junrar.unpack.ComprDataIO dataIO; }
# Optional parts of the archive libraries that MoFile does not use.
-dontwarn com.github.luben.zstd.**
-dontwarn org.brotli.dec.**
-dontwarn org.objectweb.asm.**
-dontwarn org.osgi.**
-dontwarn org.apache.commons.compress.harmony.**
-dontwarn org.slf4j.**
-dontwarn javax.naming.**
