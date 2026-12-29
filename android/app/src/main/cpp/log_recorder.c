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

/*
 * The native side of com.music.spotui.diag.DiagnosticLog. From Android 11 on, a process can be
 * handed each line it logs. The line goes to the system's log as before and to a file, in the
 * format of `logcat -v threadtime`.
 */

#include <android/log.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <pthread.h>
#include <stdio.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/file.h>
#include <limits.h>
#include <time.h>
#include <unistd.h>

typedef void (*logger)(const struct __android_log_message *message);

/* The system's log keeps about this much of one message. */
enum { LONGEST_MESSAGE = 4000 };

static logger system_logger;
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;

/* All of these are set before the logger is installed or used under the lock. */
static char path[512], quiet_tags[256];
static off_t part_bytes;
static int older_parts, file = -1;
/* A bounded, per-process backlog. Even a 4000-newline message with the longest
 * header fits. A prolonged storage outage must not consume unbounded memory. */
enum { BACKLOG = 1024 * 1024, PART_NAME = sizeof(path) + 16 };
static char out[BACKLOG];
static size_t start, used;
static int guard = -1;
static int partial;

static int open_append(const char *name, int extra) {
    int fd;
    do {
        fd = open(name, O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC | O_NOFOLLOW | extra, 0600);
    } while (fd < 0 && errno == EINTR);
    return fd;
}

/* The mutex serializes this process. This separate inode remains stable when
 * a different app process replaces the log. Do not wait for a frozen process. */
static int acquire(void) {
    if (guard < 0) {
        char name[PART_NAME];
        snprintf(name, sizeof(name), "%s.lock", path);
        guard = open_append(name, 0);
        if (guard < 0) return 0;
    }
    for (int tries = 0; tries < 4; ++tries) {
        if (flock(guard, LOCK_EX | LOCK_NB) == 0) return 1;
        if (errno != EINTR && errno != EWOULDBLOCK) break;
        if (tries < 3) {
            struct timespec pause = {0, 100000};
            nanosleep(&pause, NULL);
        }
    }
    return 0;
}

static void release_guard(void) {
    if (flock(guard, LOCK_UN) != 0) {
        close(guard);
        guard = -1;
    }
}

static void part_name(char *name, int part) {
    if (part > older_parts) snprintf(name, PART_NAME, "%s.rotating", path);
    else if (part) snprintf(name, PART_NAME, "%s.%d", path, part);
    else snprintf(name, PART_NAME, "%s", path);
}

static int move_part(int source, int target) {
    char from[PART_NAME], to[PART_NAME];
    part_name(from, source);
    part_name(to, target);
    int result;
    do { result = rename(from, to); } while (result < 0 && errno == EINTR);
    return result == 0;
}

/* Undo exactly the moves that succeeded. Stop at the first failure so
 * further files cannot overwrite the only surviving copy of a part. */
static void restore_parts(int gap, int last) {
    for (int part = gap; part < last; ++part) {
        if (!move_part(part + 1, part)) break;
    }
}

/* Find the first free slot. The oldest file stays in a temporary extra
 * slot until all the moves AND the creation of the new log have succeeded. */
static int rotate_file(void) {
    char name[PART_NAME];
    struct stat info;
    int gap = 1;
    for (; gap <= older_parts; ++gap) {
        part_name(name, gap);
        if (lstat(name, &info) != 0) {
            if (errno == ENOENT) break;
            return 0;
        }
        if (!S_ISREG(info.st_mode)) return 0;
    }
    char extra[PART_NAME];
    part_name(extra, older_parts + 1);
    if (lstat(extra, &info) == 0) {
        if (!S_ISREG(info.st_mode)) return 0;
        if (gap <= older_parts) {
            /* Interrupted rollback. Recover the missing slot before trying again. */
            restore_parts(gap, older_parts + 1);
            return 0;
        }
        if (unlink(extra) != 0) return 0;
    } else if (errno != ENOENT) return 0;

    for (int part = gap; part > 0; --part) {
        if (!move_part(part - 1, part)) {
            restore_parts(part, gap);
            return 0;
        }
    }
    int next = open_append(path, O_EXCL);
    if (next < 0) {
        restore_parts(0, gap);
        return 0;
    }
    close(file);
    file = next;
    /* On failure keep the extra file and retry cleanup at the next rotation. */
    if (gap > older_parts && unlink(extra) != 0 && errno != ENOENT) return 0;
    return 1;
}

/* Never follow a stale descriptor into another process's archived part.
 * If rotation fails, keep appending to the intact log and retry next time. */
