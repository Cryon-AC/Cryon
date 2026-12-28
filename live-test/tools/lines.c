/*
 * Internet lines between two TUN devices, one for each client address (docs/LIVE-TEST.md, "Real TCP lines"). The two
 * ends are the kernel's own TCP, so losses, resends, acknowledgements and the server's TCP table are real.
 *
 *   lines <client device> <server device> <file> <seed>
 *
 * The file has a row for each client address, "address name=value ...":
 *   delay   ms each way              jitter  ms more or less, drawn for each 50 ms
 *   loss    % of the packets         burst   % of the packets right after a lost one
 *   wander  ms, slowly up and down
 *   stall   seconds between two silences of stallmin to stallmax ms, after which all comes at once (Wi-Fi)
 *   fill    seconds between two uploads of about fillfor seconds, which delay the way up by up to fillms ms
 */
#include <arpa/inet.h>
#include <fcntl.h>
#include <linux/if.h>
#include <linux/if_tun.h>
#include <math.h>
#include <poll.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/prctl.h>
#include <sys/timerfd.h>
#include <time.h>
#include <unistd.h>

#define MAX_LINES 512
#define MAX_PACKET 1600
#define UP 0
#define SLOT 50000000LL

typedef struct Packet {
    struct Packet *next;
    int64_t due;
    int length;
    unsigned char data[MAX_PACKET];
} Packet;

typedef struct {
    double delay, jitter, loss, burst, wander, stall, stallmin, stallmax, fill, fillfor, fillms;
} Line;

/* One way of a line. */
typedef struct {
    Packet *head, *tail;
    int64_t slot_end, last_due, stall_until, next_stall, fill_start, fill_end, next_fill;
    double slot_jitter, phase;
    int lost_last;
    uint64_t random;
} Way;

static uint32_t address[MAX_LINES];
static Line line[MAX_LINES];
static Way way[MAX_LINES][2];
static int lines;

static int64_t now_nanos(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1000000000LL + t.tv_nsec;
}

static int64_t ms(double v) {
    return (int64_t) (v * 1e6);
}

static double draw(Way *w) {
    w->random ^= w->random << 13;
    w->random ^= w->random >> 7;
    w->random ^= w->random << 17;
    return (double) (w->random >> 11) / 9007199254740992.0;
}

/* The time to the next of something that happens every so many seconds. */
static int64_t next_in(Way *w, double seconds) {
    return ms(-1000.0 * seconds * log(1.0 - draw(w) * 0.999999));
}

static int open_tun(const char *name) {
    struct ifreq r;
    int fd = open("/dev/net/tun", O_RDWR | O_NONBLOCK);
    memset(&r, 0, sizeof r);
    r.ifr_flags = IFF_TUN | IFF_NO_PI;
    snprintf(r.ifr_name, IFNAMSIZ, "%s", name);
    if (fd < 0 || ioctl(fd, TUNSETIFF, &r) < 0) {
        perror(name);
        exit(1);
    }
    return fd;
}

static void set(Line *l, const char *name, double value) {
    static const char *names[] = {"delay", "jitter", "loss", "burst", "wander", "stall", "stallmin", "stallmax", "fill",
        "fillfor", "fillms"};
    for (int i = 0; i < 11; i++) {
        if (strcmp(names[i], name) == 0) {
            ((double *) l)[i] = value;
            return;
        }
    }
    fprintf(stderr, "unknown: %s\n", name);
    exit(1);
}

static void read_lines(const char *file, uint64_t seed) {
    char row[1024];
    FILE *f = fopen(file, "r");
    if (!f) {
        perror(file);
        exit(1);
    }
    while (lines < MAX_LINES && fgets(row, sizeof row, f)) {
        char *part = strtok(row, " \n");
        if (!part) {
            continue;
        }
        address[lines] = inet_addr(part);
        while ((part = strtok(NULL, " \n"))) {
            char *eq = strchr(part, '=');
            if (eq) {
                *eq = 0;
                set(&line[lines], part, atof(eq + 1));
            }
        }
        for (int d = 0; d < 2; d++) {
            Way *w = &way[lines][d];
            w->random = 0x9E3779B97F4A7C15ULL * (uint64_t) (2 * lines + d + 1) ^ (seed * 0xD1B54A32D192ED03ULL + 1);
            for (int i = 0; i < 8; i++) {
                w->phase = 6.28 * draw(w);
            }
        }
        lines++;
    }
    fclose(f);
}

static double fill_delay(const Line *l, Way *w, int64_t now) {
    if (!w->next_fill) {
        w->next_fill = now + next_in(w, l->fill);
    }
    if (now >= w->next_fill) {
        w->fill_start = now;
        w->fill_end = now + ms(1000.0 * l->fillfor * (0.5 + draw(w)));
        w->next_fill = w->fill_end + next_in(w, l->fill);
    }
    if (now >= w->fill_end) {
        return 0.0;
    }
    double full = (double) (now - w->fill_start) / 1.5e9;
    return l->fillms * (full < 1.0 ? full : 0.75 + 0.25 * draw(w));
}

