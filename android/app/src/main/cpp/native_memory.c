#include <jni.h>
#include <malloc.h>
#include <dlfcn.h>
#include <link.h>
#include <stdint.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>
#include <android/log.h>
#include <fcntl.h>
#include <stdio.h>
#include <sys/stat.h>
#include <sys/sysmacros.h>

JNIEXPORT jint JNICALL Java_com_music_spotui_lyrics_BackgroundMemory_nativePurge(JNIEnv *env, jclass type, jboolean all) {
    (void)env;
    (void)type;
    return mallopt(all ? M_PURGE_ALL : M_PURGE, 0);
}

static int ui_library(const char *path, const char *name) {
    if (!strcmp(name, "libmonochrome.so") || !strcmp(name, "libwebviewchromium.so")
            || strstr(path, "/com.google.android.webview-") || strstr(path, "/com.google.android.trichromelibrary")) return 1;
    static const char *graphics[] = { "libhwui.so", "libEGL.so", "libGLESv1_CM.so", "libGLESv2.so",
        "libGLESv2_adreno.so", "libEGL_adreno.so", "libgsl.so", "libllvm-glnext.so", "vulkan.adreno.so" };
    for (size_t i = 0; i < sizeof(graphics) / sizeof(graphics[0]); i++) if (!strcmp(name, graphics[i])) return 1;
    return 0;
}

static int release_ui_code(struct dl_phdr_info *info, size_t size, void *data) {
    (void)size;
    if (!info->dlpi_name || !info->dlpi_phdr) return 0;
    const char *name = strrchr(info->dlpi_name, '/');
    name = name ? name + 1 : info->dlpi_name;
    if (!ui_library(info->dlpi_name, name)) return 0;
    __android_log_print(ANDROID_LOG_INFO, "SpicyMemory", "Unused UI ELF code candidate=%s", name);
    uintptr_t page = (uintptr_t)sysconf(_SC_PAGESIZE);
    if (!page || (page & (page - 1))) return 0;
    for (ElfW(Half) i = 0; i < info->dlpi_phnum; i++) {
        const ElfW(Phdr) *segment = &info->dlpi_phdr[i];
        if (segment->p_type != PT_LOAD || !(segment->p_flags & PF_R) || (segment->p_flags & PF_W)
                || segment->p_filesz > segment->p_memsz || segment->p_filesz > 1024UL * 1024 * 1024) continue;
        uintptr_t base = info->dlpi_addr + segment->p_vaddr;
        if (base < info->dlpi_addr || base > UINTPTR_MAX - segment->p_filesz || base > UINTPTR_MAX - page) continue;
        uintptr_t begin = (base + page - 1) & ~(page - 1);
        uintptr_t end = (base + segment->p_filesz) & ~(page - 1);
        if (end > begin && madvise((void *)begin, end - begin, MADV_DONTNEED) == 0) *(uint64_t *)data += end - begin;
    }
    return 0;
}

JNIEXPORT jlong JNICALL Java_com_music_spotui_lyrics_BackgroundMemory_nativeDropUiCode(JNIEnv *env, jclass type) {
    (void)env;
    (void)type;
    uint64_t advised = 0;
    dl_iterate_phdr(release_ui_code, &advised);
    return (jlong)advised;
}

struct dex_range { uint64_t device, inode, mapped_begin, mapped_end, begin, end; };
static uint16_t le16(const unsigned char *p) { return (uint16_t)p[0] | (uint16_t)p[1] << 8; }
static uint32_t le32(const unsigned char *p) { return (uint32_t)le16(p) | (uint32_t)le16(p + 2) << 16; }

