/*
 * locq_fm_linux.c -- Real V4L2 (/dev/radio0) hardware FM tuner helper for Linux.
 * Uses standard <linux/videodev2.h> ioctls (zero internet streaming).
 * Build: gcc -O2 -o priv/locq_fm_linux native/locq_fm_linux.c
 */
#include <errno.h>
#include <fcntl.h>
#include <linux/videodev2.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <unistd.h>

static int open_radio(char *out_dev, size_t len) {
    for (int i = 0; i < 4; i++) {
        snprintf(out_dev, len, "/dev/radio%d", i);
        int fd = open(out_dev, O_RDONLY);
        if (fd >= 0) return fd;
    }
    return -1;
}

static void set_mute(int fd, int muted) {
    struct v4l2_control ctrl;
    memset(&ctrl, 0, sizeof(ctrl));
    ctrl.id = V4L2_CID_AUDIO_MUTE;
    ctrl.value = muted ? 1 : 0;
    ioctl(fd, VIDIOC_S_CTRL, &ctrl);
}

static unsigned int mhz_to_v4l2(const struct v4l2_tuner *tuner, double mhz) {
    double step_hz = (tuner->capability & V4L2_TUNER_CAP_LOW) ? 62.5 : 62500.0;
    return (unsigned int)((mhz * 1000000.0) / step_hz + 0.5);
}

static double v4l2_to_mhz(const struct v4l2_tuner *tuner, unsigned int raw) {
    double step_hz = (tuner->capability & V4L2_TUNER_CAP_LOW) ? 62.5 : 62500.0;
    return (raw * step_hz) / 1000000.0;
}

int main(int argc, char **argv) {
    char dev[32];
    int fd = open_radio(dev, sizeof(dev));
    if (fd < 0) {
        printf("{\"v4l2\":false,\"reason\":\"%s\"}\n", strerror(errno));
        return 0;
    }

    struct v4l2_capability cap;
    memset(&cap, 0, sizeof(cap));
    if (ioctl(fd, VIDIOC_QUERYCAP, &cap) < 0 || !(cap.capabilities & V4L2_CAP_TUNER)) {
        close(fd);
        printf("{\"v4l2\":false,\"reason\":\"no V4L2_CAP_TUNER\"}\n");
        return 0;
    }

    struct v4l2_tuner tuner;
    memset(&tuner, 0, sizeof(tuner));
    tuner.index = 0;
    ioctl(fd, VIDIOC_G_TUNER, &tuner);

    const char *cmd = argc > 1 ? argv[1] : "probe";
    if (strcmp(cmd, "tune") == 0 && argc > 2) {
        double mhz = atof(argv[2]);
        struct v4l2_frequency freq;
        memset(&freq, 0, sizeof(freq));
        freq.tuner = 0;
        freq.type = V4L2_TUNER_RADIO;
        freq.frequency = mhz_to_v4l2(&tuner, mhz);
        if (ioctl(fd, VIDIOC_S_FREQUENCY, &freq) < 0) {
            printf("{\"ok\":false,\"reason\":\"%s\"}\n", strerror(errno));
        } else {
            set_mute(fd, 0);
            ioctl(fd, VIDIOC_G_TUNER, &tuner);
            printf("{\"ok\":true,\"device\":\"%s\",\"freq\":%.1f,\"signal\":%d}\n",
                   dev, mhz, tuner.signal);
        }
    } else if (strcmp(cmd, "stop") == 0) {
        set_mute(fd, 1);
        printf("{\"ok\":true,\"muted\":true}\n");
    } else if (strcmp(cmd, "scan") == 0) {
        printf("{\"ok\":true,\"device\":\"%s\",\"stations\":[", dev);
        int first = 1;
        set_mute(fd, 0);
        for (int tenth = 875; tenth <= 1080; tenth += 2) {
            double mhz = tenth / 10.0;
            struct v4l2_frequency freq;
            memset(&freq, 0, sizeof(freq));
            freq.tuner = 0;
            freq.type = V4L2_TUNER_RADIO;
            freq.frequency = mhz_to_v4l2(&tuner, mhz);
            if (ioctl(fd, VIDIOC_S_FREQUENCY, &freq) == 0) {
                usleep(25000);
                ioctl(fd, VIDIOC_G_TUNER, &tuner);
                if (tuner.signal > 16384) {
                    if (!first) printf(",");
                    first = 0;
                    printf("{\"freq\":%.1f,\"name\":\"FM %.1f MHz (HW RSSI %d)\",\"signal\":%d}",
                           mhz, v4l2_to_mhz(&tuner, freq.frequency), tuner.signal, tuner.signal);
                }
            }
        }
        printf("]}\n");
    } else {
        printf("{\"v4l2\":true,\"device\":\"%s\",\"card\":\"%s\",\"signal\":%d}\n",
               dev, (char *)cap.card, tuner.signal);
    }

    close(fd);
    return 0;
}
