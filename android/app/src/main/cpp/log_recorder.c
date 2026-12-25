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
static char out[8192];

/*
 * Opens the file, and a new one once it is full; the older parts are named path.1 to path.N, the
 * newest first. The processes of the app share the file, so another one may have renamed it already.
 */
static void open_file(void) {
    struct stat ours, current;
    if (file >= 0) {
        if (fstat(file, &ours) != 0 || ours.st_size < part_bytes) return;
        if (stat(path, &current) == 0 && current.st_ino == ours.st_ino) {
            char from[sizeof(path) + 12], to[sizeof(path) + 12];
            for (int part = older_parts; part > 1; part--) {
                snprintf(from, sizeof(from), "%s.%d", path, part - 1);
                snprintf(to, sizeof(to), "%s.%d", path, part);
                rename(from, to);
            }
            snprintf(to, sizeof(to), "%s.1", path);
            rename(path, to);
        }
        close(file);
    }
    file = open(path, O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC, 0600);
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

/* Writes a message to the file. Each of its lines gets the same beginning. */
static void write_message(char priority, const char *tag, const char *text) {
    char head[160];
    int length = print_time(head, sizeof(head));
    length += snprintf(head + length, sizeof(head) - length, " %5d %5d %c %-8.80s: ", getpid(), gettid(), priority, tag);
    size_t left = strnlen(text, LONGEST_MESSAGE), used = 0;
    do {
        const char *end = memchr(text, '\n', left);
        size_t line = end ? (size_t)(end - text) : left;
        if (used + length + line + 1 > sizeof(out)) {
            write(file, out, used);
            used = 0;
        }
        memcpy(out + used, head, length);
        memcpy(out + used + length, text, line);
        used += length + line;
        out[used++] = '\n';
        if (end) line++;
        text += line;
        left -= line;
    } while (left);
    write(file, out, used);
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
        open_file();
        if (file >= 0) {
            write_message(priority >= 0 && priority < 8 ? letters[priority] : '?', message->tag ? message->tag : "", message->message);
        }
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