static size_t dex_ranges(const char *path, struct dex_range *ranges, size_t capacity, uint64_t page) {
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return 0;
    struct stat status;
    if (fstat(fd, &status) || !S_ISREG(status.st_mode) || status.st_size <= 0) { close(fd); return 0; }
    uint64_t size = (uint64_t)status.st_size;
    size_t count = 0;
    unsigned char ending[22];
    if (size < sizeof(ending) || pread(fd, ending, sizeof(ending), (off_t)(size - sizeof(ending))) != sizeof(ending)
            || le32(ending) != 0x06054b50 || le16(ending + 4) || le16(ending + 6) || le16(ending + 20)
            || le16(ending + 8) != le16(ending + 10) || le16(ending + 10) == UINT16_MAX) { close(fd); return 0; }
    uint64_t at = le32(ending + 16), directory_size = le32(ending + 12);
    if (at > size - sizeof(ending) || directory_size > size - sizeof(ending) - at) { close(fd); return 0; }
    uint64_t directory_end = at + directory_size, directory_begin = at;
    unsigned char header[46], local[30];
    for (unsigned int entry = 0; entry < le16(ending + 10) && count < capacity; entry++) {
        if (at > directory_end || directory_end - at < sizeof(header)
                || pread(fd, header, sizeof(header), (off_t)at) != sizeof(header) || le32(header) != 0x02014b50) break;
        uint64_t compressed = le32(header + 20), unpacked = le32(header + 24), local_offset = le32(header + 42);
        unsigned int name_length = le16(header + 28), extra = le16(header + 30), comment = le16(header + 32);
        uint64_t next = at + sizeof(header) + name_length + extra + comment;
        if (next > directory_end || next < at) break;
        char name[64], local_name[64];
        if (name_length >= 11 && name_length < sizeof(name) && !(le16(header + 8) & 1) && !le16(header + 10)
                && compressed != UINT32_MAX && compressed == unpacked && unpacked >= 112 && local_offset < directory_begin
                && pread(fd, name, name_length, (off_t)(at + sizeof(header))) == name_length) {
            name[name_length] = 0;
            int dex = !strncmp(name, "classes", 7) && !strcmp(name + name_length - 4, ".dex");
            for (unsigned int i = 7; dex && i < name_length - 4; i++) if (name[i] < '0' || name[i] > '9') dex = 0;
            if (dex && (pread(fd, local, sizeof(local), (off_t)local_offset) != sizeof(local)
                    || le32(local) != 0x04034b50 || le16(local + 8) || (le16(local + 6) & 1)
                    || le16(local + 26) != name_length
                    || pread(fd, local_name, name_length, (off_t)(local_offset + sizeof(local))) != name_length
                    || memcmp(local_name, name, name_length))) dex = 0;
            uint64_t begin = dex ? local_offset + sizeof(local) + name_length + le16(local + 28) : 0;
            if (dex && (begin < local_offset || begin > directory_begin || compressed > directory_begin - begin)) dex = 0;
            unsigned char magic[8];
            if (dex && (pread(fd, magic, sizeof(magic), (off_t)begin) != sizeof(magic)
                    || (memcmp(magic, "dex\n", 4) && memcmp(magic, "cdex001", 7)) || magic[7])) dex = 0;
            if (dex) {
                uint64_t end = begin + unpacked;
                ranges[count++] = (struct dex_range){ (uint64_t)status.st_dev, (uint64_t)status.st_ino,
                    begin / page * page, (end + page - 1) / page * page,
                    (begin + page - 1) / page * page, end / page * page };
            }
        }
        at = next;
    }
    close(fd);
    return count;
}

static uint64_t release_dex_map(uintptr_t begin, uintptr_t end, uint64_t offset, uint64_t device,
        uint64_t inode, const struct dex_range *ranges, size_t count) {
    if (end <= begin || offset > UINT64_MAX - (end - begin)) return 0;
    uint64_t mapped_end = offset + end - begin, covered = offset;
    while (covered < mapped_end) {
        uint64_t next = covered;
        for (size_t i = 0; i < count; i++) if (ranges[i].device == device && ranges[i].inode == inode
                && ranges[i].mapped_begin <= covered && ranges[i].mapped_end > next) next = ranges[i].mapped_end;
        if (next == covered) return 0;
        covered = next;
    }
    uint64_t advised = 0;
    for (size_t i = 0; i < count; i++) if (ranges[i].device == device && ranges[i].inode == inode) {
        uint64_t low = ranges[i].begin > offset ? ranges[i].begin : offset;
        uint64_t high = ranges[i].end < mapped_end ? ranges[i].end : mapped_end;
        if (high > low && madvise((void *)(begin + low - offset), (size_t)(high - low), MADV_DONTNEED) == 0) advised += high - low;
    }
    return advised;
}

