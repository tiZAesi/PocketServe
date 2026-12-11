/*
 * PocketServe 的 PTY 支撑：在应用进程内创建伪终端并 fork 一个 shell。
 * 只用 bionic 自带的 posix_openpt / grantpt / unlockpt / ptsname / ioctl / fork。
 */
#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <fcntl.h>
#include <errno.h>
#include <termios.h>
#include <sys/ioctl.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <signal.h>

#define PTY_MAGIC 0x50545931

static int set_env(JNIEnv *env, jobjectArray arr, char ***out) {
    if (arr == NULL) { *out = NULL; return 0; }
    jsize n = (*env)->GetArrayLength(env, arr);
    char **envp = (char **) calloc((size_t) n + 1, sizeof(char *));
    if (!envp) return -1;
    for (jsize i = 0; i < n; i++) {
        jstring s = (jstring) (*env)->GetObjectArrayElement(env, arr, i);
        const char *c = (*env)->GetStringUTFChars(env, s, NULL);
        envp[i] = strdup(c ? c : "");
        (*env)->ReleaseStringUTFChars(env, s, c);
        (*env)->DeleteLocalRef(env, s);
    }
    envp[n] = NULL;
    *out = envp;
    return 0;
}

static void free_env(char **envp) {
    if (!envp) return;
    for (char **p = envp; *p; p++) free(*p);
    free(envp);
}

/*
 * 返回 master fd；失败返回 -errno（负数）。
 * 子进程通过 pipe 回传 exec 失败的原因，避免它变成僵尸占用 pty。
 */
JNIEXPORT jint JNICALL
Java_com_tizaesi_landropserver_term_Pty_nativeOpen(
        JNIEnv *env, jclass clazz, jstring shell_, jstring cwd_,
        jobjectArray envArr, jint rows, jint cols) {

    const char *shell = (*env)->GetStringUTFChars(env, shell_, NULL);
    const char *cwd = cwd_ ? (*env)->GetStringUTFChars(env, cwd_, NULL) : NULL;
    if (!shell) return -EINVAL;

    int master = posix_openpt(O_RDWR | O_NOCTTY);
    if (master < 0) {
        (*env)->ReleaseStringUTFChars(env, shell_, shell);
        if (cwd) (*env)->ReleaseStringUTFChars(env, cwd_, cwd);
        return -errno;
    }
    if (grantpt(master) != 0 || unlockpt(master) != 0) {
        int err = errno;
        close(master);
        (*env)->ReleaseStringUTFChars(env, shell_, shell);
        if (cwd) (*env)->ReleaseStringUTFChars(env, cwd_, cwd);
        return -err;
    }
    const char *slaveName = ptsname(master);
    if (!slaveName) {
        close(master);
        (*env)->ReleaseStringUTFChars(env, shell_, shell);
        if (cwd) (*env)->ReleaseStringUTFChars(env, cwd_, cwd);
        return -EIO;
    }
    char slavePath[256];
    strncpy(slavePath, slaveName, sizeof(slavePath) - 1);
    slavePath[sizeof(slavePath) - 1] = '\0';

    int slave = open(slavePath, O_RDWR | O_NOCTTY);
    if (slave < 0) {
        int err = errno;
        close(master);
        (*env)->ReleaseStringUTFChars(env, shell_, shell);
        if (cwd) (*env)->ReleaseStringUTFChars(env, cwd_, cwd);
        return -err;
    }

    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_row = (unsigned short) (rows > 0 ? rows : 24);
    ws.ws_col = (unsigned short) (cols > 0 ? cols : 80);
    ioctl(slave, TIOCSWINSZ, &ws);

    struct termios tio;
    if (tcgetattr(slave, &tio) == 0) {
        tio.c_iflag |= ICRNL | IXON;
        tio.c_oflag |= OPOST | ONLCR;
        tio.c_lflag |= ISIG | ICANON | ECHO | ECHOE | ECHOK;
        tcsetattr(slave, TCSANOW, &tio);
    }

    char **envp = NULL;
    set_env(env, envArr, &envp);

    int errPipe[2];
    if (pipe(errPipe) != 0) {
        int err = errno;
        close(master); close(slave);
        free_env(envp);
        (*env)->ReleaseStringUTFChars(env, shell_, shell);
        if (cwd) (*env)->ReleaseStringUTFChars(env, cwd_, cwd);
        return -err;
    }

    pid_t pid = fork();
    if (pid < 0) {
        int err = errno;
        close(master); close(slave); close(errPipe[0]); close(errPipe[1]);
        free_env(envp);
        (*env)->ReleaseStringUTFChars(env, shell_, shell);
        if (cwd) (*env)->ReleaseStringUTFChars(env, cwd_, cwd);
        return -err;
    }

    if (pid == 0) {
        /* 子进程 */
        close(errPipe[0]);
        close(master);
        setsid();
        ioctl(slave, TIOCSCTTY, 0);
        dup2(slave, STDIN_FILENO);
        dup2(slave, STDOUT_FILENO);
        dup2(slave, STDERR_FILENO);
        if (slave > STDERR_FILENO) close(slave);
        if (cwd && chdir(cwd) != 0) { /* 目录不可用时退回根目录 */ chdir("/"); }
        char *argv[3];
        argv[0] = (char *) shell;
        argv[1] = "-i";
        argv[2] = NULL;
        environ = envp;
        execv(shell, argv);
        int e = errno;
        ssize_t ignored = write(errPipe[1], &e, sizeof(e));
        (void) ignored;
        _exit(127);
    }

    /* 父进程 */
    close(slave);
    close(errPipe[1]);
    int childErr = 0;
    ssize_t n = read(errPipe[0], &childErr, sizeof(childErr));
    close(errPipe[0]);
    if (n == (ssize_t) sizeof(childErr)) {
        /* exec 失败 */
        close(master);
        waitpid(pid, NULL, 0);
        free_env(envp);
        (*env)->ReleaseStringUTFChars(env, shell_, shell);
        if (cwd) (*env)->ReleaseStringUTFChars(env, cwd_, cwd);
        return -childErr;
    }

    free_env(envp);
    (*env)->ReleaseStringUTFChars(env, shell_, shell);
    if (cwd) (*env)->ReleaseStringUTFChars(env, cwd_, cwd);
    fcntl(master, F_SETFD, FD_CLOEXEC);
    return master;
}

