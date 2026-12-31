/*
 * Gibt den Platz mitten in einer Datei wieder frei. Die Datei bleibt gleich lang, an der Stelle stehen danach Nullen.
 *
 * Android bietet das aus Java nicht an. Hier steht deshalb nur der eine Aufruf an den Kernel, ohne jede Bibliothek: So braucht es zum Bauen
 * kein NDK. Gebaut wird mit build.sh, die fertigen Dateien liegen unter app/src/main/jniLibs.
 */
#define KEEP_SIZE 1
#define PUNCH_HOLE 2

static long hole(int fd, long long from, long long count) {
#if defined(__aarch64__)
    register long x8 __asm__("x8") = 47;
    register long x0 __asm__("x0") = fd;
    register long x1 __asm__("x1") = KEEP_SIZE | PUNCH_HOLE;
    register long x2 __asm__("x2") = from;
    register long x3 __asm__("x3") = count;
    __asm__ volatile("svc #0" : "+r"(x0) : "r"(x8), "r"(x1), "r"(x2), "r"(x3) : "memory", "cc");
    return x0;
#elif defined(__arm__)
    /* Zahlen mit 64 Bit gehen auf zwei Register verteilt, die kleinere Haelfte zuerst. r7 gehoert dem Compiler, deshalb gesichert. */
    register long r0 __asm__("r0") = fd;
    register long r1 __asm__("r1") = KEEP_SIZE | PUNCH_HOLE;
    register long r2 __asm__("r2") = (long) from;
    register long r3 __asm__("r3") = (long) (from >> 32);
    register long r4 __asm__("r4") = (long) count;
    register long r5 __asm__("r5") = (long) (count >> 32);
    __asm__ volatile("push {r7}\n mov r7, %6\n svc #0\n pop {r7}"
        : "+r"(r0) : "r"(r1), "r"(r2), "r"(r3), "r"(r4), "r"(r5), "r"(352) : "memory", "cc", "ip");
    return r0;
#else
#error "nur arm"
#endif
}

/* de.scart.tv.torrent.Hole.punch(int, long, long). Env und Klasse werden nicht gebraucht. 0 heisst geklappt. */
__attribute__((visibility("default")))
int Java_de_scart_tv_torrent_Hole_punch(void *env, void *cls, int fd, long long from, long long count) {
    (void) env; (void) cls;
    return (int) hole(fd, from, count);
}