JNIEXPORT jlong JNICALL Java_com_music_spotui_lyrics_BackgroundMemory_nativeDropDexCode(JNIEnv *env, jclass type, jobjectArray paths) {
    (void)type;
    if (!paths) return 0;
    jsize total = (*env)->GetArrayLength(env, paths);
    long page_size = sysconf(_SC_PAGESIZE);
    if (total < 1 || total > 64 || page_size <= 0) return 0;
    struct dex_range ranges[128];
    size_t count = 0;
    for (jsize i = 0; i < total && count < 128; i++) {
        jstring path = (jstring)(*env)->GetObjectArrayElement(env, paths, i);
        if (!path) continue;
        const char *name = (*env)->GetStringUTFChars(env, path, NULL);
        if (!name) { (*env)->DeleteLocalRef(env, path); return 0; }
        count += dex_ranges(name, ranges + count, 128 - count, (uint64_t)page_size);
        (*env)->ReleaseStringUTFChars(env, path, name);
        (*env)->DeleteLocalRef(env, path);
    }
    FILE *maps = count ? fopen("/proc/self/smaps", "re") : NULL;
    if (!maps) return 0;
    char line[4096];
    uintptr_t begin = 0, end = 0;
    unsigned long inode = 0;
    uint64_t offset = 0, device = 0, advised = 0;
    unsigned int fields = 0;
    int candidate = 0, dirty = 0;
    while (fgets(line, sizeof(line), maps)) {
        unsigned long next_begin, next_end, next_inode;
        unsigned long long next_offset;
        unsigned int major_number, minor_number;
        char mode[5];
        if (sscanf(line, "%lx-%lx %4s %llx %x:%x %lu", &next_begin, &next_end, mode,
                &next_offset, &major_number, &minor_number, &next_inode) == 7) {
            if (candidate && !dirty && fields == 15) advised += release_dex_map(begin, end, offset, device, inode, ranges, count);
            begin = next_begin; end = next_end; inode = next_inode; offset = next_offset;
            device = (uint64_t)makedev(major_number, minor_number);
            candidate = !strcmp(mode, "r--p"); fields = 0; dirty = 0;
        } else if (candidate) {
            unsigned long amount;
            if (sscanf(line, "Private_Dirty: %lu kB", &amount) == 1) { fields |= 1; dirty |= amount != 0; }
            else if (sscanf(line, "Shared_Dirty: %lu kB", &amount) == 1) { fields |= 2; dirty |= amount != 0; }
            else if (sscanf(line, "Anonymous: %lu kB", &amount) == 1) { fields |= 4; dirty |= amount != 0; }
            else if (sscanf(line, "Swap: %lu kB", &amount) == 1) { fields |= 8; dirty |= amount != 0; }
        }
    }
    if (candidate && !dirty && fields == 15) advised += release_dex_map(begin, end, offset, device, inode, ranges, count);
    fclose(maps);
    __android_log_print(ANDROID_LOG_INFO, "SpicyMemory", "Immutable mapped DEX sources=%d ranges=%zu", total, count);
    return (jlong)advised;
}

