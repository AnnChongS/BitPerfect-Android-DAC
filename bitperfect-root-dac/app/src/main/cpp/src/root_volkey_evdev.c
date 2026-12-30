// Pure-C Root evdev + uinput volume-key interceptor for BitPerfect Root DAC.
// Runs inside uid=0 app_process64 (RootVolumeKeyDaemon) via JNI without libc++_shared.so.
//
// Safety invariants:
//   1. Never grabs touchscreens, mice, Bluetooth devices, virtual/uinput devices, or full keyboards.
//   2. Always creates a cloned /dev/uinput passthrough device BEFORE calling EVIOCGRAB.
//      If /dev/uinput is unavailable, refuses EVIOCGRAB cleanly so power/volume keys can never lock.
//   3. Observes separate KEY_POWER-only input nodes read-only (NO grab) so Power+VolDown screenshots
//      and force-reboot combos always pass straight through to Android untouched.
//   4. Polls STDIN_FILENO for ACTIVE 1 / ACTIVE 0 / QUIT; immediately exits on parent EOF/death
//      (PR_SET_PDEATHSIG) so the Linux kernel atomically releases EVIOCGRAB on crash or stop.

#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <linux/input.h>
#include <linux/uinput.h>
#include <poll.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <sys/ioctl.h>
#include <sys/prctl.h>
#include <unistd.h>

#define MAX_EVDEV_SCAN 64
#define MAX_MANAGED_DEVS 12

static volatile sig_atomic_t g_stop = 0;

static void handle_signal(int sig) {
    (void)sig;
    g_stop = 1;
}

static inline int test_bit(int bit, const uint8_t *arr, size_t arr_bytes) {
    if (bit < 0) return 0;
    size_t idx = (size_t)bit / 8;
    if (idx >= arr_bytes) return 0;
    return ((arr[idx] >> (bit % 8)) & 1) != 0;
}

typedef struct {
    int phys_fd;
    int uinput_fd;     // >= 0 for grabbed volume devices; -1 for read-only KEY_POWER observers
    int grabbed;
    int is_power_only;
    int vol_up_swallowed;
    int vol_down_swallowed;
    char name[96];
    char path[48];
} ManagedInputDev;

static void destroy_uinput(int *ufd) {
    if (*ufd >= 0) {
        ioctl(*ufd, UI_DEV_DESTROY);
        close(*ufd);
        *ufd = -1;
    }
}

static void close_managed_dev(ManagedInputDev *d) {
    if (d->phys_fd >= 0) {
        if (d->grabbed) {
            ioctl(d->phys_fd, EVIOCGRAB, 0);
            d->grabbed = 0;
        }
        close(d->phys_fd);
        d->phys_fd = -1;
    }
    destroy_uinput(&d->uinput_fd);
}

static int create_uinput_passthrough(
    int idx,
    const uint8_t *evbit,
    size_t evbit_sz,
    const uint8_t *keybit,
    size_t keybit_sz,
    const uint8_t *swbit,
    size_t swbit_sz
) {
    int ufd = open("/dev/uinput", O_WRONLY | O_NONBLOCK | O_CLOEXEC);
    if (ufd < 0) {
        ufd = open("/dev/input/uinput", O_WRONLY | O_NONBLOCK | O_CLOEXEC);
    }
    if (ufd < 0) {
        return -1;
    }

    if (ioctl(ufd, UI_SET_EVBIT, EV_SYN) < 0 || ioctl(ufd, UI_SET_EVBIT, EV_KEY) < 0) {
        close(ufd);
        return -1;
    }

    for (int k = 0; k <= KEY_MAX; ++k) {
        if (test_bit(k, keybit, keybit_sz)) {
            ioctl(ufd, UI_SET_KEYBIT, k);
        }
    }

    if (test_bit(EV_SW, evbit, evbit_sz)) {
        if (ioctl(ufd, UI_SET_EVBIT, EV_SW) == 0) {
            for (int sw = 0; sw <= SW_MAX; ++sw) {
                if (test_bit(sw, swbit, swbit_sz)) {
                    ioctl(ufd, UI_SET_SWBIT, sw);
                }
            }
        }
    }

    int setup_ok = 0;
#ifdef UI_DEV_SETUP
    struct uinput_setup usetup;
    memset(&usetup, 0, sizeof(usetup));
    usetup.id.bustype = BUS_VIRTUAL;
    usetup.id.vendor = 0x18D1;
    usetup.id.product = (uint16_t)(0xB170 + idx);
    usetup.id.version = 1;
    snprintf(usetup.name, sizeof(usetup.name), "bitperfect_volkey_pass_%d", idx);
    if (ioctl(ufd, UI_DEV_SETUP, &usetup) == 0) {
        setup_ok = 1;
    }
#endif
    if (!setup_ok) {
        struct uinput_user_dev uudev;
        memset(&uudev, 0, sizeof(uudev));
        uudev.id.bustype = BUS_VIRTUAL;
        uudev.id.vendor = 0x18D1;
        uudev.id.product = (uint16_t)(0xB170 + idx);
        uudev.id.version = 1;
        snprintf(uudev.name, sizeof(uudev.name), "bitperfect_volkey_pass_%d", idx);
        if (write(ufd, &uudev, sizeof(uudev)) == (ssize_t)sizeof(uudev)) {
            setup_ok = 1;
        }
    }

    if (!setup_ok || ioctl(ufd, UI_DEV_CREATE) < 0) {
        close(ufd);
        return -1;
    }
    return ufd;
}

