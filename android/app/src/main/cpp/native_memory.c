/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */

/* The native side of com.music.spotui.lyrics.NativeMemory. */

#include <fcntl.h>
#include <jni.h>
#include <malloc.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

/* Linux 5.4. The NDK's headers name it from a later API level on. */
#ifndef MADV_PAGEOUT
#define MADV_PAGEOUT 21
#endif

/* The kinds of mapped files a caller can choose, matching the masks in NativeMemory. */
enum { LIBRARY = 1, APP_CODE = 2, OTHER_FILE = 4, CLASS_FILE = 8, WEB_ENGINE = 16 };

static int file_kind(const char *path) {
    static const char *const code[] = { ".apk", ".dex", ".vdex", ".odex", ".oat", ".art", ".jar", "/linker" };
    size_t length = strlen(path);
    if (path[0] != '/' || !strncmp(path, "/dev/", 5) || !strncmp(path, "/dmabuf:", 8) || strstr(path, "(deleted)") || strstr(path, "/memfd:")) return 0;
    if (length > 3 && !strcmp(path + length - 3, ".so")) return LIBRARY;
    for (size_t i = 0; i < sizeof(code) / sizeof(code[0]); i++) if (strstr(path, code[i])) return APP_CODE;
    return OTHER_FILE;
}

/*
 * Opens a list of the mappings, "maps" or "smaps", as the calling thread's file. It holds the same as
 * the process's own, for which older kernels compare every mapping with the stacks of all threads.
 */
static FILE *open_mappings(const char *name) {
    char path[64];
    snprintf(path, sizeof(path), "/proc/self/task/%d/%s", gettid(), name);
    return fopen(path, "re");
}

/* What the kernel tells about each page of a process in /proc/self/pagemap. */
static const uint64_t PAGE_RESIDENT = 1ULL << 63, PAGE_SWAPPED = 1ULL << 62, PAGE_OF_FILE = 1ULL << 61;

/* Whether a file holds classes. Android maps these with the right to write, which only debuggers use. */
static int class_file(const char *path) {
    size_t length = strlen(path);
    return length > 5 && !strcmp(path + length - 5, ".vdex");
}

/* Whether a file belongs to the system's WebView. Android 8 and 9 take it from Chrome, later versions share a library with that. */
static int web_engine(const char *path) {
    return strcasestr(path, "webview") || strcasestr(path, "chrome");
}

/* Whether a mapping is a file of the chosen kinds that nobody writes to in memory. */
static int unwritten_file(const char *mode, unsigned long inode, const char *path, int mask) {
    if (!inode || mode[0] != 'r') return 0;
    if (mode[1] == '-') {
        int kind = file_kind(path);
        return (kind & mask) || (kind && (mask & WEB_ENGINE) && web_engine(path));
    }
    return (mask & CLASS_FILE) && mode[3] == 'p' && class_file(path);
}

/*
 * Returns how many pages of a mapping are resident, or 0 when one of them is not the file's own but
 * a copy that was changed, as in the tables of a library.
 */
static size_t clean_pages(int pagemap, uintptr_t begin, uintptr_t end, size_t page) {
    uint64_t entries[1024];
    size_t resident = 0;
    for (uintptr_t at = begin; at < end;) {
        size_t wanted = (end - at) / page * sizeof(entries[0]);
        ssize_t got = pread64(pagemap, entries, wanted < sizeof(entries) ? wanted : sizeof(entries), (off64_t)(at / page * sizeof(entries[0])));
        if (got < (ssize_t)sizeof(entries[0])) return 0;
        size_t count = (size_t)got / sizeof(entries[0]);
        for (size_t i = 0; i < count; i++) {
            if (entries[i] & PAGE_SWAPPED) return 0;
            if (!(entries[i] & PAGE_RESIDENT)) continue;
            if (!(entries[i] & PAGE_OF_FILE)) return 0;
            resident++;
        }
        at += count * page;
    }
    return resident;
}

/* Releases clean pages with the list of mappings and what the kernel tells about each page. */
static uint64_t drop_by_page(int pagemap, int mask, int dry) {
    size_t page = (size_t)sysconf(_SC_PAGESIZE);
    FILE *maps = open_mappings("maps");
    if (!maps) return 0;
    char line[4096], mode[5];
    unsigned long begin, end, inode;
    uint64_t dropped = 0;
    while (fgets(line, sizeof(line), maps)) {
        int path = 0;
        if (sscanf(line, "%lx-%lx %4s %*x %*x:%*x %lu %n", &begin, &end, mode, &inode, &path) != 4 || !path) continue;
        line[strcspn(line, "\n")] = 0;
        if (!unwritten_file(mode, inode, line + path, mask)) continue;
        size_t pages = clean_pages(pagemap, begin, end, page);
        /* The kernel refuses the advice for locked and device memory. */
        if (pages && (dry || madvise((void *)begin, end - begin, MADV_DONTNEED) == 0)) dropped += pages * page / 1024;
    }
    fclose(maps);
    return dropped;
}