static int clean_class(const char *name) {
    size_t length = strlen(name);
    if (!length || name[0] != '/' || !strncmp(name, "/dev/", 5) || strstr(name, "(deleted)") || strstr(name, "/memfd:")) return 0;
    if (length > 3 && !strcmp(name + length - 3, ".so")) return 1;
    if (strstr(name, ".apk") || strstr(name, ".dex") || strstr(name, ".vdex") || strstr(name, ".odex") || strstr(name, ".oat")
            || strstr(name, ".art") || strstr(name, ".jar") || strstr(name, "/linker")) return 2;
    return 4;
}

static uint64_t drop_one(uintptr_t begin, uintptr_t end, unsigned long rss, int eligible, int dry) {
    if (!eligible || !rss || end <= begin) return 0;
    if (dry) return rss;
    return madvise((void *)begin, end - begin, MADV_DONTNEED) == 0 ? rss : 0;
}

static uint64_t drop_clean_maps(int mask, int dry) {
    FILE *maps = fopen("/proc/self/smaps", "re");
    if (!maps) return 0;
    char line[4096];
    uintptr_t begin = 0, end = 0;
    unsigned int fields = 0;
    int candidate = 0, dirty = 0;
    unsigned long rss = 0;
    uint64_t dropped = 0;
    while (fgets(line, sizeof(line), maps)) {
        unsigned long next_begin, next_end, next_inode;
        unsigned long long next_offset;
        unsigned int major_number, minor_number;
        char mode[5];
        int consumed = 0;
        if (sscanf(line, "%lx-%lx %4s %llx %x:%x %lu %n", &next_begin, &next_end, mode,
                &next_offset, &major_number, &minor_number, &next_inode, &consumed) == 7) {
            dropped += drop_one(begin, end, rss, candidate && !dirty && fields == 31, dry);
            begin = next_begin; end = next_end; fields = 0; dirty = 0; rss = 0; candidate = 0;
            char *path = consumed > 0 ? line + consumed : line + strlen(line);
            size_t n = strlen(path);
            while (n && (path[n - 1] == 10 || path[n - 1] == 32)) path[--n] = 0;
            if (next_inode && mode[0] == 'r' && mode[1] == '-' && mode[3] == 'p' && (clean_class(path) & mask)) candidate = 1;
        } else if (candidate) {
            unsigned long amount;
            if (sscanf(line, "Rss: %lu kB", &amount) == 1) { fields |= 16; rss = amount; }
            else if (sscanf(line, "Private_Dirty: %lu kB", &amount) == 1) { fields |= 1; dirty |= amount != 0; }
            else if (sscanf(line, "Shared_Dirty: %lu kB", &amount) == 1) { fields |= 2; dirty |= amount != 0; }
            else if (sscanf(line, "Anonymous: %lu kB", &amount) == 1) { fields |= 4; dirty |= amount != 0; }
            else if (sscanf(line, "Swap: %lu kB", &amount) == 1) { fields |= 8; dirty |= amount != 0; }
            else if (!strncmp(line, "VmFlags:", 8) && (strstr(line, " lo") || strstr(line, " io") || strstr(line, " pf"))) dirty = 1;
        }
    }
    dropped += drop_one(begin, end, rss, candidate && !dirty && fields == 31, dry);
    fclose(maps);
    return dropped;
}

JNIEXPORT jlong JNICALL Java_com_music_spotui_lyrics_MemoryProbe_nativeDropClean(JNIEnv *env, jclass type, jint mask, jboolean dry) {
    (void)env;
    (void)type;
    return (jlong)drop_clean_maps(mask, dry);
}

JNIEXPORT jint JNICALL Java_com_music_spotui_lyrics_MemoryProbe_nativePurge(JNIEnv *env, jclass type, jboolean all) {
    (void)env;
    (void)type;
    return mallopt(all ? M_PURGE_ALL : M_PURGE, 0);
}

JNIEXPORT jlong JNICALL Java_com_music_spotui_lyrics_BackgroundMemory_nativeDropClean(JNIEnv *env, jclass type, jint mask) {
    (void)env;
    (void)type;
    return (jlong)drop_clean_maps(mask, 0);
}