JNIEXPORT jint JNICALL
Java_com_tizaesi_landropserver_term_Pty_nativeRead(JNIEnv *env, jclass clazz, jint fd, jbyteArray buf) {
    jsize len = (*env)->GetArrayLength(env, buf);
    if (len <= 0) return 0;
    jbyte *data = (*env)->GetByteArrayElements(env, buf, NULL);
    if (!data) return -ENOMEM;
    ssize_t n = read((int) fd, data, (size_t) len);
    (*env)->ReleaseByteArrayElements(env, buf, data, 0);
    if (n < 0) return -errno;
    return (jint) n;
}

JNIEXPORT jint JNICALL
Java_com_tizaesi_landropserver_term_Pty_nativeWrite(JNIEnv *env, jclass clazz, jint fd, jbyteArray buf, jint offset, jint length) {
    jsize len = (*env)->GetArrayLength(env, buf);
    if (offset < 0 || length <= 0 || offset + length > len) return -EINVAL;
    jbyte *data = (*env)->GetByteArrayElements(env, buf, NULL);
    if (!data) return -ENOMEM;
    ssize_t n = write((int) fd, data + offset, (size_t) length);
    (*env)->ReleaseByteArrayElements(env, buf, data, JNI_ABORT);
    if (n < 0) return -errno;
    return (jint) n;
}

JNIEXPORT jint JNICALL
Java_com_tizaesi_landropserver_term_Pty_nativeResize(JNIEnv *env, jclass clazz, jint fd, jint rows, jint cols) {
    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_row = (unsigned short) rows;
    ws.ws_col = (unsigned short) cols;
    if (ioctl((int) fd, TIOCSWINSZ, &ws) != 0) return -errno;
    return 0;
}

JNIEXPORT jint JNICALL
Java_com_tizaesi_landropserver_term_Pty_nativeClose(JNIEnv *env, jclass clazz, jint fd) {
    if (fd >= 0) close((int) fd);
    return 0;
}

JNIEXPORT jint JNICALL
Java_com_tizaesi_landropserver_term_Pty_nativeSignal(JNIEnv *env, jclass clazz, jint fd, jint sig) {
    /* 通过终端前台进程组发送信号（Ctrl+C 等价于 SIGINT） */
    pid_t pgid = tcgetpgrp((int) fd);
    if (pgid <= 0) return -errno;
    if (kill(-pgid, (int) sig) != 0) return -errno;
    return 0;
}