static void write_event_all(int fd, const struct input_event *ev) {
    if (fd < 0) return;
    ssize_t ignored = write(fd, ev, sizeof(*ev));
    (void)ignored;
}

static void cancel_swallowed_for_inactive(ManagedInputDev *devs, int count) {
    int any = 0;
    for (int i = 0; i < count; ++i) {
        if (devs[i].vol_up_swallowed == 1) {
            devs[i].vol_up_swallowed = 2;
            printf("UP UP\n");
            any = 1;
        }
        if (devs[i].vol_down_swallowed == 1) {
            devs[i].vol_down_swallowed = 2;
            printf("UP DOWN\n");
            any = 1;
        }
    }
    if (any) {
        fflush(stdout);
    }
}

static void flush_swallowed_releases(ManagedInputDev *devs, int count) {
    for (int i = 0; i < count; ++i) {
        if (devs[i].vol_up_swallowed == 1) {
            printf("UP UP\n");
        }
        devs[i].vol_up_swallowed = 0;
        if (devs[i].vol_down_swallowed == 1) {
            printf("UP DOWN\n");
        }
        devs[i].vol_down_swallowed = 0;
    }
    fflush(stdout);
}

JNIEXPORT jint JNICALL
Java_com_bitperfect_rootdac_root_RootVolumeKeyDaemon_nativeRunEvdevLoop(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;

    g_stop = 0;
    setvbuf(stdout, NULL, _IOLBF, 0);
    setvbuf(stderr, NULL, _IOLBF, 0);

    signal(SIGTERM, handle_signal);
    signal(SIGINT, handle_signal);
    signal(SIGHUP, handle_signal);
    signal(SIGPIPE, SIG_IGN);
    prctl(PR_SET_PDEATHSIG, SIGTERM);

    ManagedInputDev devs[MAX_MANAGED_DEVS];
    memset(devs, 0, sizeof(devs));
    for (int i = 0; i < MAX_MANAGED_DEVS; ++i) {
        devs[i].phys_fd = -1;
        devs[i].uinput_fd = -1;
    }

    int dev_count = 0;
    int vol_dev_count = 0;
    int uinput_failed = 0;

    for (int idx = 0; idx < MAX_EVDEV_SCAN && dev_count < MAX_MANAGED_DEVS; ++idx) {
        char path[48];
        snprintf(path, sizeof(path), "/dev/input/event%d", idx);
        int fd = open(path, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
        if (fd < 0) continue;

        char name[96] = "unknown";
        ioctl(fd, EVIOCGNAME(sizeof(name) - 1), name);
        name[sizeof(name) - 1] = '\0';

        // Never grab our own virtual uinput devices
        if (strcasestr(name, "bitperfect") != NULL || strcasestr(name, "uinput") != NULL) {
            close(fd);
            continue;
        }

        struct input_id id;
        memset(&id, 0, sizeof(id));
        if (ioctl(fd, EVIOCGID, &id) == 0) {
            if (id.bustype == BUS_BLUETOOTH || id.bustype == BUS_VIRTUAL) {
                close(fd);
                continue;
            }
        }

        uint8_t evbit[(EV_MAX / 8) + 1];
        uint8_t keybit[(KEY_MAX / 8) + 1];
        uint8_t absbit[(ABS_MAX / 8) + 1];
        uint8_t relbit[(REL_MAX / 8) + 1];
        uint8_t swbit[(SW_MAX / 8) + 1];
        memset(evbit, 0, sizeof(evbit));
        memset(keybit, 0, sizeof(keybit));
        memset(absbit, 0, sizeof(absbit));
        memset(relbit, 0, sizeof(relbit));
        memset(swbit, 0, sizeof(swbit));

        if (ioctl(fd, EVIOCGBIT(0, sizeof(evbit)), evbit) < 0 ||
            !test_bit(EV_KEY, evbit, sizeof(evbit))) {
            close(fd);
            continue;
        }

        // Skip touchscreens & pointer devices
        if (test_bit(EV_ABS, evbit, sizeof(evbit))) {
            ioctl(fd, EVIOCGBIT(EV_ABS, sizeof(absbit)), absbit);
            if (test_bit(ABS_MT_POSITION_X, absbit, sizeof(absbit)) ||
                test_bit(ABS_X, absbit, sizeof(absbit))) {
                close(fd);
                continue;
            }
        }
        if (test_bit(EV_REL, evbit, sizeof(evbit))) {
            ioctl(fd, EVIOCGBIT(EV_REL, sizeof(relbit)), relbit);
            if (test_bit(REL_X, relbit, sizeof(relbit)) ||
                test_bit(REL_Y, relbit, sizeof(relbit))) {
                close(fd);
                continue;
            }
        }

        if (ioctl(fd, EVIOCGBIT(EV_KEY, sizeof(keybit)), keybit) < 0) {
            close(fd);
            continue;
        }

        // Skip full typing keyboards (e.g. tablet magnetic keyboard covers)
        if (test_bit(KEY_A, keybit, sizeof(keybit)) &&
            test_bit(KEY_SPACE, keybit, sizeof(keybit)) &&
            test_bit(KEY_ENTER, keybit, sizeof(keybit))) {
            close(fd);
            continue;
        }

        int has_vol = test_bit(KEY_VOLUMEUP, keybit, sizeof(keybit)) ||
                      test_bit(KEY_VOLUMEDOWN, keybit, sizeof(keybit));
        int has_pwr = test_bit(KEY_POWER, keybit, sizeof(keybit));

        if (!has_vol && !has_pwr) {
            close(fd);
            continue;
        }

        if (test_bit(EV_SW, evbit, sizeof(evbit))) {
            ioctl(fd, EVIOCGBIT(EV_SW, sizeof(swbit)), swbit);
        }

        ManagedInputDev *slot = &devs[dev_count];
        slot->phys_fd = fd;
        slot->uinput_fd = -1;
        slot->grabbed = 0;
        slot->is_power_only = has_vol ? 0 : 1;
        snprintf(slot->name, sizeof(slot->name), "%s", name);
        snprintf(slot->path, sizeof(slot->path), "%s", path);

        if (has_vol) {
            int ufd = create_uinput_passthrough(
                vol_dev_count, evbit, sizeof(evbit), keybit, sizeof(keybit), swbit, sizeof(swbit)
            );
            if (ufd < 0) {
                fprintf(stderr, "uinput creation failed for %s (%s): errno=%d\n", path, name, errno);
                close(fd);
                slot->phys_fd = -1;
                uinput_failed = 1;
                break;
            }
            slot->uinput_fd = ufd;
            vol_dev_count++;
        }

        dev_count++;
    }

    if (uinput_failed || vol_dev_count == 0) {
        for (int i = 0; i < dev_count; ++i) {
            close_managed_dev(&devs[i]);
        }
        if (uinput_failed) {
            printf("ERR NO_UINPUT\n");
        } else {
            printf("ERR NO_VOLUME_DEVICES\n");
        }
        fflush(stdout);
        return 1;
    }

    // Give Android EventHub a brief moment to register virtual passthrough uinput nodes
    usleep(25000);

    int grabbed_count = 0;
    char summary[384];
    summary[0] = '\0';
    size_t sum_len = 0;

    for (int i = 0; i < dev_count; ++i) {
        if (!devs[i].is_power_only) {
            if (ioctl(devs[i].phys_fd, EVIOCGRAB, 1) == 0) {
                devs[i].grabbed = 1;
                grabbed_count++;
                int n = snprintf(
                    summary + sum_len,
                    sizeof(summary) - sum_len,
                    "%s%s(%s)",
                    sum_len > 0 ? ", " : "",
                    devs[i].name,
                    devs[i].path + 11 // "eventN"
                );
                if (n > 0 && sum_len + (size_t)n < sizeof(summary)) {
                    sum_len += (size_t)n;
                }
            } else {
                fprintf(stderr, "EVIOCGRAB failed for %s (%s): errno=%d\n",
                        devs[i].path, devs[i].name, errno);
                close_managed_dev(&devs[i]);
            }
        }
    }

    if (grabbed_count == 0) {
        for (int i = 0; i < dev_count; ++i) {
            close_managed_dev(&devs[i]);
        }
        printf("ERR GRAB_FAILED\n");
        fflush(stdout);
        return 2;
    }

    // Compact any failed slots
    int write_pos = 0;
    for (int i = 0; i < dev_count; ++i) {
        if (devs[i].phys_fd >= 0) {
            if (write_pos != i) {
                devs[write_pos] = devs[i];
                devs[i].phys_fd = -1;
                devs[i].uinput_fd = -1;
                devs[i].grabbed = 0;
            }
            write_pos++;
        }
    }
    dev_count = write_pos;

    printf("READY %d %s\n", grabbed_count, summary);
    fflush(stdout);

    int active = 1;
    int power_down = 0;
    char stdin_buf[256];
    size_t stdin_used = 0;

    // Make stdin non-blocking for safe line parsing inside poll loop
    int stdin_flags = fcntl(STDIN_FILENO, F_GETFL, 0);
    if (stdin_flags >= 0) {
        fcntl(STDIN_FILENO, F_SETFL, stdin_flags | O_NONBLOCK);
    }

    while (!g_stop && grabbed_count > 0) {
        struct pollfd pfds[MAX_MANAGED_DEVS + 1];
        pfds[0].fd = STDIN_FILENO;
        pfds[0].events = POLLIN;
        pfds[0].revents = 0;

        for (int i = 0; i < dev_count; ++i) {
            pfds[i + 1].fd = devs[i].phys_fd;
            pfds[i + 1].events = POLLIN;
            pfds[i + 1].revents = 0;
        }

        int rc = poll(pfds, (nfds_t)(dev_count + 1), 1000);
        if (rc < 0) {
            if (errno == EINTR) continue;
            break;
        }
        if (rc == 0) continue;

        // 1. Control channel from Android app (EOF == parent exited -> immediate safe ungrab)
        if (pfds[0].revents & (POLLIN | POLLHUP | POLLERR)) {
            char tmp[128];
            ssize_t n = read(STDIN_FILENO, tmp, sizeof(tmp));
            if (n <= 0) {
                if (n < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) {
                    // Nothing ready yet
                } else {
                    break;
                }
            } else {
                for (ssize_t k = 0; k < n; ++k) {
                    char c = tmp[k];
                    if (c == '\n' || c == '\r') {
                        stdin_buf[stdin_used] = '\0';
                        if (strcmp(stdin_buf, "QUIT") == 0) {
                            g_stop = 1;
                        } else if (strcmp(stdin_buf, "ACTIVE 1") == 0) {
                            active = 1;
                        } else if (strcmp(stdin_buf, "ACTIVE 0") == 0) {
                            active = 0;
                            cancel_swallowed_for_inactive(devs, dev_count);
                        }
                        stdin_used = 0;
                    } else if (stdin_used + 1 < sizeof(stdin_buf)) {
                        stdin_buf[stdin_used++] = c;
                    }
                }
            }
        }
        if (g_stop) break;

        // 2. Physical input events
        int need_compact = 0;
        for (int i = 0; i < dev_count; ++i) {
            short rev = pfds[i + 1].revents;
            if (rev == 0) continue;

            if (rev & (POLLERR | POLLHUP | POLLNVAL)) {
                fprintf(stderr, "Input device removed: %s (%s)\n", devs[i].name, devs[i].path);
                if (devs[i].grabbed) grabbed_count--;
                close_managed_dev(&devs[i]);
                need_compact = 1;
                continue;
            }

            struct input_event evs[32];
            ssize_t bytes = read(devs[i].phys_fd, evs, sizeof(evs));
            if (bytes < 0) {
                if (errno == EAGAIN || errno == EWOULDBLOCK || errno == EINTR) continue;
                fprintf(stderr, "Input read error (%d) on %s\n", errno, devs[i].path);
                if (devs[i].grabbed) grabbed_count--;
                close_managed_dev(&devs[i]);
                need_compact = 1;
                continue;
            }
            if (bytes == 0) continue;

            int count = (int)(bytes / (ssize_t)sizeof(struct input_event));
            int forwarded_in_frame = 0;

            for (int e = 0; e < count; ++e) {
                struct input_event *ev = &evs[e];

                // Track KEY_POWER across ALL nodes (both grabbed and read-only observers)
                if (ev->type == EV_KEY && ev->code == KEY_POWER) {
                    power_down = (ev->value != 0) ? 1 : 0;
                }

                // Read-only KEY_POWER observers never grab or forward
                if (devs[i].is_power_only) {
                    continue;
                }

                if (ev->type == EV_KEY &&
                    (ev->code == KEY_VOLUMEUP || ev->code == KEY_VOLUMEDOWN)) {
                    int is_up = (ev->code == KEY_VOLUMEUP);
                    int *swallowed = is_up ? &devs[i].vol_up_swallowed : &devs[i].vol_down_swallowed;

                    if (ev->value == 1) {
                        // Intercept ONLY when active AND Power key is NOT held (protects screenshots)
                        if (active && !power_down) {
                            *swallowed = 1;
                            printf("DOWN %s\n", is_up ? "UP" : "DOWN");
                            fflush(stdout);
                            continue;
                        } else {
                            *swallowed = 0;
                            write_event_all(devs[i].uinput_fd, ev);
                            forwarded_in_frame = 1;
                            continue;
                        }
                    } else if (ev->value == 2) {
                        if (*swallowed) {
                            // Kotlin drives smooth uniform hold-to-repeat timing
                            continue;
                        } else {
                            write_event_all(devs[i].uinput_fd, ev);
                            forwarded_in_frame = 1;
                            continue;
                        }
                    } else if (ev->value == 0) {
                        if (*swallowed != 0) {
                            int prev = *swallowed;
                            *swallowed = 0;
                            if (prev == 1) {
                                printf("UP %s\n", is_up ? "UP" : "DOWN");
                                fflush(stdout);
                            }
                            continue;
                        } else {
                            write_event_all(devs[i].uinput_fd, ev);
                            forwarded_in_frame = 1;
                            continue;
                        }
                    }
                }

                if (ev->type == EV_SYN) {
                    if (forwarded_in_frame) {
                        write_event_all(devs[i].uinput_fd, ev);
                        forwarded_in_frame = 0;
                    }
                } else if (ev->type == EV_KEY || ev->type == EV_SW) {
                    write_event_all(devs[i].uinput_fd, ev);
                    forwarded_in_frame = 1;
                }
            }
        }

        if (need_compact) {
            int wp = 0;
            for (int i = 0; i < dev_count; ++i) {
                if (devs[i].phys_fd >= 0) {
                    if (wp != i) {
                        devs[wp] = devs[i];
                        devs[i].phys_fd = -1;
                        devs[i].uinput_fd = -1;
                        devs[i].grabbed = 0;
                    }
                    wp++;
                }
            }
            dev_count = wp;
        }
    }

    flush_swallowed_releases(devs, dev_count);
    for (int i = 0; i < dev_count; ++i) {
        close_managed_dev(&devs[i]);
    }
    return 0;
}