/* The fields of a mapping that must have been read before its pages may be released. */
enum { PRIVATE_DIRTY = 1, SHARED_DIRTY = 2, ANONYMOUS = 4, SWAP = 8, RSS = 16, ALL_FIELDS = 31 };

struct mapping {
    uintptr_t begin, end;
    unsigned long rss_kib;
    unsigned int fields;
    int eligible;
};

/* Releases the pages of a finished mapping and returns its resident size in KiB, or 0. */
static uint64_t release(const struct mapping *map, int dry) {
    if (!map->eligible || map->fields != ALL_FIELDS || !map->rss_kib || map->end <= map->begin) return 0;
    if (!dry && madvise((void *)map->begin, map->end - map->begin, MADV_DONTNEED) != 0) return 0;
    return map->rss_kib;
}

/* Reads one attribute line of a mapping. Any page that differs from its file rules the mapping out. */
static void read_attribute(const char *line, struct mapping *map) {
    static const struct { const char *name; size_t length; unsigned int field; } sizes[] = {
        { "Rss:", 4, RSS }, { "Private_Dirty:", 14, PRIVATE_DIRTY }, { "Shared_Dirty:", 13, SHARED_DIRTY },
        { "Anonymous:", 10, ANONYMOUS }, { "Swap:", 5, SWAP },
    };
    for (size_t i = 0; i < sizeof(sizes) / sizeof(sizes[0]); i++) {
        if (strncmp(line, sizes[i].name, sizes[i].length)) continue;
        unsigned long kib = strtoul(line + sizes[i].length, NULL, 10);
        map->fields |= sizes[i].field;
        if (sizes[i].field == RSS) map->rss_kib = kib;
        else if (kib) map->eligible = 0;
        return;
    }
    /* Locked, device and raw page mappings are left alone. */
    if (!strncmp(line, "VmFlags:", 8) && (strstr(line, " lo") || strstr(line, " io") || strstr(line, " pf"))) map->eligible = 0;
}

/* Reads the first line of a mapping. Unwritten files of the chosen kinds are eligible. */
static int read_header(char *line, int mask, struct mapping *map) {
    unsigned long begin, end, inode;
    char mode[5];
    int path = 0;
    if (sscanf(line, "%lx-%lx %4s %*x %*x:%*x %lu %n", &begin, &end, mode, &inode, &path) != 4) return 0;
    line[strcspn(line, "\n")] = 0;
    *map = (struct mapping){ .begin = begin, .end = end };
    map->eligible = path && unwritten_file(mode, inode, line + path, mask);
    return 1;
}

/* Releases clean pages with the sizes of each mapping, which the kernel takes much longer to put together. */
static uint64_t drop_by_mapping(int mask, int dry) {
    FILE *maps = open_mappings("smaps");
    if (!maps) return 0;
    char line[4096];
    struct mapping map = { 0 }, next;
    uint64_t dropped = 0;
    while (fgets(line, sizeof(line), maps)) {
        /* A mapping begins with its address in lower case, its attributes with a capital letter. */
        if (*line >= 'A' && *line <= 'Z') {
            if (map.eligible) read_attribute(line, &map);
        } else if (read_header(line, mask, &next)) {
            dropped += release(&map, dry);
            map = next;
        }
    }
    dropped += release(&map, dry);
    fclose(maps);
    return dropped;
}

/*
 * Releases the resident pages of files that hold no changes and returns their size in KiB. Their
 * pages come from the file again, which the system keeps in its cache. Kernels before 4.2 do not
 * let an app read what they know about its pages.
 */
static uint64_t drop_clean(int mask, int dry) {
    int pagemap = open("/proc/self/pagemap", O_RDONLY | O_CLOEXEC);
    if (pagemap < 0) return drop_by_mapping(mask, dry);
    uint64_t dropped = drop_by_page(pagemap, mask, dry);
    close(pagemap);
    return dropped;
}

/* Whether read-only memory with this name can hold a copy that Android made: the runtime's own, or without a name. */
static int runtime_memory(const char *name) {
    return !*name || *name == '\n' || !strncmp(name, "[anon:dalvik-", 13);
}

/* The address of a page-aligned copy of the bytes in read-only memory that belongs to no file, or 0. */
static uintptr_t find_copy(const void *bytes, size_t length, size_t page) {
    FILE *maps = open_mappings("maps");
    if (!maps) return 0;
    char line[4096], mode[5];
    unsigned long begin, end, inode;
    uintptr_t copy = 0;
    while (!copy && fgets(line, sizeof(line), maps)) {
        int name = 0;
        if (sscanf(line, "%lx-%lx %4s %*x %*x:%*x %lu %n", &begin, &end, mode, &inode, &name) != 4) continue;
        if (inode || strcmp(mode, "r--p") || end - begin < length || !runtime_memory(line + name)) continue;
        for (uintptr_t at = begin; !copy && at <= end - length; at += page) {
            if (!memcmp((const void *)at, bytes, length)) copy = at;
        }
    }
    fclose(maps);
    return copy;
}