static int open_file(void) {
    struct stat ours, current;
    if (file >= 0 && (fstat(file, &ours) != 0 || stat(path, &current) != 0 ||
                      ours.st_dev != current.st_dev || ours.st_ino != current.st_ino)) {
        close(file);
        file = -1;
    }
    if (file < 0) {
        file = open_append(path, 0);
        if (file < 0) return 0;
        if (fstat(file, &ours) != 0 || !S_ISREG(ours.st_mode)) {
            close(file);
            file = -1;
            return 0;
        }
    }
    if (!partial && part_bytes > 0 && older_parts > 0 && older_parts < INT_MAX &&
        ours.st_size >= part_bytes && !rotate_file()) {
        if (fstat(file, &ours) != 0 || stat(path, &current) != 0 ||
            ours.st_dev != current.st_dev || ours.st_ino != current.st_ino) {
            close(file);
            file = -1;
            return 0;
        }
    }
    return 1;
}

static int drain(void) {
    unsigned interrupts = 0;
    while (used) {
        ssize_t n = write(file, out + start, used);
        if (n > 0) {
            interrupts = 0;
            start += (size_t)n;
            used -= (size_t)n;
            partial = used != 0;
        } else if (n == 0 || errno != EINTR || ++interrupts >= 32) {
            /* Preserve the exact remainder. Reopen on the next callback. */
            close(file);
            file = -1;
            return 0;
        }
    }
    start = 0;
    return 1;
}

/* The date and time of a line. The text for one second is kept, because lines come in groups. */
static int print_time(char *to, size_t size) {
    static time_t second;
    static char text[24];
    struct timespec now;
    struct tm parts;
    clock_gettime(CLOCK_REALTIME, &now);
    if (now.tv_sec != second && localtime_r(&now.tv_sec, &parts)) {
        strftime(text, sizeof(text), "%m-%d %H:%M:%S", &parts);
        second = now.tv_sec;
    }
    return snprintf(to, size, "%s.%03ld", text, now.tv_nsec / 1000000);
}

/* Admit whole messages only. During an extended outage prefer the oldest
 * pending data. Android's normal log still receives every message. */
static void queue_message(char priority, const char *tag, const char *text) {
    char head[160];
    int length = print_time(head, sizeof(head));
    if (length < 0 || (size_t)length >= sizeof(head)) return;
    int suffix = snprintf(head + length, sizeof(head) - length, " %5d %5d %c %-8.80s: ", getpid(), gettid(), priority, tag);
    if (suffix < 0 || (size_t)suffix >= sizeof(head) - length) return;
    size_t prefix = (size_t)(length + suffix);
    size_t left = strnlen(text, LONGEST_MESSAGE);
    size_t lines = (!left || text[left - 1] != '\n') ? 1 : 0;
    for (size_t i = 0; i < left; ++i) if (text[i] == '\n') ++lines;
    size_t need = left + lines * prefix + (!left || text[left - 1] != '\n');
    if (need > sizeof(out) - used) return;
    if (need > sizeof(out) - used - start) {
        memmove(out, out + start, used);
        start = 0;
    }
    do {
        const char *end = memchr(text, '\n', left);
        size_t line = end ? (size_t)(end - text) : left;
        memcpy(out + start + used, head, prefix);
        memcpy(out + start + used + prefix, text, line);
        used += prefix + line;
        out[start + used++] = '\n';
        if (end) ++line;
        text += line;
        left -= line;
    } while (left);
}

static void record(const struct __android_log_message *message) {
    system_logger(message);
    int error = errno;
    char tag[96];
    snprintf(tag, sizeof(tag), " %.90s ", message->tag ? message->tag : "");
    if (message->message && !strstr(quiet_tags, tag)) {
        static const char letters[] = "??VDIWEF";
        int priority = message->priority;
        pthread_mutex_lock(&lock);
        int held = acquire();
        int ready = held && open_file();
        if (ready && used) ready = drain();
        queue_message(priority >= 0 && priority < 8 ? letters[priority] : '?',
                      message->tag ? message->tag : "", message->message);
        if (ready) drain();
        if (held) release_guard();
        pthread_mutex_unlock(&lock);
    }
    errno = error;
}

static void copy_text(JNIEnv *env, jstring from, char *to, size_t size) {
    const char *text = (*env)->GetStringUTFChars(env, from, NULL);
    if (!text) return;
    snprintf(to, size, "%s", text);
    (*env)->ReleaseStringUTFChars(env, from, text);
}

JNIEXPORT void JNICALL Java_com_music_spotui_diag_DiagnosticLog_record(
        JNIEnv *env, jclass type, jstring to, jstring quiet, jint bytes, jint older) {
    (void)type;
    void *library = dlopen("liblog.so", RTLD_NOW);
    if (!library) return;
    void (*set_logger)(logger) = (void (*)(logger))dlsym(library, "__android_log_set_logger");
    system_logger = (logger)dlsym(library, "__android_log_logd_logger");
    if (!set_logger || !system_logger) return;
    copy_text(env, to, path, sizeof(path));
    copy_text(env, quiet, quiet_tags, sizeof(quiet_tags));
    part_bytes = bytes;
    older_parts = older;
    set_logger(record);
}