static void take(int i, int d, const unsigned char *data, int length, int64_t now) {
    const Line *l = &line[i];
    Way *w = &way[i][d];
    if (draw(w) * 100.0 < (w->lost_last && l->burst > l->loss ? l->burst : l->loss)) {
        w->lost_last = 1;
        return;
    }
    w->lost_last = 0;
    if (now >= w->slot_end) {
        w->slot_end = now + SLOT;
        w->slot_jitter = l->jitter * (2.0 * draw(w) - 1.0);
    }
    double s = (double) now / 1e9;
    double delay = l->delay + w->slot_jitter
        + l->wander * (0.5 + 0.3 * sin(s / 7.0 + w->phase) + 0.2 * sin(s / 2.3 + 2.0 * w->phase));
    if (l->fill > 0.0 && d == UP) {
        delay += fill_delay(l, w, now);
    }
    int64_t due = now + (delay > 0.0 ? ms(delay) : 0);
    if (l->stall > 0.0) {
        if (!w->next_stall) {
            w->next_stall = now + next_in(w, l->stall);
        }
        if (now >= w->next_stall) {
            w->stall_until = now + ms(l->stallmin + draw(w) * (l->stallmax - l->stallmin));
            w->next_stall = w->stall_until + next_in(w, l->stall);
        }
        if (now < w->stall_until) {
            due += w->stall_until - now;
        }
    }
    if (due < w->last_due) {
        due = w->last_due; /* one queue: nothing overtakes */
    }
    w->last_due = due;
    Packet *p = malloc(sizeof *p);
    p->next = NULL;
    p->due = due;
    p->length = length;
    memcpy(p->data, data, (size_t) length);
    if (w->tail) {
        w->tail->next = p;
    } else {
        w->head = p;
    }
    w->tail = p;
}

/* Reads what a device has; a client's address is the packet's source on the way up, its destination on the way down. */
static void read_device(int fd, int d) {
    unsigned char data[2048];
    int length;
    while ((length = (int) read(fd, data, sizeof data)) > 0) {
        uint32_t client;
        if (length < 20 || length > MAX_PACKET || data[0] >> 4 != 4) {
            continue;
        }
        memcpy(&client, data + (d == UP ? 12 : 16), 4);
        for (int i = 0; i < lines; i++) {
            if (address[i] == client) {
                take(i, d, data, length, now_nanos());
                break;
            }
        }
    }
}

/* Writes what has arrived; returns when the next one does. */
static int64_t deliver(int client, int server) {
    int64_t now = now_nanos();
    int64_t next = INT64_MAX;
    for (int i = 0; i < lines; i++) {
        for (int d = 0; d < 2; d++) {
            Way *w = &way[i][d];
            while (w->head && w->head->due <= now) {
                Packet *p = w->head;
                if (write(d == UP ? server : client, p->data, (size_t) p->length) < 0) {
                    perror("write");
                }
                w->head = p->next;
                if (!w->head) {
                    w->tail = NULL;
                }
                free(p);
            }
            if (w->head && w->head->due < next) {
                next = w->head->due;
            }
        }
    }
    return next;
}

int main(int argc, char **argv) {
    if (argc != 5) {
        fprintf(stderr, "lines <client device> <server device> <file> <seed>\n");
        return 1;
    }
    prctl(PR_SET_TIMERSLACK, 1UL);
    int client = open_tun(argv[1]);
    int server = open_tun(argv[2]);
    read_lines(argv[3], strtoull(argv[4], NULL, 10));
    int timer = timerfd_create(CLOCK_MONOTONIC, TFD_NONBLOCK);
    /* Its standard input closes when the test ends, however it ends. */
    struct pollfd on[4] = {{client, POLLIN, 0}, {server, POLLIN, 0}, {timer, POLLIN, 0}, {0, POLLIN, 0}};
    printf("ready\n");
    fflush(stdout);
    while (poll(on, 4, -1) >= 0) {
        uint64_t expired;
        char end;
        if (on[3].revents && read(0, &end, 1) <= 0) {
            return 0;
        }
        if (on[2].revents && read(timer, &expired, sizeof expired) < 0) {
            expired = 0;
        }
        read_device(client, UP);
        read_device(server, 1 - UP);
        int64_t next = deliver(client, server);
        struct itimerspec at = {{0, 0}, {0, 0}};
        if (next != INT64_MAX) {
            at.it_value.tv_sec = next / 1000000000LL;
            at.it_value.tv_nsec = next % 1000000000LL;
        }
        timerfd_settime(timer, TFD_TIMER_ABSTIME, &at, NULL);
    }
    return 1;
}