/* Maps the whole pages of a file over the copy of them in this process. Returns their size, or 0. */
static size_t share_file(int fd) {
    struct stat info;
    size_t page = (size_t)sysconf(_SC_PAGESIZE);
    if (fstat(fd, &info) != 0 || info.st_size < (off_t)page) return 0;
    size_t length = (size_t)info.st_size & ~(page - 1), shared = 0;
    void *file = mmap(NULL, length, PROT_READ, MAP_PRIVATE, fd, 0);
    if (file == MAP_FAILED) return 0;
    uintptr_t copy = find_copy(file, length, page);
    if (copy && mmap((void *)copy, length, PROT_READ, MAP_PRIVATE | MAP_FIXED, fd, 0) != MAP_FAILED) shared = length;
    munmap(file, length);
    return shared;
}

/* The resident size of this process in KiB, or 0. */
static uint64_t resident_kib(void) {
    unsigned long pages = 0;
    FILE *file = fopen("/proc/self/statm", "re");
    if (!file) return 0;
    if (fscanf(file, "%*s %lu", &pages) != 1) pages = 0;
    fclose(file);
    return (uint64_t)pages * (uint64_t)sysconf(_SC_PAGESIZE) / 1024;
}

/*
 * Whether a mapping holds memory of this process alone that no file has: what the runtime, the
 * native allocator, thread stacks and libraries wrote. Memory of drivers is mapped as shared, and
 * the large ranges that are only reserved cannot be read.
 */
static int own_memory(const char *mode, unsigned long inode, const char *name) {
    if (mode[0] != 'r' || mode[3] != 'p' || !strncmp(name, "[v", 2)) return 0;
    return !inode || (mode[1] == 'w' && !class_file(name));
}

/* Whether pages may be compressed. The listener's return ends that at once. */
static atomic_bool may_page_out;

/*
 * Gives the kernel advice for all of the process's own memory, in small parts: it holds the list of
 * mappings during a call, for which other threads may have to wait. Returns whether it knew the
 * advice.
 */
static int advise_own_memory(int advice) {
    static const uintptr_t part = 512 * 1024;
    FILE *maps = open_mappings("maps");
    if (!maps) return 0;
    int known = 0;
    char line[4096], mode[5];
    unsigned long begin, end, inode;
    while (may_page_out && fgets(line, sizeof(line), maps)) {
        int name = 0;
        if (sscanf(line, "%lx-%lx %4s %*x %*x:%*x %lu %n", &begin, &end, mode, &inode, &name) != 4) continue;
        line[strcspn(line, "\n")] = 0;
        if (!own_memory(mode, inode, line + name)) continue;
        /* For a mapped file this advice would read the file instead. */
        if (inode && advice == MADV_WILLNEED) continue;
        for (uintptr_t at = begin; may_page_out && at < end; at += part) {
            if (madvise((void *)at, end - at < part ? end - at : part, advice) != 0) break;
            known = 1;
        }
    }
    fclose(maps);
    return known;
}

/*
 * Has the kernel compress the process's own memory into swap, as the system does with cached apps,
 * and then read it into the swap's cache. From there a page comes back without being unpacked when
 * it is used, and the system takes the room of the cache back without work when it needs it.
 *
 * Returns by how much the resident size went down, in KiB; 0 where the kernel does not offer it.
 */
static uint64_t page_out(void) {
    uint64_t before = resident_kib();
    if (!advise_own_memory(MADV_PAGEOUT)) return 0;
    advise_own_memory(MADV_WILLNEED);
    uint64_t after = resident_kib();
    return before > after ? before - after : 0;
}

JNIEXPORT jint JNICALL Java_com_music_spotui_lyrics_NativeMemory_nativePurge(JNIEnv *env, jclass type, jboolean all) {
    (void)env;
    (void)type;
    return mallopt(all ? M_PURGE_ALL : M_PURGE, 0);
}

JNIEXPORT jlong JNICALL Java_com_music_spotui_lyrics_NativeMemory_nativeDropClean(JNIEnv *env, jclass type, jint mask, jboolean dry) {
    (void)env;
    (void)type;
    return (jlong)drop_clean(mask, dry);
}

JNIEXPORT jlong JNICALL Java_com_music_spotui_lyrics_NativeMemory_nativeShareFile(JNIEnv *env, jclass type, jint fd) {
    (void)env;
    (void)type;
    return (jlong)share_file(fd);
}

JNIEXPORT void JNICALL Java_com_music_spotui_lyrics_NativeMemory_nativeAllowPageOut(JNIEnv *env, jclass type, jboolean allowed) {
    (void)env;
    (void)type;
    may_page_out = allowed;
}

JNIEXPORT jlong JNICALL Java_com_music_spotui_lyrics_NativeMemory_nativePageOut(JNIEnv *env, jclass type) {
    (void)env;
    (void)type;
    return (jlong)page_out();
}
